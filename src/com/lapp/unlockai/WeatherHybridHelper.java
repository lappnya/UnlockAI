package com.lapp.unlockai;

import android.content.Context;
import android.net.Uri;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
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
    private static final long CONVERT_TIMEOUT_SEC = 15L;
    private static final long CACHE_TTL_MS = 180_000L;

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

    private static final ExecutorService HYBRID_EXECUTOR = Executors.newCachedThreadPool();
    private static final ConcurrentHashMap<String, CacheEntry> TWC_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, double[]> CITY_COORD_CACHE =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, CompletableFuture<Object>> IN_FLIGHT =
            new ConcurrentHashMap<>();

    private static final AtomicBoolean LOGGED_MERGE_SUCCESS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MERGE_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONVERTER_READY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_ENTRY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TWC_CREDS = new AtomicBoolean(false);

    private static final ThreadLocal<Boolean> IN_TWC_BASE_URL = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_TWC_AUTH = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IN_TWC_FETCH = new ThreadLocal<>();

    private static volatile Object sConvertRemoteWeather;
    private static volatile String sTwcApiKey;
    private static volatile String sTwcBaseUrl;
    private static volatile String sTwcPartnerCode;
    private static volatile int sLastRawActCount = -1;

    private static final class CacheEntry {
        final Object twcWeather;
        final long timestampMs;

        CacheEntry(Object twcWeather, long timestampMs) {
            this.twcWeather = twcWeather;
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
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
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
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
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
        boolean hasConv = sConvertRemoteWeather != null;
        boolean hasRadar = hasUsableRadar(cnWeather);
        boolean hasPollen = hasUsablePollen(cnWeather);
        double[] coords = extractLatLon(cnWeather);
        boolean usedSearchFallback = false;
        if (hasConv && !(hasRadar && hasPollen) && coords == null) {
            coords = resolveCoordsViaTwcSearch(cl, cnWeather);
            usedSearchFallback = coords != null;
        }
        if (LOGGED_ENTRY.compareAndSet(false, true)) {
            HookEntry.logI(
                    "WeatherHybridHelper: enter hasConv="
                            + hasConv
                            + ", hasRadar="
                            + hasRadar
                            + ", hasPollen="
                            + hasPollen
                            + ", hasCoords="
                            + (coords != null)
                            + ", searchFallback="
                            + usedSearchFallback
                            + ", hasBaseUrl="
                            + (sTwcBaseUrl != null && !sTwcBaseUrl.isEmpty())
                            + ", hasApiKey="
                            + (sTwcApiKey != null && !sTwcApiKey.isEmpty()));
        }
        if (!hasConv) {
            return;
        }
        if (hasRadar && hasPollen) {
            return;
        }
        if (coords == null) {
            return;
        }
        double lat = coords[0];
        double lon = coords[1];
        String coordKey = String.format(Locale.US, "%.2f,%.2f", lat, lon);

        Object twcWeather = getCachedTwcWeather(coordKey);
        if (twcWeather == null) {
            twcWeather = fetchTwcWeatherDeduplicated(cl, coordKey, lat, lon, targetUnits);
        }
        if (twcWeather == null) {
            return;
        }

        mergeIntoChinaWeather(cnWeather, twcWeather);
    }

    private static Object getCachedTwcWeather(String coordKey) {
        CacheEntry entry = TWC_CACHE.get(coordKey);
        if (entry == null) {
            return null;
        }
        if (SystemClock.elapsedRealtime() - entry.timestampMs < CACHE_TTL_MS) {
            return entry.twcWeather;
        }
        TWC_CACHE.remove(coordKey, entry);
        return null;
    }

    private static Object fetchTwcWeatherDeduplicated(
            ClassLoader cl,
            String coordKey,
            double lat,
            double lon,
            Object targetUnits) {
        CompletableFuture<Object> created = new CompletableFuture<>();
        CompletableFuture<Object> existing = IN_FLIGHT.putIfAbsent(coordKey, created);
        CompletableFuture<Object> active = existing != null ? existing : created;

        if (existing == null) {
            HYBRID_EXECUTOR.execute(() -> {
                try {
                    Object fetched = fetchTwcWeather(cl, lat, lon, targetUnits);
                    if (fetched != null) {
                        TWC_CACHE.put(
                                coordKey,
                                new CacheEntry(fetched, SystemClock.elapsedRealtime()));
                    } else if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                        HookEntry.logE("WeatherHybridHelper: TWC fetch returned null", null);
                    }
                    created.complete(fetched);
                } catch (Throwable t) {
                    if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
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
        } catch (TimeoutException e) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                HookEntry.logE(
                        "WeatherHybridHelper: TWC fetch timed out after " + TWC_TIMEOUT_SEC + "s",
                        e);
            }
            return null;
        } catch (Throwable t) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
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
        setInTwcFetch(true);
        try {
            flow = XposedHelpers.callMethod(
                    twcApi, "fetchWeatherAndLocation", geocode, unitMetric, 0);
        } finally {
            setInTwcFetch(false);
        }
        if (flow == null) {
            return null;
        }

        Object container = collectFlowFirst(cl, flow, TWC_TIMEOUT_SEC);
        if (container == null) {
            return null;
        }
        try {
            Object rawAct = XposedHelpers.callMethod(container, "getActivityForecast");
            sLastRawActCount = rawAct instanceof List ? ((List<?>) rawAct).size() : -1;
        } catch (Throwable ignored) {
            sLastRawActCount = -1;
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

        try {
            collectMethod.invoke(flow, collectorProxy, collectContProxy);
        } catch (Throwable t) {
            resultFuture.completeExceptionally(t);
        }

        return resultFuture.get(timeoutSec, TimeUnit.SECONDS);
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
        Object twcWeather = weatherCls.isInstance(ret)
                ? ret
                : convertFuture.get(CONVERT_TIMEOUT_SEC, TimeUnit.SECONDS);
        return weatherCls.isInstance(twcWeather) ? twcWeather : null;
    }

    private static void mergeIntoChinaWeather(Object cnWeather, Object twcWeather) {
        boolean mergedAny = false;
        boolean hasRadar = false;
        int radarImgLen = 0;
        String radarImgHost = "";
        int suppsCount = 0;
        boolean hasPollen = false;
        int pollenIdxCount = 0;
        int lifeCount = 0;
        int insightsCount = 0;

        // 1. Radar & supplements
        try {
            Object radar = XposedHelpers.callMethod(twcWeather, "getRadar");
            if (radar != null) {
                ensureRadarImageApiKey(radar);
                XposedHelpers.callMethod(cnWeather, "setRadar", radar);
                hasRadar = true;
                mergedAny = true;
                try {
                    Object imgObj = XposedHelpers.callMethod(radar, "getImage");
                    if (imgObj instanceof String) {
                        String img = (String) imgObj;
                        radarImgLen = img.length();
                        if (!img.isEmpty()) {
                            String host = Uri.parse(img).getHost();
                            radarImgHost = host != null ? host : "";
                        }
                    }
                } catch (Throwable ignored) {
                }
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
                    hasPollen = true;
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
                XposedHelpers.callMethod(cnWeather, "setLifeStyleContent", life);
                lifeCount = ((List<?>) life).size();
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
                        merged.add(item);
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
                    "WeatherHybridHelper: merged TWC data radar="
                            + hasRadar
                            + ", imgLen="
                            + radarImgLen
                            + ", imgHost="
                            + radarImgHost
                            + ", supps="
                            + suppsCount
                            + ", pollen="
                            + hasPollen
                            + ", pollenIdx="
                            + pollenIdxCount
                            + ", rawAct="
                            + sLastRawActCount
                            + ", life="
                            + lifeCount
                            + ", insights="
                            + insightsCount);
        }
    }

    private static void ensureRadarImageApiKey(Object radar) {
        String twcKey = sTwcApiKey;
        if (radar == null || twcKey == null || twcKey.isEmpty()) {
            return;
        }
        try {
            Object imgObj = XposedHelpers.callMethod(radar, "getImage");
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
                    XposedHelpers.callMethod(radar, "setImage", fixedImg);
                } catch (Throwable ignored) {
                    XposedHelpers.setObjectField(radar, "image", fixedImg);
                }
            }
        } catch (Throwable t) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: ensureRadarImageApiKey failed", t);
            }
        }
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
        try {
            Object location = XposedHelpers.callMethod(cnWeather, "getLocation");
            if (location == null) {
                return null;
            }
            String key = safeTrimString(XposedHelpers.callMethod(location, "getKey"));
            String cityName = safeTrimString(XposedHelpers.callMethod(location, "getCityName"));
            String stateName = safeTrimString(XposedHelpers.callMethod(location, "getStateName"));

            String cityCacheKey = !key.isEmpty() ? key : (cityName + "|" + stateName);
            double[] cached = CITY_COORD_CACHE.get(cityCacheKey);
            if (cached != null) {
                return cached;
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
            CITY_COORD_CACHE.put(cityCacheKey, resolved);
            return resolved;
        } catch (Throwable t) {
            if (LOGGED_MERGE_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHybridHelper: resolveCoordsViaTwcSearch failed", t);
            }
            return null;
        }
    }

    private static List<?> runTwcSearch(ClassLoader cl, Object searchApi, String query)
            throws Exception {
        Object flow = XposedHelpers.callMethod(searchApi, "getSearch", query);
        if (flow == null) {
            return null;
        }
        Object result = collectFlowFirst(cl, flow, TWC_TIMEOUT_SEC);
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
