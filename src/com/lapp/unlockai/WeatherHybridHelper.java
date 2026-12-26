package com.lapp.unlockai;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Enriches China CP (HUA/BW) Weather objects with TWC high-tier card data
 * (Radar, Pollen, ActivityForecast/LifeStyle, and unique Insight items)
 * using the app's built-in TwcWeatherAndLocationApi and ConvertRemoteWeather.
 *
 * Key design guarantees:
 * - Per-worker manual refresh tracking + generation counter: background refreshes never
 *   stomp manual refreshes, overlapping workers never clear each other, and no-pollen /
 *   winter cities saved multiple times within the same manual refresh never double-fetch.
 * - Active cancellation on timeout: interrupts the pool task and throws
 *   CancellationException from the Flow collector to halt upstream emissions.
 * - Graceful manual-refresh fallback: if a manual TWC fetch fails or times out while a
 *   non-expired (<15m) cache entry exists, reuses that valid cache so cards do not vanish.
 * - Negative caching & concurrency deduplication for TwcSearchApi coordinate resolution.
 * - Non-blocking radar apiKey & LOD handling delegated to WeatherRadarTuner.
 */
final class WeatherHybridHelper {
    private static final long TWC_TIMEOUT_SEC = 60L;
    private static final long SEARCH_TIMEOUT_SEC = 15L;
    private static final long CONVERT_TIMEOUT_SEC = 15L;
    private static final long CACHE_TTL_MS = 15L * 60L * 1000L;
    private static final long MANUAL_REFRESH_WINDOW_MS = 120L * 1000L;
    private static final long SEARCH_ERROR_COOLDOWN_MS = 10L * 60L * 1000L;
    private static final long SEARCH_NOT_FOUND_COOLDOWN_MS = 30L * 60L * 1000L;
    private static final int MAX_TWC_CACHE_ENTRIES = 32;
    private static final int MAX_CITY_COORD_CACHE_ENTRIES = 64;

    private static final String TWC_WEATHER_API_CLASS =
            "com.samsung.android.weather.networkapi.api.api.twc.TwcWeatherAndLocationApi";
    private static final String TWC_SEARCH_API_CLASS =
            "com.samsung.android.weather.networkapi.api.api.twc.TwcSearchApi";
    private static final String GEOCODE_CLASS =
            "com.samsung.android.weather.networkapi.api.model.input.Geocode";
    private static final String UNIT_GROUP_METRIC_CLASS =
            "com.samsung.android.weather.networkapi.api.model.input.UnitGroup$Metric";
    private static final String WEATHER_CLASS =
            "com.samsung.android.weather.domain.entity.weather.Weather";
    private static final String NETWORK_SERVICE_INJECTOR_CLASS =
            "com.samsung.android.weather.networkapi.di.NetworkServiceInjector";
    private static final String TWC_PROVIDER_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$TheWeatherChannel";
    private static final String DEFAULT_TWC_BASE_URL = "https://api.weather.com/";

