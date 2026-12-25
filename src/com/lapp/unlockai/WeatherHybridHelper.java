package com.lapp.unlockai;

import android.content.Context;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Enriches China CP (HUA/BW) Weather objects with TWC high-tier card data
 * (Radar, Pollen, ActivityForecast/LifeStyle, and unique Insight items)
 * using the app's built-in TwcWeatherAndLocationApi and ConvertRemoteWeather.
 */
final class WeatherHybridHelper {
    private static final long TWC_TIMEOUT_SEC = 60L;
    private static final long SEARCH_TIMEOUT_SEC = 15L;
    private static final long CONVERT_TIMEOUT_SEC = 15L;
    private static final long CACHE_TTL_MS = 15L * 60L * 1000L;
    private static final long MANUAL_REFRESH_WINDOW_MS = 120L * 1000L;
    private static final int MAX_TWC_CACHE_ENTRIES = 32;
    private static final int MAX_CITY_COORD_CACHE_ENTRIES = 64;
    private static final int[] RADAR_LOD_CANDIDATES = {9, 8, 7, 6};
    private static final int MAX_RADAR_LOD_CACHE_ENTRIES = 16;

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
    private static final String DEFAULT_TWC_BASE_URL = "https://api.weather.com";
    private static final Pattern API_KEY_PARAM_PATTERN =
            Pattern.compile("([?&])apiKey=([^&]*)");
    private static final Pattern LOD_PARAM_PATTERN =
            Pattern.compile("([?&])lod=([^&]*)");
    private static final Pattern PRODUCT_PARAM_PATTERN =
            Pattern.compile("[?&]product=([^&]*)");

    private static final ExecutorService HYBRID_EXECUTOR = Executors.newFixedThreadPool(3);
    private static final ConcurrentHashMap<String, CacheEntry> TWC_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CoordEntry> CITY_COORD_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompletableFuture<Object>> IN_FLIGHT =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Integer> RADAR_PRODUCT_LOD_CACHE =
            new ConcurrentHashMap<>();

    private static final AtomicBoolean LOGGED_MERGE_SUCCESS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CREDS_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FETCH_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SEARCH_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MERGE_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_RADAR_KEY_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONVERTER_READY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TWC_CREDS = new AtomicBoolean(false);

    private static final ThreadLocal<Boolean> IN_TWC_BASE_URL = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_TWC_AUTH = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_TWC_FETCH = new ThreadLocal<>();

    private static volatile Object sConvertRemoteWeather;
    private static volatile String sTwcApiKey;
    private static volatile String sTwcBaseUrl;
    private static volatile String sTwcPartnerCode;
    private static volatile long sManualRefreshUntilMs = 0L;

    private static final class CacheEntry {
        final Object twcWeather;
        final long timestampMs;

        CacheEntry(Object twcWeather, long timestampMs) {
            this.twcWeather = twcWeather;
            this.timestampMs = timestampMs;
        }
    }

    private static final class CoordEntry {
        final double[] coords;
        final long timestampMs;

