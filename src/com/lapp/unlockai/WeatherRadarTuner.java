package com.lapp.unlockai;

import android.content.Context;
import android.os.Process;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Non-blocking TWC radar URL helper.
 *
 * Responsibilities:
 * 1. Synchronous (0ms, in-memory) apiKey injection for api.weather.com radar thumbnails
 *    across both primary radar and RadarSupplement objects.
 * 2. Strictly non-blocking adaptive LOD (zoom level) tuning for /v2/maps/dynamic:
 *    - Cache hits (in-memory or 7-day persisted disk cache) rewrite lod= immediately in memory.
 *    - Cache misses leave the original URL intact for instant DB save and dispatch a
 *      deduplicated background probe per radar product.
 *    - Probes verify HEAD support once against the server's original URL (falling back to
 *      Range GET with immediate disconnect only if HEAD is rejected), use tight 2s timeouts,
 *      abort remaining LOD levels immediately on network failure, and apply a 10-minute
 *      failure cooldown to prevent stalls or battery drain on weak/offline networks.
 */
final class WeatherRadarTuner {
    private static final String DISK_CACHE_FILE = "unlockai_weathergo_radar_lod.properties";
    private static final int[] RADAR_LOD_CANDIDATES = {9, 8, 7, 6};
    private static final int MAX_CACHE_ENTRIES = 16;
    private static final long SUCCESS_TTL_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final long FAILURE_COOLDOWN_MS = 10L * 60L * 1000L;
    private static final int PROBE_CONNECT_TIMEOUT_MS = 2_000;
    private static final int PROBE_READ_TIMEOUT_MS = 2_000;

    private static final int HEAD_UNKNOWN = 0;
    private static final int HEAD_SUPPORTED = 1;
    private static final int HEAD_UNSUPPORTED = -1;

    private static final Pattern API_KEY_PARAM_PATTERN =
            Pattern.compile("([?&])apiKey=([^&]*)");
    private static final Pattern LOD_PARAM_PATTERN =
            Pattern.compile("([?&])lod=([^&]*)");
    private static final Pattern PRODUCT_PARAM_PATTERN =
            Pattern.compile("[?&]product=([^&]*)");

    private static final AtomicInteger PROBE_THREAD_SEQ = new AtomicInteger(1);
    private static final ExecutorService RADAR_PROBE_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "UnlockAI-RadarProbe-" + PROBE_THREAD_SEQ.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private static final ConcurrentHashMap<String, LodEntry> LOD_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Boolean> IN_FLIGHT_PROBES =
            new ConcurrentHashMap<>();
    private static final Object DISK_LOCK = new Object();
    private static final AtomicBoolean DISK_LOADED = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_ERROR = new AtomicBoolean(false);

    private static volatile int sHeadSupportState = HEAD_UNKNOWN;

    private static final class LodEntry {
        final int lod;
        final long expireAtWallMs;
        final boolean persistent;
        final long updatedAtWallMs;

        LodEntry(int lod, long expireAtWallMs, boolean persistent, long updatedAtWallMs) {
            this.lod = lod;
            this.expireAtWallMs = expireAtWallMs;
            this.persistent = persistent;
            this.updatedAtWallMs = updatedAtWallMs;
        }

        boolean isExpired(long nowWallMs) {
            return nowWallMs >= expireAtWallMs;
        }
    }

    private WeatherRadarTuner() {
    }

    static void ensureApiKey(Object radar, String twcApiKey) {
        if (radar == null || twcApiKey == null || twcApiKey.isEmpty()) {
            return;
        }
        try {
            UrlAccessor accessor = resolveUrlAccessor(radar);
            if (accessor == null) {
                return;
            }
            String img = accessor.readUrl();
            if (img == null || !img.toLowerCase(Locale.US).contains("weather.com")) {
                return;
            }
            String fixedImg;
            Matcher m = API_KEY_PARAM_PATTERN.matcher(img);
            if (m.find()) {
                if (twcApiKey.equals(m.group(2))) {
                    return;
                }
                fixedImg = m.replaceFirst(
                        Matcher.quoteReplacement(m.group(1) + "apiKey=" + twcApiKey));
            } else {
                fixedImg = img + (img.contains("?") ? "&" : "?") + "apiKey=" + twcApiKey;
            }
            if (!fixedImg.equals(img)) {
                accessor.writeUrl(fixedImg);
            }
        } catch (Throwable t) {
            if (LOGGED_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherRadarTuner: ensureApiKey failed", t);
            }
        }
    }

