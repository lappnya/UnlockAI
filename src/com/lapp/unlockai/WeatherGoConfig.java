package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared WeatherGo configuration synchronizer used by Samsung Weather
 * (com.sec.android.daemonapp) and the experimental Weather Wallpaper hooks
 * (DressRoom / SpriteWallpaper).
 *
 * Reads from UnlockAI's isolated ContentProvider endpoint:
 * content://com.lapp.unlockai.config/weathergo
 * with atomic per-process disk caching, immutable config snapshots, live
 * ContentObserver updates, and single-flight retry scheduling that never
 * self-cancels on the main thread.
 */
final class WeatherGoConfig {
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/weathergo");
    private static final String CONFIG_METHOD_GET = "get_weathergo_config";

    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_CP_TYPE = "weathergo_cp_type";
    private static final String KEY_COUNTRY_CODE = "weathergo_country_code";
    private static final String KEY_SALES_CODE = "weathergo_sales_code";
    private static final String KEY_FULL_REGION = "weathergo_full_region";
    private static final String KEY_WALLPAPER_PROBE = "weathergo_wallpaper_probe";

    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "UnlockAI-WeatherGoConfig");
        t.setDaemon(true);
        return t;
    });
    private static final Object REFRESH_LOCK = new Object();

    private static final AtomicBoolean HOOKED_APP_CREATE = new AtomicBoolean(false);
    private static final AtomicBoolean REFRESH_IN_FLIGHT = new AtomicBoolean(false);
    private static final AtomicBoolean PENDING_FORCED_REFRESH = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_SYNC = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);

    private static volatile String sLogTag = "WeatherGoConfig";
    private static volatile String sCacheFileName = "unlockai_weathergo_config.properties";
    private static volatile boolean sRequireWallpaperKeyInCache = false;
    private static volatile Listener sListener;

    private static volatile Context sAppContext;
    private static volatile boolean sObserverRegistered = false;
    private static volatile Snapshot sSnapshot = Snapshot.UNLOADED;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    interface Listener {
        void onConfigUpdated(Snapshot snapshot);
    }

    static final class Snapshot {
        static final Snapshot UNLOADED =
                new Snapshot(false, false, "TWC", "HK", "TGY", true, false);

        final boolean loaded;
        final boolean enabled;
        final String cpType;
        final String countryCode;
        final String salesCode;
        final boolean fullRegion;
        final boolean wallpaperProbe;

        Snapshot(
                boolean loaded,
                boolean enabled,
                String cpType,
                String countryCode,
                String salesCode,
                boolean fullRegion,
                boolean wallpaperProbe) {
            this.loaded = loaded;
            this.enabled = enabled;
            this.cpType = normalizeOrDefault(cpType, "TWC");
            this.countryCode = normalizeOrDefault(countryCode, "HK");
            this.salesCode = normalizeOrDefault(salesCode, "TGY");
            this.fullRegion = fullRegion;
            this.wallpaperProbe = wallpaperProbe;
        }

        boolean isActive() {
            return loaded && enabled;
        }

        boolean isChinaTarget() {
            return "HUA".equals(cpType) || "BW".equals(cpType);
        }

        boolean shouldSpoofRegion() {
            return isActive() && fullRegion && !isChinaTarget();
        }

        boolean shouldEnableChinaHybrid() {
            return isActive() && fullRegion && isChinaTarget();
        }

        boolean isWallpaperActive() {
            return isActive() && wallpaperProbe;
        }

        boolean sameValues(Snapshot other) {
            if (other == null) {
                return false;
            }
            return enabled == other.enabled
                    && fullRegion == other.fullRegion
                    && wallpaperProbe == other.wallpaperProbe
                    && cpType.equals(other.cpType)
                    && countryCode.equals(other.countryCode)
                    && salesCode.equals(other.salesCode);
        }

        private static String normalizeOrDefault(String raw, String fallback) {
            if (raw == null) {
                return fallback;
            }
            String trimmed = raw.trim();
            return trimmed.isEmpty() ? fallback : trimmed;
        }
    }

    private WeatherGoConfig() {
    }

    static void install(
            String logTag,
            String cacheFileName,
            boolean requireWallpaperKeyInCache,
            Listener listener) {
        if (logTag != null && !logTag.isEmpty()) {
            sLogTag = logTag;
        }
        if (cacheFileName != null && !cacheFileName.isEmpty()) {
            sCacheFileName = cacheFileName;
        }
        sRequireWallpaperKeyInCache = requireWallpaperKeyInCache;
        sListener = listener;
        hookApplicationLifecycleOnce();
    }

    static Context getAppContext() {
        Context cached = sAppContext;
        if (cached != null) {
            return cached;
        }
        return resolveAppContext();
    }

    static Snapshot getSnapshot() {
        return getSnapshot(null);
    }

    static Snapshot getSnapshot(Context hintCtx) {
        if (sAppContext == null && hintCtx != null) {
            ensureInitialized(hintCtx);
        }
        Context ctx = resolveAppContext();
        Snapshot snap = sSnapshot;
        if (ctx == null) {
            return snap;
        }
        if (!snap.loaded) {
            loadDiskCacheIfPresent(ctx);
            snap = sSnapshot;
        }
        long now = SystemClock.elapsedRealtime();
        if (!snap.loaded) {
            long lastAttempt = sLastAttemptElapsedMs;
            if (lastAttempt == 0L || (now - lastAttempt) >= CONFIG_RETRY_BACKOFF_MS) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    // Never advance sLastAttemptElapsedMs here; only refreshSync updates it
                    // after acquiring REFRESH_LOCK so the background worker never self-cancels.
                    scheduleAsyncRefresh(ctx, false);
                } else {
                    refreshSync(ctx, false);
                }
            }
            return sSnapshot;
        }
        if (sLastRefreshElapsedMs == 0L || (now - sLastRefreshElapsedMs) >= CONFIG_TTL_MS) {
            if (sLastAttemptElapsedMs == 0L
                    || (now - sLastAttemptElapsedMs) >= CONFIG_RETRY_BACKOFF_MS) {
                scheduleAsyncRefresh(ctx, false);
            }
        }
        return sSnapshot;
    }

    private static void hookApplicationLifecycleOnce() {
        if (!HOOKED_APP_CREATE.compareAndSet(false, true)) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object target = param.thisObject;
                            if (target instanceof Application) {
                                ensureInitialized((Application) target);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(sLogTag + ": hook Application.onCreate failed", t);
        }
    }

    static void ensureInitialized(Context ctx) {
        if (ctx == null) {
            return;
        }
        Context appCtx = ctx.getApplicationContext();
        if (appCtx == null) {
            appCtx = ctx;
        }
        sAppContext = appCtx;
        registerConfigObserverOnce(appCtx);

        boolean loadedFromCache = false;
        if (!sSnapshot.loaded) {
            loadedFromCache = loadDiskCacheIfPresent(appCtx);
        }
        if (loadedFromCache) {
            notifyListenerSafe(sSnapshot);
        }

        final Context refreshCtx = appCtx;
        if (!sSnapshot.loaded) {
            try {
                Future<?> f = CONFIG_EXECUTOR.submit(() -> refreshSync(refreshCtx, true));
                f.get(INIT_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
                // Bounded wait exceeded or interrupted; background refresh finishes & caches.
            }
        } else {
            scheduleAsyncRefresh(refreshCtx, true);
        }
    }

    private static void registerConfigObserverOnce(Context ctx) {
        if (sObserverRegistered) {
            return;
        }
        synchronized (REFRESH_LOCK) {
            if (sObserverRegistered) {
                return;
            }
            try {
                ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                    @Override
                    public void onChange(boolean selfChange) {
                        scheduleAsyncRefresh(ctx, true);
                    }
                };
                ctx.getContentResolver().registerContentObserver(CONFIG_URI, true, observer);
                sObserverRegistered = true;
            } catch (Throwable t) {
                HookEntry.logE(sLogTag + ": registerConfigObserver failed", t);
            }
        }
    }

    private static Context resolveAppContext() {
        Context cached = sAppContext;
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object app = XposedHelpers.callStaticMethod(atCls, "currentApplication");
            if (app instanceof Application) {
                ensureInitialized((Application) app);
                return sAppContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void scheduleAsyncRefresh(Context ctx, boolean force) {
        if (ctx == null) {
            return;
        }
        if (force) {
            PENDING_FORCED_REFRESH.set(true);
        }
        if (!REFRESH_IN_FLIGHT.compareAndSet(false, true)) {
            return;
        }
        final Context refreshCtx = ctx;
        try {
            CONFIG_EXECUTOR.execute(() -> runAsyncRefreshLoop(refreshCtx, force));
        } catch (Throwable t) {
            REFRESH_IN_FLIGHT.set(false);
            HookEntry.logE(sLogTag + ": scheduleAsyncRefresh failed", t);
        }
    }

    private static void runAsyncRefreshLoop(Context ctx, boolean initialForce) {
        try {
            boolean forced = PENDING_FORCED_REFRESH.getAndSet(false) || initialForce;
            refreshSync(ctx, forced);
            while (PENDING_FORCED_REFRESH.getAndSet(false)) {
                refreshSync(ctx, true);
            }
        } finally {
            REFRESH_IN_FLIGHT.set(false);
            // Close the tiny window where a forced onChange arrived right before clearing in-flight.
            if (PENDING_FORCED_REFRESH.get() && REFRESH_IN_FLIGHT.compareAndSet(false, true)) {
                try {
                    CONFIG_EXECUTOR.execute(() -> runAsyncRefreshLoop(ctx, true));
                } catch (Throwable ignored) {
                    REFRESH_IN_FLIGHT.set(false);
                }
            }
        }
    }

    private static void refreshSync(Context ctx, boolean force) {
        Snapshot notifySnap = null;
        synchronized (REFRESH_LOCK) {
            long now = SystemClock.elapsedRealtime();
            Snapshot prev = sSnapshot;
            if (!force) {
                if (prev.loaded
                        && sLastRefreshElapsedMs != 0L
                        && (now - sLastRefreshElapsedMs) < CONFIG_TTL_MS) {
                    return;
                }
                if ((!prev.loaded || sLastRefreshElapsedMs == 0L)
                        && sLastAttemptElapsedMs != 0L
                        && (now - sLastAttemptElapsedMs) < CONFIG_RETRY_BACKOFF_MS) {
                    return;
                }
            }
            sLastAttemptElapsedMs = now;
            try {
                Bundle res = ctx.getContentResolver().call(
                        CONFIG_URI,
                        CONFIG_METHOD_GET,
                        null,
                        null);
                if (res == null) {
                    return;
                }
                Snapshot next = new Snapshot(
                        true,
                        res.getBoolean(KEY_ENABLED, false),
                        res.getString(KEY_CP_TYPE, "TWC"),
                        res.getString(KEY_COUNTRY_CODE, "HK"),
                        res.getString(KEY_SALES_CODE, "TGY"),
                        res.getBoolean(KEY_FULL_REGION, true),
                        res.getBoolean(KEY_WALLPAPER_PROBE, false));

                boolean changed = !prev.loaded || !next.sameValues(prev);
                sSnapshot = next;
                sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
                LOGGED_CONFIG_ERROR.set(false);
                saveDiskCacheAtomic(ctx, next);

                if (changed) {
                    notifySnap = next;
                    if (LOGGED_CONFIG_SYNC.compareAndSet(false, true)) {
                        HookEntry.logI(
                                sLogTag
                                        + ": config synced enabled="
                                        + next.enabled
                                        + ", cp="
                                        + next.cpType
                                        + ", fullRegion="
                                        + next.fullRegion
                                        + ", region="
                                        + next.countryCode
                                        + "/"
                                        + next.salesCode
                                        + ", wallpaper="
                                        + next.wallpaperProbe);
                    }
                }
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE(sLogTag + ": refreshConfigSync failed", t);
                }
            }
        }
        if (notifySnap != null) {
            notifyListenerSafe(notifySnap);
        }
    }

    private static void notifyListenerSafe(Snapshot snap) {
        Listener listener = sListener;
        if (listener == null || snap == null || !snap.loaded) {
            return;
        }
        try {
            listener.onConfigUpdated(snap);
        } catch (Throwable t) {
            HookEntry.logE(sLogTag + ": onConfigUpdated listener failed", t);
        }
    }

    private static File resolveConfigCacheFile(Context ctx) {
        try {
            File cacheDir = ctx.getCacheDir();
            return cacheDir != null ? new File(cacheDir, sCacheFileName) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean loadDiskCacheIfPresent(Context ctx) {
        File file = resolveConfigCacheFile(ctx);
        if (file == null || !file.isFile()) {
            return false;
        }
        synchronized (REFRESH_LOCK) {
            if (sSnapshot.loaded) {
                return false;
            }
            try (FileInputStream fis = new FileInputStream(file)) {
                Properties p = new Properties();
                p.load(fis);
                String enabledVal = p.getProperty(KEY_ENABLED);
                if (enabledVal == null) {
                    return false;
                }
                String probeVal = p.getProperty(KEY_WALLPAPER_PROBE);
                if (sRequireWallpaperKeyInCache && probeVal == null) {
                    return false;
                }
                sSnapshot = new Snapshot(
                        true,
                        Boolean.parseBoolean(enabledVal),
                        p.getProperty(KEY_CP_TYPE, "TWC"),
                        p.getProperty(KEY_COUNTRY_CODE, "HK"),
                        p.getProperty(KEY_SALES_CODE, "TGY"),
                        Boolean.parseBoolean(p.getProperty(KEY_FULL_REGION, "true")),
                        Boolean.parseBoolean(probeVal != null ? probeVal : "false"));
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }

    private static void saveDiskCacheAtomic(Context ctx, Snapshot snap) {
        File file = resolveConfigCacheFile(ctx);
        if (file == null) {
            return;
        }
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        File tmp = new File(parent, file.getName() + ".tmp." + Process.myPid());
        try {
            Properties p = new Properties();
            p.setProperty(KEY_ENABLED, Boolean.toString(snap.enabled));
            p.setProperty(KEY_CP_TYPE, snap.cpType);
            p.setProperty(KEY_COUNTRY_CODE, snap.countryCode);
            p.setProperty(KEY_SALES_CODE, snap.salesCode);
            p.setProperty(KEY_FULL_REGION, Boolean.toString(snap.fullRegion));
            p.setProperty(KEY_WALLPAPER_PROBE, Boolean.toString(snap.wallpaperProbe));
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                p.store(fos, "UnlockAI WeatherGo config cache");
                fos.getFD().sync();
            }
            if (!tmp.renameTo(file)) {
                // Fallback direct write if rename across filesystem boundary ever fails.
                try (FileOutputStream fos = new FileOutputStream(file)) {
                    p.store(fos, "UnlockAI WeatherGo config cache");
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