        CoordEntry(double[] coords, long timestampMs) {
            this.coords = coords;
            this.timestampMs = timestampMs;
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
                    sTwcBaseUrl = ((String) baseUrlObj).trim();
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

    static void setInTwcBaseUrl(boolean active) {
        if (active) {
            IN_TWC_BASE_URL.set(Boolean.TRUE);
        } else {
            IN_TWC_BASE_URL.remove();
        }
    }

    static boolean isInTwcBaseUrl() {
        return Boolean.TRUE.equals(IN_TWC_BASE_URL.get());
    }

    static void setInTwcAuth(boolean active) {
        if (active) {
            IN_TWC_AUTH.set(Boolean.TRUE);
        } else {
            IN_TWC_AUTH.remove();
        }
    }

    static boolean isInTwcAuth() {
        return Boolean.TRUE.equals(IN_TWC_AUTH.get());
    }

    static void setInTwcFetch(boolean active) {
        if (active) {
            IN_TWC_FETCH.set(Boolean.TRUE);
        } else {
            IN_TWC_FETCH.remove();
        }
    }

    static boolean isInTwcFetch() {
        return Boolean.TRUE.equals(IN_TWC_FETCH.get());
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

    static void markManualRefreshStarted() {
        sManualRefreshUntilMs = SystemClock.elapsedRealtime() + MANUAL_REFRESH_WINDOW_MS;
    }

    static void markBackgroundRefreshStarted() {
        sManualRefreshUntilMs = 0L;
    }

    static void markManualRefreshEnded() {
        sManualRefreshUntilMs = 0L;
    }

    private static boolean isManualRefreshActive() {
        long until = sManualRefreshUntilMs;
        if (until <= 0L) {
            return false;
        }
        if (SystemClock.elapsedRealtime() > until) {
            sManualRefreshUntilMs = 0L;
            return false;
        }
        return true;
    }

    static void enrichChinaWeatherIfNeeded(ClassLoader cl, Object cnWeather, Object targetUnits) {
        if (cl == null || cnWeather == null || targetUnits == null) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return;
        }
        if (sTwcBaseUrl == null || sTwcBaseUrl.isEmpty()) {
            captureTwcBaseUrlIfNeeded(cl, null);
        }
        boolean isManual = isManualRefreshActive();
        boolean hasConv = sConvertRemoteWeather != null;
        boolean hasRadar = hasUsableRadar(cnWeather);
        boolean hasPollen = hasUsablePollen(cnWeather);
        if (!hasConv || (hasRadar && hasPollen) || (!isManual && hasRadar)) {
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
        CacheEntry entry = TWC_CACHE.get(cacheKey);
        if (entry != null && (now - entry.timestampMs) >= CACHE_TTL_MS) {
            TWC_CACHE.remove(cacheKey, entry);
            entry = null;
        }

        if (!isManual) {
            if (entry != null) {
                mergeIntoChinaWeather(cnWeather, entry.twcWeather);
                return;
            }
            Object twcWeather = fetchTwcWeatherBlocking(cl, cacheKey, lat, lon, targetUnits, false);
            if (twcWeather == null) {
                return;
            }
            putTwcCache(cacheKey, twcWeather, false);
            mergeIntoChinaWeather(cnWeather, twcWeather);
            return;
        }

        Object twcWeather = fetchTwcWeatherBlocking(cl, cacheKey, lat, lon, targetUnits, true);
        if (twcWeather == null) {
            return;
        }
        putTwcCache(cacheKey, twcWeather, true);
        mergeIntoChinaWeather(cnWeather, twcWeather);
    }

    private static String extractUnitKey(Object targetUnits) {
        if (targetUnits == null) {
            return "default";
        }
        String key = targetUnits.toString().trim();
        return key.isEmpty() ? "default" : key;
    }

    private static void putTwcCache(String key, Object twcWeather, boolean overwrite) {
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
        CacheEntry fresh = new CacheEntry(twcWeather, now);
        if (overwrite) {
            TWC_CACHE.put(key, fresh);
        } else {
            TWC_CACHE.putIfAbsent(key, fresh);
        }
    }

    private static void putCityCoordCache(String key, double[] coords) {
        long now = SystemClock.elapsedRealtime();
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
        CITY_COORD_CACHE.put(key, new CoordEntry(coords, now));
    }

    private static Object fetchTwcWeatherBlocking(
            ClassLoader cl,
            String coordKey,
            double lat,
            double lon,
            Object targetUnits,
            boolean forceNew) {
        CompletableFuture<Object> created = new CompletableFuture<>();
        CompletableFuture<Object> existing = IN_FLIGHT.putIfAbsent(coordKey, created);
        CompletableFuture<Object> active = existing != null ? existing : created;

        if (existing == null) {
            HYBRID_EXECUTOR.execute(() -> {
                try {
                    Object fetched = fetchTwcWeather(cl, lat, lon, targetUnits);
                    if (fetched == null && LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
                        HookEntry.logE("WeatherHybridHelper: TWC fetch returned null", null);
                    }
                    created.complete(fetched);
                } catch (Throwable t) {
                    if (LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
                        HookEntry.logE("WeatherHybridHelper: TWC fetch failed", t);
                    }
                    created.complete(null);
                } finally {
                    IN_FLIGHT.remove(coordKey, created);
                }
            });
        }

        try {
            return active.get(TWC_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (TimeoutException t) {
            if (LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: TWC fetch timed out after " + TWC_TIMEOUT_SEC + "s", t);
            }
            return null;
        } catch (Throwable t) {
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
            Object targetUnits) throws Exception {
        Class<?> geocodeCls = XposedHelpers.findClass(GEOCODE_CLASS, cl);
        Object geocode = geocodeCls.getConstructor(double.class, double.class).newInstance(lat, lon);

        Class<?> unitMetricCls = XposedHelpers.findClass(UNIT_GROUP_METRIC_CLASS, cl);
        Object unitMetric = XposedHelpers.getStaticObjectField(unitMetricCls, "INSTANCE");

        Class<?> twcApiCls = XposedHelpers.findClass(TWC_WEATHER_API_CLASS, cl);
        Object twcApi = XposedHelpers.getStaticObjectField(twcApiCls, "INSTANCE");

        Object flow;
        Object container;
        setInTwcFetch(true);
        try {
            flow = XposedHelpers.callMethod(
                    twcApi, "fetchWeatherAndLocation", geocode, unitMetric, 0);
            if (flow == null) {
                return null;
            }
            container = collectFlowFirst(cl, flow, TWC_TIMEOUT_SEC);
        } finally {
            setInTwcFetch(false);
        }
        if (container == null) {
            return null;
        }

        Class<?> contIface = findFlowCollectMethod(flow.getClass()).getParameterTypes()[1];
        Class<?> ctxIface = contIface.getMethod("getContext").getReturnType();
        Object emptyCtxProxy = createEmptyCoroutineContextProxy(cl, ctxIface);
        return convertContainerToWeather(cl, container, targetUnits, emptyCtxProxy);
    }

    private static Object collectFlowFirst(ClassLoader cl, Object flow, long timeoutSec)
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
            resultFuture.completeExceptionally(t);
            throw (t instanceof Exception) ? (Exception) t : new RuntimeException(t);
        }

        if (!isCoroutineSuspended(ret)) {
            return resultFuture.isDone() ? resultFuture.getNow(null) : null;
        }
        return resultFuture.get(timeoutSec, TimeUnit.SECONDS);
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

        // 1. Radar & supplements
        try {
            Object radar = XposedHelpers.callMethod(twcWeather, "getRadar");
            if (radar != null) {
                ensureRadarImageApiKey(radar);
                tuneRadarImageUrl(radar);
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
                        ensureRadarImageApiKey(supp);
                        tuneRadarImageUrl(supp);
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

    private static void ensureRadarImageApiKey(Object radar) {
        String twcKey = sTwcApiKey;
        if (radar == null || twcKey == null || twcKey.isEmpty()) {
            return;
        }
        try {
            String getterName;
            String setterName;
            String fieldName;
            Method getter = findZeroArgMethod(radar.getClass(), "getImage");
            if (getter != null) {
                getterName = "getImage";
                setterName = "setImage";
                fieldName = "image";
            } else if ((getter = findZeroArgMethod(radar.getClass(), "getImageUrl")) != null) {
                getterName = "getImageUrl";
                setterName = "setImageUrl";
                fieldName = "imageUrl";
            } else {
                Method nestedGetter = findZeroArgMethod(radar.getClass(), "getRadar");
                if (nestedGetter != null) {
                    nestedGetter.setAccessible(true);
                    Object nested = nestedGetter.invoke(radar);
                    if (nested != null && nested != radar) {
                        ensureRadarImageApiKey(nested);
                    }
                }
                return;
            }
            getter.setAccessible(true);
            Object imgObj = getter.invoke(radar);
            if (!isNonEmptyString(imgObj)) {
                return;
            }
            String img = ((String) imgObj).trim();
            if (!img.toLowerCase(Locale.US).contains("weather.com")) {
                return;
            }
            String fixedImg;
            Matcher m = API_KEY_PARAM_PATTERN.matcher(img);
            if (m.find()) {
                String existingKey = m.group(2);
                if (twcKey.equals(existingKey)) {
                    return;
                }
                fixedImg = m.replaceFirst(Matcher.quoteReplacement(m.group(1) + "apiKey=" + twcKey));
            } else {
                fixedImg = img + (img.contains("?") ? "&" : "?") + "apiKey=" + twcKey;
            }
            if (!fixedImg.equals(img)) {
                try {
                    XposedHelpers.callMethod(radar, setterName, fixedImg);
                } catch (Throwable ignored) {
                    XposedHelpers.setObjectField(radar, fieldName, fixedImg);
                }
            }
        } catch (Throwable t) {
            if (LOGGED_RADAR_KEY_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: ensureRadarImageApiKey failed", t);
            }
        }
    }

    static void tuneRadarPrecisionForWeather(Object weather) {
        if (weather == null) {
            return;
        }
        try {
            Object radar = XposedHelpers.callMethod(weather, "getRadar");
            if (radar != null) {
                tuneRadarImageUrl(radar);
            }
            Object supps = XposedHelpers.callMethod(weather, "getRadarSupplements");
            if (supps instanceof List) {
                for (Object supp : (List<?>) supps) {
                    if (supp != null) {
                        tuneRadarImageUrl(supp);
                    }
                }
            }
        } catch (Throwable t) {
            if (LOGGED_RADAR_KEY_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: tuneRadarPrecisionForWeather failed", t);
            }
        }
    }

    private static void tuneRadarImageUrl(Object radar) {
        if (radar == null || Looper.myLooper() == Looper.getMainLooper()) {
            return;
        }
        try {
            String setterName;
            String fieldName;
            Method getter = findZeroArgMethod(radar.getClass(), "getImage");
            if (getter != null) {
                setterName = "setImage";
                fieldName = "image";
            } else if ((getter = findZeroArgMethod(radar.getClass(), "getImageUrl")) != null) {
                setterName = "setImageUrl";
                fieldName = "imageUrl";
            } else {
                Method nestedGetter = findZeroArgMethod(radar.getClass(), "getRadar");
                if (nestedGetter != null) {
                    nestedGetter.setAccessible(true);
                    Object nested = nestedGetter.invoke(radar);
                    if (nested != null && nested != radar) {
                        tuneRadarImageUrl(nested);
                    }
                }
                return;
            }
            getter.setAccessible(true);
            Object imgObj = getter.invoke(radar);
            if (!isNonEmptyString(imgObj)) {
                return;
            }
            String img = ((String) imgObj).trim();
            String lower = img.toLowerCase(Locale.US);
            if (!lower.contains("weather.com") || !lower.contains("/maps/dynamic")) {
                return;
            }

            String productKey = extractProductKey(img);
            Integer cachedLod = RADAR_PRODUCT_LOD_CACHE.get(productKey);
            int bestLod;
            if (cachedLod != null) {
                bestLod = cachedLod;
            } else {
                bestLod = resolveBestRadarLod(img, productKey);
            }
            if (bestLod <= 0) {
                return;
            }

            String tuned = buildRadarUrlWithLod(img, bestLod);
            if (!tuned.equals(img)) {
                try {
                    XposedHelpers.callMethod(radar, setterName, tuned);
                } catch (Throwable ignored) {
                    XposedHelpers.setObjectField(radar, fieldName, tuned);
                }
            }
        } catch (Throwable t) {
            if (LOGGED_RADAR_KEY_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: tuneRadarImageUrl failed", t);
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

    private static int resolveBestRadarLod(String img, String productKey) {
        boolean sawNetworkError = false;
        int bestLod = 0;
        for (int lod : RADAR_LOD_CANDIDATES) {
            int code = probeHttpStatus(buildRadarUrlWithLod(img, lod));
            if (code == HttpURLConnection.HTTP_OK) {
                bestLod = lod;
                break;
            }
            if (code < 0) {
                sawNetworkError = true;
            }
        }
        if (bestLod > 0 || !sawNetworkError) {
            if (RADAR_PRODUCT_LOD_CACHE.size() >= MAX_RADAR_LOD_CACHE_ENTRIES
                    && !RADAR_PRODUCT_LOD_CACHE.containsKey(productKey)) {
                RADAR_PRODUCT_LOD_CACHE.clear();
            }
            RADAR_PRODUCT_LOD_CACHE.put(productKey, bestLod);
        }
        return bestLod;
    }

    private static String buildRadarUrlWithLod(String baseImg, int lod) {
        Matcher lodMatcher = LOD_PARAM_PATTERN.matcher(baseImg);
        if (lodMatcher.find()) {
            return lodMatcher.replaceFirst(
                    Matcher.quoteReplacement(lodMatcher.group(1) + "lod=" + lod));
        }
        return baseImg + (baseImg.contains("?") ? "&" : "?") + "lod=" + lod;
    }

    private static int probeHttpStatus(String urlStr) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(urlStr).openConnection();
            conn.setRequestMethod("GET");
            conn.setConnectTimeout(4000);
            conn.setReadTimeout(4000);
            conn.setInstanceFollowRedirects(true);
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
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0f;
        }
        if (type == double.class) {
            return 0d;
        }
        if (type == char.class) {
            return '\0';
        }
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

    private static boolean hasUsablePollen(Object cnWeather) {
        try {
            Object obs = XposedHelpers.callMethod(cnWeather, "getCurrentObservation");
            if (obs == null) {
                return false;
            }
            Object cond = XposedHelpers.callMethod(obs, "getCondition");
            if (cond == null) {
                return false;
            }
            Object pollen = XposedHelpers.callMethod(cond, "getPollenIndex");
            if (pollen == null) {
                return false;
            }
            Object tree = XposedHelpers.callMethod(pollen, "getTree");
            Object grass = XposedHelpers.callMethod(pollen, "getGrass");
            Object ragweed = XposedHelpers.callMethod(pollen, "getRagweed");
            return isPollenItemNotEmpty(tree)
                    || isPollenItemNotEmpty(grass)
                    || isPollenItemNotEmpty(ragweed);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isPollenItemNotEmpty(Object pollenItem) {
        if (pollenItem == null) {
            return false;
        }
        try {
            Object res = XposedHelpers.callMethod(pollenItem, "isNotEmpty");
            if (res instanceof Boolean) {
                return (Boolean) res;
            }
        } catch (Throwable ignored) {
        }
        try {
            Object level = XposedHelpers.callMethod(pollenItem, "getLevel");
            if (level instanceof Integer && (Integer) level > 0) {
                return true;
            }
            Object levelText = XposedHelpers.callMethod(pollenItem, "getLevelText");
            return isNonEmptyString(levelText);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static double[] resolveCoordsViaTwcSearch(ClassLoader cl, Object cnWeather) {
        String cityCacheKey = null;
        try {
            Object location = XposedHelpers.callMethod(cnWeather, "getLocation");
            if (location == null) {
                return null;
            }
            String key = safeTrimString(XposedHelpers.callMethod(location, "getKey"));
            String cityName = safeTrimString(XposedHelpers.callMethod(location, "getCityName"));
            String stateName = safeTrimString(XposedHelpers.callMethod(location, "getStateName"));

            cityCacheKey = !key.isEmpty() ? key : (cityName + "|" + stateName);
            CoordEntry cached = CITY_COORD_CACHE.get(cityCacheKey);
            if (cached != null) {
                return cached.coords;
            }
            if (cityName.isEmpty()) {
                return null;
            }

            Class<?> searchApiCls = XposedHelpers.findClass(TWC_SEARCH_API_CLASS, cl);
            Object searchApi = XposedHelpers.getStaticObjectField(searchApiCls, "INSTANCE");

            String query = (!stateName.isEmpty() && !stateName.equals(cityName))
                    ? (cityName + " " + stateName)
                    : cityName;
            List<?> results = runTwcSearch(cl, searchApi, query);
            if ((results == null || results.isEmpty()) && !query.equals(cityName)) {
                results = runTwcSearch(cl, searchApi, cityName);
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
            double[] resolved = new double[]{lat, lon};
            putCityCoordCache(cityCacheKey, resolved);
            return resolved;
        } catch (Throwable t) {
            if (LOGGED_SEARCH_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: resolveCoordsViaTwcSearch failed", t);
            }
            return null;
        }
    }

    private static List<?> runTwcSearch(ClassLoader cl, Object searchApi, String query)
            throws Exception {
        setInTwcFetch(true);
        try {
            Object flow = XposedHelpers.callMethod(searchApi, "getSearch", query);
            if (flow == null) {
                return null;
            }
            Object result = collectFlowFirst(cl, flow, SEARCH_TIMEOUT_SEC);
            return result instanceof List ? (List<?>) result : null;
        } finally {
            setInTwcFetch(false);
        }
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
            if (Double.isNaN(lat) || Double.isNaN(lon)) {
                return null;
            }
            if (lat == 0.0 && lon == 0.0) {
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
            return proxy.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(proxy));
        }
        return null;
    }
}