    static void tuneWeatherRadarsNonBlocking(Object weather) {
        if (weather == null) {
            return;
        }
        try {
            Object radar = XposedHelpers.callMethod(weather, "getRadar");
            if (radar != null) {
                tuneRadarObjectNonBlocking(radar);
            }
            Object supps = XposedHelpers.callMethod(weather, "getRadarSupplements");
            if (supps instanceof List) {
                for (Object supp : (List<?>) supps) {
                    if (supp != null) {
                        tuneRadarObjectNonBlocking(supp);
                    }
                }
            }
        } catch (Throwable t) {
            if (LOGGED_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherRadarTuner: tuneWeatherRadarsNonBlocking failed", t);
            }
        }
    }

    static void tuneRadarObjectNonBlocking(Object radar) {
        if (radar == null) {
            return;
        }
        try {
            UrlAccessor accessor = resolveUrlAccessor(radar);
            if (accessor == null) {
                return;
            }
            String img = accessor.readUrl();
            if (img == null) {
                return;
            }
            String lower = img.toLowerCase(Locale.US);
            if (!lower.contains("weather.com") || !lower.contains("/maps/dynamic")) {
                return;
            }

            ensureDiskCacheLoaded();

            String productKey = extractProductKey(img);
            long nowWallMs = System.currentTimeMillis();
            LodEntry entry = LOD_CACHE.get(productKey);
            if (entry != null && !entry.isExpired(nowWallMs)) {
                if (entry.lod > 0) {
                    String tuned = buildRadarUrlWithLod(img, entry.lod);
                    if (!tuned.equals(img)) {
                        accessor.writeUrl(tuned);
                    }
                }
                return;
            }
            if (entry != null) {
                LOD_CACHE.remove(productKey, entry);
            }

            // Never block DB save path; keep original URL now and probe asynchronously once.
            scheduleBackgroundProbe(img, productKey);
        } catch (Throwable t) {
            if (LOGGED_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherRadarTuner: tuneRadarObjectNonBlocking failed", t);
            }
        }
    }

    private static void scheduleBackgroundProbe(String baseImg, String productKey) {
        if (IN_FLIGHT_PROBES.putIfAbsent(productKey, Boolean.TRUE) != null) {
            return;
        }
        try {
            RADAR_PROBE_EXECUTOR.execute(() -> {
                try {
                    runRadarLodProbe(baseImg, productKey);
                } finally {
                    IN_FLIGHT_PROBES.remove(productKey);
                }
            });
        } catch (Throwable ignored) {
            IN_FLIGHT_PROBES.remove(productKey);
        }
    }

    private static void runRadarLodProbe(String baseImg, String productKey) {
        long nowWallMs = System.currentTimeMillis();
        LodEntry existing = LOD_CACHE.get(productKey);
        if (existing != null && !existing.isExpired(nowWallMs)) {
            return;
        }

        // Probe HEAD capability once against the server-supplied valid URL.
        if (sHeadSupportState == HEAD_UNKNOWN) {
            int headCheck = probeHttpStatus(baseImg, true);
            if (isTransientProbeFailure(headCheck)) {
                long failNow = System.currentTimeMillis();
                putLodCache(
                        productKey,
                        new LodEntry(0, failNow + FAILURE_COOLDOWN_MS, false, failNow));
                return;
            }
            if (headCheck == HttpURLConnection.HTTP_OK
                    || headCheck == HttpURLConnection.HTTP_PARTIAL) {
                sHeadSupportState = HEAD_SUPPORTED;
            } else {
                sHeadSupportState = HEAD_UNSUPPORTED;
            }
        }

        boolean useHead = (sHeadSupportState == HEAD_SUPPORTED);
        int bestLod = 0;
        for (int lod : RADAR_LOD_CANDIDATES) {
            String candidateUrl = buildRadarUrlWithLod(baseImg, lod);
            int code = probeHttpStatus(candidateUrl, useHead);
            if (useHead && (code == 405 || code == 501)) {
                sHeadSupportState = HEAD_UNSUPPORTED;
                useHead = false;
                code = probeHttpStatus(candidateUrl, false);
            }
            if (code == HttpURLConnection.HTTP_OK || code == HttpURLConnection.HTTP_PARTIAL) {
                bestLod = lod;
                break;
            }
            if (isTransientProbeFailure(code)) {
                // Network error, captive portal, auth error, rate limit, or 5xx:
                // stop immediately and use a 10m in-memory cooldown (never lock 7 days).
                long failNow = System.currentTimeMillis();
                putLodCache(
                        productKey,
                        new LodEntry(0, failNow + FAILURE_COOLDOWN_MS, false, failNow));
                return;
            }
        }

        long doneNow = System.currentTimeMillis();
        putLodCache(
                productKey,
                new LodEntry(bestLod, doneNow + SUCCESS_TTL_MS, true, doneNow));
        saveDiskCacheAtomic();
        HookEntry.logI(
                "WeatherRadarTuner: cached product="
                        + productKey
                        + ", lod="
                        + bestLod
                        + " (method="
                        + (useHead ? "HEAD" : "GET-range")
                        + ")");
    }