    private static final AtomicInteger HYBRID_THREAD_SEQ = new AtomicInteger(1);
    private static final ExecutorService HYBRID_EXECUTOR = Executors.newFixedThreadPool(3, r -> {
        Thread t = new Thread(r, "UnlockAI-WeatherHybrid-" + HYBRID_THREAD_SEQ.getAndIncrement());
        t.setDaemon(true);
        return t;
    });
    private static final AtomicInteger SEARCH_THREAD_SEQ = new AtomicInteger(1);
    private static final ExecutorService SEARCH_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "UnlockAI-WeatherSearch-" + SEARCH_THREAD_SEQ.getAndIncrement());
        t.setDaemon(true);
        return t;
    });

    private static final ConcurrentHashMap<String, CacheEntry> TWC_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CoordEntry> CITY_COORD_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, InFlightTask<Object>> IN_FLIGHT_FETCH =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, InFlightTask<double[]>> IN_FLIGHT_SEARCH =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Long> ACTIVE_MANUAL_WORKERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, Long> FINISHED_MANUAL_WORKERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Long> FAILED_MANUAL_GEN =
            new ConcurrentHashMap<>();
    private static final AtomicLong MANUAL_REFRESH_GEN = new AtomicLong(0L);

    private static final AtomicBoolean LOGGED_MERGE_SUCCESS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CREDS_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FETCH_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SEARCH_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MERGE_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONVERTER_READY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TWC_CREDS = new AtomicBoolean(false);

    private static volatile Object sConvertRemoteWeather;
    private static volatile String sTwcApiKey;
    private static volatile String sTwcBaseUrl;
    private static volatile String sTwcPartnerCode;

    private static final class CacheEntry {
        final Object twcWeather;
        final long timestampMs;
        final long manualRefreshGen;

        CacheEntry(Object twcWeather, long timestampMs, long manualRefreshGen) {
            this.twcWeather = twcWeather;
            this.timestampMs = timestampMs;
            this.manualRefreshGen = manualRefreshGen;
        }
    }

    private static final class CoordEntry {
        final double[] coords;
        final long timestampMs;
        final long expireAtMs;

        CoordEntry(double[] coords, long timestampMs, long expireAtMs) {
            this.coords = coords;
            this.timestampMs = timestampMs;
            this.expireAtMs = expireAtMs;
        }

        boolean isExpired(long nowMs) {
            return nowMs >= expireAtMs;
        }
    }

    private static final class InFlightTask<T> {
        final CompletableFuture<T> result = new CompletableFuture<>();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile Future<?> workerFuture;

        void cancelOnTimeout() {
            cancelled.set(true);
            Future<?> wf = workerFuture;
            if (wf != null) {
                wf.cancel(true);
            }
            result.complete(null);
        }
    }

    private WeatherHybridHelper() {
    }

    static void setConvertRemoteWeather(Object instance) {
        if (instance == null) {
            return;
        }
        sConvertRemoteWeather = instance;
        if (LOGGED_CONVERTER_READY.compareAndSet(false, true)) {
            HookEntry.logI("WeatherHybridHelper: captured ConvertRemoteWeather instance");
        }
    }

    static void captureTwcCredentials(Object forecastProviderParams) {
        if (forecastProviderParams == null) {
            return;
        }
        try {
            Object apiKeyObj = XposedHelpers.callMethod(forecastProviderParams, "getTwcApiKey");
            if (isNonEmptyString(apiKeyObj)) {
                sTwcApiKey = ((String) apiKeyObj).trim();
            }
            Object partnerObj = XposedHelpers.callMethod(
                    forecastProviderParams, "getTwcPartnerCode");
            if (isNonEmptyString(partnerObj)) {
                sTwcPartnerCode = ((String) partnerObj).trim();
            }
            if (LOGGED_TWC_CREDS.compareAndSet(false, true)) {
                int keyLen = sTwcApiKey != null ? sTwcApiKey.length() : 0;
                boolean hasPartner = sTwcPartnerCode != null && !sTwcPartnerCode.isEmpty();
                HookEntry.logI(
                        "WeatherHybridHelper: captured TWC creds keyLen="
                                + keyLen
                                + ", hasPartner="
                                + hasPartner);
            }
        } catch (Throwable t) {
            if (LOGGED_CREDS_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: captureTwcCredentials failed", t);
            }
        }
    }

    static void captureTwcBaseUrlIfNeeded(ClassLoader cl, Context appContext) {
        if (sTwcBaseUrl != null && !sTwcBaseUrl.isEmpty()) {
            return;
        }
        if (cl == null) {
            return;
        }
        try {
            Class<?> injectorCls = XposedHelpers.findClass(NETWORK_SERVICE_INJECTOR_CLASS, cl);
            Object injector = XposedHelpers.getStaticObjectField(injectorCls, "INSTANCE");
            Context ctx = appContext;
            if (ctx == null && injector != null) {
                try {
                    Object appObj = XposedHelpers.getObjectField(injector, "application");
                    if (appObj instanceof Context) {
                        ctx = (Context) appObj;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (ctx != null && injector != null) {
                Class<?> twcProviderCls = XposedHelpers.findClass(TWC_PROVIDER_CLASS, cl);
                Object twcProvider = XposedHelpers.getStaticObjectField(twcProviderCls, "INSTANCE");
                Object baseUrlObj = XposedHelpers.callMethod(
                        injector, "getBaseUrl", ctx, twcProvider);
                if (isNonEmptyString(baseUrlObj)) {
                    String trimmed = ((String) baseUrlObj).trim();
                    sTwcBaseUrl = trimmed.endsWith("/") ? trimmed : (trimmed + "/");
                    return;
                }
            }
        } catch (Throwable t) {
            if (LOGGED_CREDS_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: captureTwcBaseUrl failed, using default", t);
            }
        }
        if (sTwcBaseUrl == null || sTwcBaseUrl.isEmpty()) {
            sTwcBaseUrl = DEFAULT_TWC_BASE_URL;
        }
    }

    static String getTwcBaseUrl() {
        return sTwcBaseUrl;
    }

    static String getTwcApiKey() {
        return sTwcApiKey;
    }

    static String getTwcPartnerCode() {
        return sTwcPartnerCode;
    }

    static void onRefreshWorkerStarted(Object worker, boolean isManual) {
        if (!isManual || worker == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        pruneExpiredWorkerMap(ACTIVE_MANUAL_WORKERS, now);
        pruneExpiredWorkerMap(FINISHED_MANUAL_WORKERS, now);
        int workerId = System.identityHashCode(worker);
        // Ignore final coroutine resume of a worker that already invoked success/failure/idle/cancel.
        Long finishedUntil = FINISHED_MANUAL_WORKERS.get(workerId);
        if (finishedUntil != null && now <= finishedUntil) {
            return;
        }
        Long prev = ACTIVE_MANUAL_WORKERS.put(workerId, now + MANUAL_REFRESH_WINDOW_MS);
        // RefreshWorker.run is a suspend function and can be re-entered on coroutine resume;
        // only advance generation when a new manual worker instance starts.
        if (prev == null) {
            MANUAL_REFRESH_GEN.incrementAndGet();
        }
    }

    static void onRefreshWorkerEnded(Object worker) {
        if (worker == null) {
            return;
        }
        int workerId = System.identityHashCode(worker);
        Long removed = ACTIVE_MANUAL_WORKERS.remove(workerId);
        if (removed != null) {
            long now = SystemClock.elapsedRealtime();
            pruneExpiredWorkerMap(FINISHED_MANUAL_WORKERS, now);
            FINISHED_MANUAL_WORKERS.put(workerId, now + MANUAL_REFRESH_WINDOW_MS);
        }
    }

    private static void pruneExpiredWorkerMap(ConcurrentHashMap<Integer, Long> map, long now) {
        for (Map.Entry<Integer, Long> e : map.entrySet()) {
            Long deadline = e.getValue();
            if (deadline == null || now > deadline) {
                map.remove(e.getKey(), deadline);
            }
        }
    }

    private static long getActiveManualRefreshGen() {
        if (ACTIVE_MANUAL_WORKERS.isEmpty()) {
            return 0L;
        }
        long now = SystemClock.elapsedRealtime();
        pruneExpiredWorkerMap(ACTIVE_MANUAL_WORKERS, now);
        return ACTIVE_MANUAL_WORKERS.isEmpty() ? 0L : MANUAL_REFRESH_GEN.get();
    }

    static void enrichChinaWeatherIfNeeded(ClassLoader cl, Object cnWeather, Object targetUnits) {
        if (cl == null || cnWeather == null || targetUnits == null) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return;
        }
        if (sConvertRemoteWeather == null) {
            return;
        }
        if (sTwcBaseUrl == null || sTwcBaseUrl.isEmpty()) {
            captureTwcBaseUrlIfNeeded(cl, WeatherGoConfig.getAppContext());
        }

        long manualGen = getActiveManualRefreshGen();
        boolean isManual = manualGen > 0L;
        boolean hasRadar = hasUsableRadar(cnWeather);
        if (!isManual && hasRadar) {
            // Background save of an already-enriched object: keep radar tuned and skip re-fetch.
            WeatherRadarTuner.tuneWeatherRadarsNonBlocking(cnWeather);
            return;
        }

        double[] coords = extractLatLon(cnWeather);
        if (coords == null) {
            coords = resolveCoordsViaTwcSearch(cl, cnWeather);
        }
        if (coords == null) {
            return;
        }

        double lat = coords[0];
        double lon = coords[1];
        String cacheKey = extractUnitKey(targetUnits)
                + "|"
                + String.format(Locale.US, "%.2f,%.2f", lat, lon);

        long now = SystemClock.elapsedRealtime();
        CacheEntry validEntry = TWC_CACHE.get(cacheKey);
        if (validEntry != null && (now - validEntry.timestampMs) >= CACHE_TTL_MS) {
            TWC_CACHE.remove(cacheKey, validEntry);
            validEntry = null;
        }

        if (!isManual) {
            if (validEntry != null) {
                mergeIntoChinaWeather(cnWeather, validEntry.twcWeather);
                return;
            }
            Object twcWeather = fetchTwcWeatherBlocking(cl, cacheKey, lat, lon, targetUnits);
            if (twcWeather == null) {
                return;
            }
            putTwcCache(cacheKey, twcWeather, 0L, false);
            mergeIntoChinaWeather(cnWeather, twcWeather);
            return;
        }

        // Manual refresh: if this city was already fetched (or already failed/timed out) in
        // the exact same manual refresh generation, avoid double-fetching or double-waiting.
        if (validEntry != null && validEntry.manualRefreshGen == manualGen) {
            if (!hasRadar) {
                mergeIntoChinaWeather(cnWeather, validEntry.twcWeather);
            } else {
                WeatherRadarTuner.tuneWeatherRadarsNonBlocking(cnWeather);
            }
            return;
        }
        Long failedGen = FAILED_MANUAL_GEN.get(cacheKey);
        if (failedGen != null && failedGen == manualGen) {
            if (validEntry != null && !hasRadar) {
                mergeIntoChinaWeather(cnWeather, validEntry.twcWeather);
            }
            return;
        }

        Object twcWeather = fetchTwcWeatherBlocking(cl, cacheKey, lat, lon, targetUnits);
        if (twcWeather != null) {
            FAILED_MANUAL_GEN.remove(cacheKey);
            putTwcCache(cacheKey, twcWeather, manualGen, true);
            mergeIntoChinaWeather(cnWeather, twcWeather);
            return;
        }

        recordFailedManualGen(cacheKey, manualGen);
        // Manual refresh failed/timed out: fall back to still-valid (<15m) cache so cards stay.
        if (validEntry != null) {
            mergeIntoChinaWeather(cnWeather, validEntry.twcWeather);
        }
    }

    private static void recordFailedManualGen(String key, long manualGen) {
        if (FAILED_MANUAL_GEN.size() >= MAX_TWC_CACHE_ENTRIES
                && !FAILED_MANUAL_GEN.containsKey(key)) {
            FAILED_MANUAL_GEN.clear();
        }
        FAILED_MANUAL_GEN.put(key, manualGen);
    }

    private static String extractUnitKey(Object targetUnits) {
        if (targetUnits == null) {
            return "default";
        }
        String key = targetUnits.toString().trim();
        return key.isEmpty() ? "default" : key;
    }

    private static void putTwcCache(
            String key, Object twcWeather, long manualRefreshGen, boolean overwrite) {
        long now = SystemClock.elapsedRealtime();
        for (Map.Entry<String, CacheEntry> e : TWC_CACHE.entrySet()) {
            CacheEntry val = e.getValue();
            if (val != null && (now - val.timestampMs) >= CACHE_TTL_MS) {
                TWC_CACHE.remove(e.getKey(), val);
            }
        }
        if (TWC_CACHE.size() >= MAX_TWC_CACHE_ENTRIES && !TWC_CACHE.containsKey(key)) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<String, CacheEntry> e : TWC_CACHE.entrySet()) {
                CacheEntry val = e.getValue();
                if (val != null && val.timestampMs < oldestTs) {
                    oldestTs = val.timestampMs;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey != null) {
                TWC_CACHE.remove(oldestKey);
            }
        }
        CacheEntry fresh = new CacheEntry(twcWeather, now, manualRefreshGen);
        if (overwrite) {
            TWC_CACHE.put(key, fresh);
        } else {
            TWC_CACHE.putIfAbsent(key, fresh);
        }
    }

    private static void putCityCoordCache(String key, double[] coords, long ttlMs) {
        long now = SystemClock.elapsedRealtime();
        for (Map.Entry<String, CoordEntry> e : CITY_COORD_CACHE.entrySet()) {
            CoordEntry val = e.getValue();
            if (val != null && val.isExpired(now)) {
                CITY_COORD_CACHE.remove(e.getKey(), val);
            }
        }
        if (CITY_COORD_CACHE.size() >= MAX_CITY_COORD_CACHE_ENTRIES
                && !CITY_COORD_CACHE.containsKey(key)) {
            String oldestKey = null;
            long oldestTs = Long.MAX_VALUE;
            for (Map.Entry<String, CoordEntry> e : CITY_COORD_CACHE.entrySet()) {
                CoordEntry val = e.getValue();
                if (val != null && val.timestampMs < oldestTs) {
                    oldestTs = val.timestampMs;
                    oldestKey = e.getKey();
                }
            }
            if (oldestKey != null) {
                CITY_COORD_CACHE.remove(oldestKey);
            }
        }
        long expireAt = (ttlMs == Long.MAX_VALUE) ? Long.MAX_VALUE : (now + ttlMs);
        CITY_COORD_CACHE.put(key, new CoordEntry(coords, now, expireAt));
    }

    private static Object fetchTwcWeatherBlocking(
            ClassLoader cl,
            String coordKey,
            double lat,
            double lon,
            Object targetUnits) {
        InFlightTask<Object> created = new InFlightTask<>();
        InFlightTask<Object> existing = IN_FLIGHT_FETCH.putIfAbsent(coordKey, created);
        InFlightTask<Object> active = existing != null ? existing : created;

        if (existing == null) {
            created.workerFuture = HYBRID_EXECUTOR.submit(() -> {
                try {
                    Object fetched = fetchTwcWeather(
                            cl, lat, lon, targetUnits, created.cancelled);
                    if (fetched == null
                            && !created.cancelled.get()
                            && LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
                        HookEntry.logE("WeatherHybridHelper: TWC fetch returned null", null);
                    }
                    created.result.complete(fetched);
                } catch (Throwable t) {
                    if (!created.cancelled.get()
                            && !(t instanceof InterruptedException)
                            && !(t instanceof CancellationException)
                            && LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
                        HookEntry.logE("WeatherHybridHelper: TWC fetch failed", t);
                    }
                    created.result.complete(null);
                } finally {
                    IN_FLIGHT_FETCH.remove(coordKey, created);
                }
            });
        }

        try {
            return active.result.get(TWC_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (TimeoutException t) {
            active.cancelOnTimeout();
            IN_FLIGHT_FETCH.remove(coordKey, active);
            if (LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
                HookEntry.logE(
                        "WeatherHybridHelper: TWC fetch timed out after " + TWC_TIMEOUT_SEC + "s",
                        t);
            }
            return null;
        } catch (Throwable t) {
            if (t instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: waiting for TWC fetch failed", t);
            }
            return null;
        }
    }

    private static Object fetchTwcWeather(
            ClassLoader cl,
            double lat,
            double lon,
            Object targetUnits,
            AtomicBoolean cancelled) throws Exception {
        if (cancelled.get()) {
            return null;
        }
        Class<?> geocodeCls = XposedHelpers.findClass(GEOCODE_CLASS, cl);
        Object geocode = geocodeCls.getConstructor(double.class, double.class).newInstance(lat, lon);

        Class<?> unitMetricCls = XposedHelpers.findClass(UNIT_GROUP_METRIC_CLASS, cl);
        Object unitMetric = XposedHelpers.getStaticObjectField(unitMetricCls, "INSTANCE");

        Class<?> twcApiCls = XposedHelpers.findClass(TWC_WEATHER_API_CLASS, cl);
        Object twcApi = XposedHelpers.getStaticObjectField(twcApiCls, "INSTANCE");

        Object flow = XposedHelpers.callMethod(
                twcApi, "fetchWeatherAndLocation", geocode, unitMetric, 0);
        if (flow == null || cancelled.get()) {
            return null;
        }
        Object container = collectFlowFirst(cl, flow, TWC_TIMEOUT_SEC, cancelled);
        if (container == null || cancelled.get()) {
            return null;
        }

        Method collectMethod = findFlowCollectMethod(flow.getClass());
        if (collectMethod == null) {
            return null;
        }
        Class<?> contIface = collectMethod.getParameterTypes()[1];
        Class<?> ctxIface = contIface.getMethod("getContext").getReturnType();
        Object emptyCtxProxy = createEmptyCoroutineContextProxy(cl, ctxIface);
        return convertContainerToWeather(cl, container, targetUnits, emptyCtxProxy);
    }

    private static Object collectFlowFirst(
            ClassLoader cl, Object flow, long timeoutSec, AtomicBoolean cancelled)
            throws Exception {
        Method collectMethod = findFlowCollectMethod(flow.getClass());
        if (collectMethod == null) {
            throw new NoSuchMethodException("Flow.collect(collector, continuation) not found");
        }
        Class<?> collectorIface = collectMethod.getParameterTypes()[0];
        Class<?> contIface = collectMethod.getParameterTypes()[1];
        Class<?> ctxIface = contIface.getMethod("getContext").getReturnType();

        Object emptyCtxProxy = createEmptyCoroutineContextProxy(cl, ctxIface);
        Object unitValue = resolveKotlinUnitOrNull(cl);

        CompletableFuture<Object> resultFuture = new CompletableFuture<>();
        Object collectorProxy = Proxy.newProxyInstance(
                cl,
                new Class<?>[]{collectorIface},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("emit".equals(name)) {
                        if (cancelled.get()) {
                            throw new CancellationException("WeatherGo flow collection cancelled");
                        }
                        if (args != null && args.length >= 1 && args[0] != null) {
                            resultFuture.complete(args[0]);
                        }
                        return unitValue;
                    }
                    return handleObjectMethod(proxy, name, args);
                });

        Object collectContProxy = createContinuationProxy(
                cl, contIface, emptyCtxProxy, resultFuture, true);

        Object ret;
        try {
            ret = collectMethod.invoke(flow, collectorProxy, collectContProxy);
        } catch (Throwable t) {
            if (resultFuture.isDone() && !resultFuture.isCompletedExceptionally()) {
                return resultFuture.getNow(null);
            }
            Throwable unwrapped = unwrapCancellation(t);
            if (unwrapped instanceof CancellationException) {
                return resultFuture.isDone() ? resultFuture.getNow(null) : null;
            }
            resultFuture.completeExceptionally(t);
            throw (t instanceof Exception) ? (Exception) t : new RuntimeException(t);
        }

        if (!isCoroutineSuspended(ret)) {
            return resultFuture.isDone() ? resultFuture.getNow(null) : null;
        }
        try {
            return resultFuture.get(timeoutSec, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            cancelled.set(true);
            throw e;
        } catch (InterruptedException e) {
            cancelled.set(true);
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    private static Throwable unwrapCancellation(Throwable t) {
        Throwable cur = t;
        int depth = 0;
        while (cur != null && depth < 6) {
            if (cur instanceof CancellationException) {
                return cur;
            }
            cur = cur.getCause();
            depth++;
        }
        return t;
    }

    private static boolean isCoroutineSuspended(Object ret) {
        if (ret instanceof Enum) {
            return "COROUTINE_SUSPENDED".equals(((Enum<?>) ret).name());
        }
        return "COROUTINE_SUSPENDED".equals(String.valueOf(ret));
    }

    private static Object convertContainerToWeather(
            ClassLoader cl,
            Object container,
            Object targetUnits,
            Object emptyCtxProxy) throws Exception {
        Object converter = sConvertRemoteWeather;
        if (converter == null) {
            return null;
        }
        Method invokeMethod = findConvertInvokeMethod(converter.getClass());
        if (invokeMethod == null) {
            throw new NoSuchMethodException("ConvertRemoteWeather.invoke*(3 args) not found");
        }

        Class<?> contIface = invokeMethod.getParameterTypes()[2];
        CompletableFuture<Object> convertFuture = new CompletableFuture<>();
        Object convertContProxy = createContinuationProxy(
                cl, contIface, emptyCtxProxy, convertFuture, false);

        Object ret = invokeMethod.invoke(converter, container, targetUnits, convertContProxy);
        Class<?> weatherCls = XposedHelpers.findClass(WEATHER_CLASS, cl);
        if (weatherCls.isInstance(ret)) {
            return ret;
        }
        if (!isCoroutineSuspended(ret)) {
            return null;
        }
        Object twcWeather = convertFuture.get(CONVERT_TIMEOUT_SEC, TimeUnit.SECONDS);
        return weatherCls.isInstance(twcWeather) ? twcWeather : null;
    }

    private static void mergeIntoChinaWeather(Object cnWeather, Object twcWeather) {
        boolean mergedAny = false;
        boolean hasRadar = false;
        int suppsCount = 0;
        int pollenIdxCount = 0;
        int lifeCount = 0;
        int insightsCount = 0;

        // 1. Radar & supplements (synchronous apiKey + strictly non-blocking LOD tuning)
        try {
            String twcKey = sTwcApiKey;
            Object radar = XposedHelpers.callMethod(twcWeather, "getRadar");
            if (radar != null) {
                WeatherRadarTuner.ensureApiKey(radar, twcKey);
                WeatherRadarTuner.tuneRadarObjectNonBlocking(radar);
                XposedHelpers.callMethod(cnWeather, "setRadar", radar);
                hasRadar = true;
                mergedAny = true;
            }
            Object supps = XposedHelpers.callMethod(twcWeather, "getRadarSupplements");
            if (supps instanceof List && !((List<?>) supps).isEmpty()) {
                List<Object> dedupSupps = new ArrayList<>();
                Set<Integer> seenRadarTypes = new HashSet<>();
                for (Object supp : (List<?>) supps) {
                    if (supp == null) {
                        continue;
                    }
                    Integer rType = extractRadarType(supp);
                    if (rType == null || seenRadarTypes.add(rType)) {
                        WeatherRadarTuner.ensureApiKey(supp, twcKey);
                        WeatherRadarTuner.tuneRadarObjectNonBlocking(supp);
                        dedupSupps.add(supp);
                    }
                }
                if (!dedupSupps.isEmpty()) {
                    XposedHelpers.callMethod(cnWeather, "setRadarSupplements", dedupSupps);
                    suppsCount = dedupSupps.size();
                    mergedAny = true;
                }
            }
        } catch (Throwable t) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: merge radar failed", t);
            }
        }

        // 2. Pollen index (both PollenIndex object and Condition.indexList types 66/67/68)
        try {
            Object twcObs = XposedHelpers.callMethod(twcWeather, "getCurrentObservation");
            Object twcCond = twcObs != null ? XposedHelpers.callMethod(twcObs, "getCondition") : null;
            Object cnObs = XposedHelpers.callMethod(cnWeather, "getCurrentObservation");
            Object cnCond = cnObs != null ? XposedHelpers.callMethod(cnObs, "getCondition") : null;
            if (twcCond != null && cnCond != null) {
                Object pollen = XposedHelpers.callMethod(twcCond, "getPollenIndex");
                if (pollen != null) {
                    XposedHelpers.callMethod(cnCond, "setPollenIndex", pollen);
                    mergedAny = true;
                }
                Object twcIdxObj = XposedHelpers.callMethod(twcCond, "getIndexList");
                if (twcIdxObj instanceof List) {
                    List<Object> pollenIndexes = new ArrayList<>();
                    for (Object idxItem : (List<?>) twcIdxObj) {
                        if (isPollenIndexType(idxItem)) {
                            pollenIndexes.add(idxItem);
                        }
                    }
                    if (!pollenIndexes.isEmpty()) {
                        Object cnIdxObj = XposedHelpers.callMethod(cnCond, "getIndexList");
                        List<Object> mergedIndexes = new ArrayList<>();
                        if (cnIdxObj instanceof List) {
                            for (Object idxItem : (List<?>) cnIdxObj) {
                                if (idxItem != null && !isPollenIndexType(idxItem)) {
                                    mergedIndexes.add(idxItem);
                                }
                            }
                        }
                        mergedIndexes.addAll(pollenIndexes);
                        XposedHelpers.callMethod(cnCond, "setIndexList", mergedIndexes);
                        pollenIdxCount = pollenIndexes.size();
                        mergedAny = true;
                    }
                }
            }
        } catch (Throwable t) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: merge pollen failed", t);
            }
        }

        // 3. Activity forecast (LifeStyle): replace China list (missing icons / raw IDs) with TWC
        try {
            Object life = XposedHelpers.callMethod(twcWeather, "getLifeStyleContent");
            if (life instanceof List && !((List<?>) life).isEmpty()) {
                List<Object> lifeCopy = new ArrayList<>((List<?>) life);
                XposedHelpers.callMethod(cnWeather, "setLifeStyleContent", lifeCopy);
                lifeCount = lifeCopy.size();
                mergedAny = true;
            }
        } catch (Throwable t) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: merge lifeStyleContent failed", t);
            }
        }

        // 4. Insight content: keep China items and append unique TWC insightTypes
        try {
            Object cnInsightsObj = XposedHelpers.callMethod(cnWeather, "getInsightContent");
            Object twcInsightsObj = XposedHelpers.callMethod(twcWeather, "getInsightContent");
            if (twcInsightsObj instanceof List && !((List<?>) twcInsightsObj).isEmpty()) {
                List<Object> merged = new ArrayList<>();
                Set<Integer> seenTypes = new HashSet<>();
                if (cnInsightsObj instanceof List) {
                    for (Object item : (List<?>) cnInsightsObj) {
                        if (item == null) {
                            continue;
                        }
                        merged.add(item);
                        Integer type = extractInsightType(item);
                        if (type != null) {
                            seenTypes.add(type);
                        }
                    }
                }
                for (Object item : (List<?>) twcInsightsObj) {
                    if (item == null) {
                        continue;
                    }
                    Integer type = extractInsightType(item);
                    if (type == null || seenTypes.add(type)) {
                        merged.add(cloneInsightIfPossible(item));
                    }
                }
                for (int i = 0; i < merged.size(); i++) {
                    try {
                        XposedHelpers.setIntField(merged.get(i), "order", i);
                    } catch (Throwable ignored) {
                    }
                }
                XposedHelpers.callMethod(cnWeather, "setInsightContent", merged);
                insightsCount = merged.size();
                mergedAny = true;
            }
        } catch (Throwable t) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: merge insightContent failed", t);
            }
        }

        if (mergedAny && LOGGED_MERGE_SUCCESS.compareAndSet(false, true)) {
            HookEntry.logI(
                    "WeatherHybridHelper: merged TWC data (radar="
                            + hasRadar
                            + ", supps="
                            + suppsCount
                            + ", pollenIdx="
                            + pollenIdxCount
                            + ", life="
                            + lifeCount
                            + ", insights="
                            + insightsCount
                            + ")");
        }
    }

    private static Object cloneInsightIfPossible(Object item) {
        if (item == null) {
            return null;
        }
        try {
            Class<?> cls = item.getClass();
            for (Method m : cls.getDeclaredMethods()) {
                if (!"copy$default".equals(m.getName()) || !Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params.length < 3) {
                    continue;
                }
                if (!params[0].isAssignableFrom(cls)) {
                    continue;
                }
                if (params[params.length - 2] != int.class) {
                    continue;
                }
                Class<?> markerType = params[params.length - 1];
                if (markerType != Object.class
                        && !markerType.getName().endsWith("DefaultConstructorMarker")) {
                    continue;
                }
                Object[] args = new Object[params.length];
                args[0] = item;
                for (int i = 1; i < params.length - 2; i++) {
                    args[i] = defaultValueForType(params[i]);
                }
                args[params.length - 2] = -1;
                args[params.length - 1] = null;
                m.setAccessible(true);
                Object cloned = m.invoke(null, args);
                if (cloned != null) {
                    return cloned;
                }
            }
        } catch (Throwable ignored) {
        }
        return item;
    }

    private static Object defaultValueForType(Class<?> type) {
        if (!type.isPrimitive()) {
            return null;
        }
        if (type == boolean.class) return Boolean.FALSE;
        if (type == byte.class) return (byte) 0;
        if (type == short.class) return (short) 0;
        if (type == int.class) return 0;
        if (type == long.class) return 0L;
        if (type == float.class) return 0f;
        if (type == double.class) return 0d;
        if (type == char.class) return '\0';
        return null;
    }

    private static boolean isPollenIndexType(Object indexItem) {
        if (indexItem == null) {
            return false;
        }
        try {
            Object typeObj = XposedHelpers.callMethod(indexItem, "getType");
            if (typeObj instanceof Integer) {
                int t = (Integer) typeObj;
                return t == 66 || t == 67 || t == 68;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static Integer extractInsightType(Object insightItem) {
        try {
            Object val = XposedHelpers.callMethod(insightItem, "getInsightType");
            return val instanceof Integer ? (Integer) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Integer extractRadarType(Object radarSupp) {
        try {
            Object val = XposedHelpers.callMethod(radarSupp, "getRadarType");
            return val instanceof Integer ? (Integer) val : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean hasUsableRadar(Object cnWeather) {
        try {
            Object radar = XposedHelpers.callMethod(cnWeather, "getRadar");
            if (radar == null) {
                return false;
            }
            Object url = XposedHelpers.callMethod(radar, "getUrl");
            Object image = XposedHelpers.callMethod(radar, "getImage");
            return isNonEmptyString(url) || isNonEmptyString(image);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static double[] resolveCoordsViaTwcSearch(ClassLoader cl, Object cnWeather) {
        final String cityCacheKey;
        final String cityName;
        final String stateName;
        try {
            Object location = XposedHelpers.callMethod(cnWeather, "getLocation");
            if (location == null) {
                return null;
            }
            String key = safeTrimString(XposedHelpers.callMethod(location, "getKey"));
            cityName = safeTrimString(XposedHelpers.callMethod(location, "getCityName"));
            stateName = safeTrimString(XposedHelpers.callMethod(location, "getStateName"));
            cityCacheKey = !key.isEmpty() ? key : (cityName + "|" + stateName);
        } catch (Throwable ignored) {
            return null;
        }

        long now = SystemClock.elapsedRealtime();
        CoordEntry cached = CITY_COORD_CACHE.get(cityCacheKey);
        if (cached != null) {
            if (!cached.isExpired(now)) {
                return cached.coords;
            }
            CITY_COORD_CACHE.remove(cityCacheKey, cached);
        }
        if (cityName.isEmpty()) {
            return null;
        }

        InFlightTask<double[]> created = new InFlightTask<>();
        InFlightTask<double[]> existing = IN_FLIGHT_SEARCH.putIfAbsent(cityCacheKey, created);
        InFlightTask<double[]> active = existing != null ? existing : created;

        if (existing == null) {
            created.workerFuture = SEARCH_EXECUTOR.submit(() -> {
                try {
                    double[] resolved = executeTwcSearchForCoords(
                            cl, cityName, stateName, created.cancelled);
                    if (resolved != null) {
                        putCityCoordCache(cityCacheKey, resolved, Long.MAX_VALUE);
                    } else if (!created.cancelled.get()) {
                        // Confirmed not found (no network error): cache negative result for 30m.
                        putCityCoordCache(cityCacheKey, null, SEARCH_NOT_FOUND_COOLDOWN_MS);
                    }
                    created.result.complete(resolved);
                } catch (Throwable t) {
                    if (!created.cancelled.get()) {
                        putCityCoordCache(cityCacheKey, null, SEARCH_ERROR_COOLDOWN_MS);
                        if (!(t instanceof InterruptedException)
                                && !(t instanceof CancellationException)
                                && LOGGED_SEARCH_ERROR.compareAndSet(false, true)) {
                            HookEntry.logE(
                                    "WeatherHybridHelper: resolveCoordsViaTwcSearch failed", t);
                        }
                    }
                    created.result.complete(null);
                } finally {
                    IN_FLIGHT_SEARCH.remove(cityCacheKey, created);
                }
            });
        }

        try {
            return active.result.get(SEARCH_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (TimeoutException t) {
            active.cancelOnTimeout();
            IN_FLIGHT_SEARCH.remove(cityCacheKey, active);
            putCityCoordCache(cityCacheKey, null, SEARCH_ERROR_COOLDOWN_MS);
            if (LOGGED_SEARCH_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: TwcSearchApi timed out", t);
            }
            return null;
        } catch (Throwable t) {
            if (t instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }

    private static double[] executeTwcSearchForCoords(
            ClassLoader cl, String cityName, String stateName, AtomicBoolean cancelled)
            throws Exception {
        Class<?> searchApiCls = XposedHelpers.findClass(TWC_SEARCH_API_CLASS, cl);
        Object searchApi = XposedHelpers.getStaticObjectField(searchApiCls, "INSTANCE");

        String query = (!stateName.isEmpty() && !stateName.equals(cityName))
                ? (cityName + " " + stateName)
                : cityName;
        List<?> results = runTwcSearch(cl, searchApi, query, cancelled);
        if ((results == null || results.isEmpty())
                && !cancelled.get()
                && !query.equals(cityName)) {
            results = runTwcSearch(cl, searchApi, cityName, cancelled);
        }
        if (results == null || results.isEmpty()) {
            return null;
        }

        Object best = null;
        if (!stateName.isEmpty()) {
            for (Object item : results) {
                if (item == null) {
                    continue;
                }
                String ds = safeTrimString(
                        XposedHelpers.callMethod(item, "getDisplayStateName"));
                String os = safeTrimString(
                        XposedHelpers.callMethod(item, "getOriginalStateName"));
                if ((!ds.isEmpty() && (ds.contains(stateName) || stateName.contains(ds)))
                        || (!os.isEmpty() && (os.contains(stateName) || stateName.contains(os)))) {
                    best = item;
                    break;
                }
            }
        }
        if (best == null) {
            best = results.get(0);
        }
        if (best == null) {
            return null;
        }

        double lat = parseDoubleOrNaN(XposedHelpers.callMethod(best, "getLatitude"));
        double lon = parseDoubleOrNaN(XposedHelpers.callMethod(best, "getLongitude"));
        if (Double.isNaN(lat) || Double.isNaN(lon) || (lat == 0.0 && lon == 0.0)) {
            return null;
        }
        return new double[]{lat, lon};
    }

    private static List<?> runTwcSearch(
            ClassLoader cl, Object searchApi, String query, AtomicBoolean cancelled)
            throws Exception {
        if (cancelled.get()) {
            return null;
        }
        Object flow = XposedHelpers.callMethod(searchApi, "getSearch", query);
        if (flow == null || cancelled.get()) {
            return null;
        }
        Object result = collectFlowFirst(cl, flow, SEARCH_TIMEOUT_SEC, cancelled);
        return result instanceof List ? (List<?>) result : null;
    }

    private static String safeTrimString(Object obj) {
        return obj instanceof String ? ((String) obj).trim() : "";
    }

    private static boolean isNonEmptyString(Object value) {
        return value instanceof String && !((String) value).trim().isEmpty();
    }

    private static double[] extractLatLon(Object weather) {
        try {
            Object location = XposedHelpers.callMethod(weather, "getLocation");
            if (location == null) {
                return null;
            }
            double lat = parseDoubleOrNaN(XposedHelpers.callMethod(location, "getLatitude"));
            double lon = parseDoubleOrNaN(XposedHelpers.callMethod(location, "getLongitude"));
            if (Double.isNaN(lat) || Double.isNaN(lon) || (lat == 0.0 && lon == 0.0)) {
                return null;
            }
            return new double[]{lat, lon};
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static double parseDoubleOrNaN(Object raw) {
        if (raw == null) {
            return Double.NaN;
        }
        if (raw instanceof Number) {
            return ((Number) raw).doubleValue();
        }
        String s = raw.toString().trim();
        if (s.isEmpty()) {
            return Double.NaN;
        }
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException ignored) {
            return Double.NaN;
        }
    }

    private static Method findFlowCollectMethod(Class<?> flowCls) {
        for (Method m : flowCls.getMethods()) {
            if ("collect".equals(m.getName()) && m.getParameterCount() == 2) {
                Class<?>[] params = m.getParameterTypes();
                if (params[0].isInterface() && params[1].isInterface()) {
                    return m;
                }
            }
        }
        return null;
    }

    private static Method findConvertInvokeMethod(Class<?> converterCls) {
        for (Method m : converterCls.getMethods()) {
            if (m.getName().startsWith("invoke") && m.getParameterCount() == 3) {
                return m;
            }
        }
        return null;
    }

    private static Object createEmptyCoroutineContextProxy(ClassLoader cl, Class<?> ctxIface) {
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            if ("get".equals(name)) {
                return null;
            }
            if ("fold".equals(name) && args != null && args.length >= 1) {
                return args[0];
            }
            if ("minusKey".equals(name)) {
                return proxy;
            }
            if ("plus".equals(name) && args != null && args.length >= 1) {
                return args[0];
            }
            if ("hashCode".equals(name)) {
                return 0;
            }
            if ("equals".equals(name)) {
                return args != null && args.length == 1 && args[0] == proxy;
            }
            if ("toString".equals(name)) {
                return "EmptyCoroutineContext";
            }
            return null;
        };
        return Proxy.newProxyInstance(cl, new Class<?>[]{ctxIface}, handler);
    }

    private static Object createContinuationProxy(
            ClassLoader cl,
            Class<?> contIface,
            Object emptyCtxProxy,
            CompletableFuture<Object> future,
            boolean completeNullIfPending) {
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            if ("getContext".equals(name)) {
                return emptyCtxProxy;
            }
            if ("resumeWith".equals(name)) {
                Object result = (args != null && args.length >= 1) ? args[0] : null;
                if (isKotlinFailure(result)) {
                    Throwable ex = extractKotlinFailureException(result);
                    if (future.isDone()) {
                        return null;
                    }
                    future.completeExceptionally(
                            ex != null ? ex : new RuntimeException("Kotlin coroutine failed"));
                } else if (completeNullIfPending) {
                    if (!future.isDone()) {
                        future.complete(null);
                    }
                } else {
                    future.complete(result);
                }
                return null;
            }
            return handleObjectMethod(proxy, name, args);
        };
        return Proxy.newProxyInstance(cl, new Class<?>[]{contIface}, handler);
    }

    private static boolean isKotlinFailure(Object result) {
        return result != null && result.getClass().getName().contains("Failure");
    }

    private static Throwable extractKotlinFailureException(Object failure) {
        try {
            Object ex = XposedHelpers.getObjectField(failure, "exception");
            return ex instanceof Throwable ? (Throwable) ex : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object resolveKotlinUnitOrNull(ClassLoader cl) {
        try {
            Class<?> unitCls = XposedHelpers.findClass("kotlin.Unit", cl);
            return XposedHelpers.getStaticObjectField(unitCls, "INSTANCE");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object handleObjectMethod(Object proxy, String name, Object[] args) {
        if ("hashCode".equals(name)) {
            return System.identityHashCode(proxy);
        }
        if ("equals".equals(name)) {
            return args != null && args.length == 1 && args[0] == proxy;
        }
        if ("toString".equals(name)) {
            return proxy.getClass().getName()
                    + "@"
                    + Integer.toHexString(System.identityHashCode(proxy));
        }
        return null;
    }
}