    private static boolean isTransientProbeFailure(int httpCode) {
        return httpCode < 0
                || httpCode == 401
                || httpCode == 403
                || httpCode == 408
                || httpCode == 429
                || httpCode >= 500
                || (httpCode >= 300 && httpCode < 400);
    }

    private static void putLodCache(String productKey, LodEntry entry) {
        long nowWallMs = System.currentTimeMillis();
        for (Map.Entry<String, LodEntry> e : LOD_CACHE.entrySet()) {
            LodEntry v = e.getValue();
            if (v != null && v.isExpired(nowWallMs)) {
                LOD_CACHE.remove(e.getKey(), v);
            }
        }
        if (LOD_CACHE.size() >= MAX_CACHE_ENTRIES && !LOD_CACHE.containsKey(productKey)) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<String, LodEntry> e : LOD_CACHE.entrySet()) {
                LodEntry v = e.getValue();
                if (v != null && v.updatedAtWallMs < oldestTs) {
                    oldestTs = v.updatedAtWallMs;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey != null) {
                LOD_CACHE.remove(oldestKey);
            }
        }
        LOD_CACHE.put(productKey, entry);
    }

    private static int probeHttpStatus(String urlStr, boolean useHead) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod(useHead ? "HEAD" : "GET");
            if (!useHead) {
                conn.setRequestProperty("Range", "bytes=0-0");
            }
            conn.setConnectTimeout(PROBE_CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(PROBE_READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(true);
            conn.setUseCaches(false);
            return conn.getResponseCode();
        } catch (Throwable ignored) {
            return -1;
        } finally {
            if (conn != null) {
                try {
                    conn.disconnect();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String extractProductKey(String url) {
        Matcher m = PRODUCT_PARAM_PATTERN.matcher(url);
        if (m.find()) {
            String p = m.group(1);
            if (p != null && !p.isEmpty()) {
                return p.toLowerCase(Locale.US);
            }
        }
        return "_default";
    }

    private static String buildRadarUrlWithLod(String baseImg, int lod) {
        Matcher lodMatcher = LOD_PARAM_PATTERN.matcher(baseImg);
        if (lodMatcher.find()) {
            return lodMatcher.replaceFirst(
                    Matcher.quoteReplacement(lodMatcher.group(1) + "lod=" + lod));
        }
        return baseImg + (baseImg.contains("?") ? "&" : "?") + "lod=" + lod;
    }

    private static void ensureDiskCacheLoaded() {
        if (DISK_LOADED.get()) {
            return;
        }
        Context ctx = WeatherGoConfig.getAppContext();
        if (ctx == null) {
            return;
        }
        synchronized (DISK_LOCK) {
            if (DISK_LOADED.get()) {
                return;
            }
            File file = resolveDiskCacheFile(ctx);
            if (file != null && file.isFile()) {
                long nowWallMs = System.currentTimeMillis();
                long maxReasonableExpire = nowWallMs + SUCCESS_TTL_MS + 86_400_000L;
                try (FileInputStream fis = new FileInputStream(file)) {
                    Properties props = new Properties();
                    props.load(fis);
                    for (String key : props.stringPropertyNames()) {
                        String raw = props.getProperty(key);
                        if (raw == null) {
                            continue;
                        }
                        int sep = raw.indexOf('|');
                        if (sep <= 0 || sep >= raw.length() - 1) {
                            continue;
                        }
                        try {
                            int lod = Integer.parseInt(raw.substring(0, sep).trim());
                            long expireAt = Long.parseLong(raw.substring(sep + 1).trim());
                            if (expireAt > nowWallMs && expireAt <= maxReasonableExpire) {
                                LOD_CACHE.putIfAbsent(
                                        key, new LodEntry(lod, expireAt, true, nowWallMs));
                            }
                        } catch (NumberFormatException ignored) {
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            // Mark loaded ONLY after populating LOD_CACHE so concurrent readers never miss.
            DISK_LOADED.set(true);
        }
    }

    private static void saveDiskCacheAtomic() {
        Context ctx = WeatherGoConfig.getAppContext();
        if (ctx == null) {
            return;
        }
        File file = resolveDiskCacheFile(ctx);
        if (file == null) {
            return;
        }
        synchronized (DISK_LOCK) {
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            long nowWallMs = System.currentTimeMillis();
            Properties props = new Properties();
            for (Map.Entry<String, LodEntry> e : LOD_CACHE.entrySet()) {
                LodEntry v = e.getValue();
                if (v != null && v.persistent && !v.isExpired(nowWallMs)) {
                    props.setProperty(e.getKey(), v.lod + "|" + v.expireAtWallMs);
                }
            }
            File tmp = new File(parent, file.getName() + ".tmp." + Process.myPid());
            try {
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    props.store(fos, "UnlockAI WeatherGo radar LOD cache");
                    fos.getFD().sync();
                }
                if (!tmp.renameTo(file)) {
                    try (FileOutputStream fos = new FileOutputStream(file)) {
                        props.store(fos, "UnlockAI WeatherGo radar LOD cache");
                    }
                    tmp.delete();
                }
            } catch (Throwable ignored) {
                try {
                    tmp.delete();
                } catch (Throwable ignored2) {
                }
            }
        }
    }

    private static File resolveDiskCacheFile(Context ctx) {
        try {
            File cacheDir = ctx.getCacheDir();
            return cacheDir != null ? new File(cacheDir, DISK_CACHE_FILE) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class UrlAccessor {
        final Object target;
        final Method getter;
        final String setterName;
        final String fieldName;

        UrlAccessor(Object target, Method getter, String setterName, String fieldName) {
            this.target = target;
            this.getter = getter;
            this.setterName = setterName;
            this.fieldName = fieldName;
        }

        String readUrl() throws Exception {
            getter.setAccessible(true);
            Object val = getter.invoke(target);
            if (!(val instanceof String)) {
                return null;
            }
            String trimmed = ((String) val).trim();
            return trimmed.isEmpty() ? null : trimmed;
        }

        void writeUrl(String url) {
            try {
                XposedHelpers.callMethod(target, setterName, url);
            } catch (Throwable ignored) {
                XposedHelpers.setObjectField(target, fieldName, url);
            }
        }
    }

    private static UrlAccessor resolveUrlAccessor(Object radar) throws Exception {
        if (radar == null) {
            return null;
        }
        Method getter = findZeroArgMethod(radar.getClass(), "getImage");
        if (getter != null) {
            return new UrlAccessor(radar, getter, "setImage", "image");
        }
        getter = findZeroArgMethod(radar.getClass(), "getImageUrl");
        if (getter != null) {
            return new UrlAccessor(radar, getter, "setImageUrl", "imageUrl");
        }
        Method nestedGetter = findZeroArgMethod(radar.getClass(), "getRadar");
        if (nestedGetter != null) {
            nestedGetter.setAccessible(true);
            Object nested = nestedGetter.invoke(radar);
            if (nested != null && nested != radar) {
                return resolveUrlAccessor(nested);
            }
        }
        return null;
    }

    private static Method findZeroArgMethod(Class<?> cls, String name) {
        if (cls == null || name == null) {
            return null;
        }
        try {
            return cls.getMethod(name);
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }
}
