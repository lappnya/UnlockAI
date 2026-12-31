package com.lapp.unlockai;

import android.content.Context;
import android.os.Looper;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Clean native-refresh China hybrid enrichment helper (skip-on-failure).
 *
 * Fetches TWC high-tier card data (Radar, Pollen, ActivityForecast/LifeStyle, and
 * unique Insight items) directly during Samsung Weather's native remote conversion
 * phase using the real latitude/longitude present before DB-save privacy stripping.
 *
 * Design principles:
 * - Zero coordinate guessing (never calls TwcSearchApi).
 * - Zero custom weather cache, manual/background state machine, or custom thread pools.
 * - Binds to the caller's native coroutine context when available and applies generous
 *   fallback timeouts (30s fetch / 15s convert) purely to prevent leaked waits.
 * - Skip-on-failure: any TWC failure/timeout logs once (redacted) and skips merging
 *   so China main weather always updates normally.
 * - Radar apiKey & adaptive LOD remain delegated to WeatherRadarTuner (non-blocking).
 */
final class WeatherHybridHelper {
    private static final long FETCH_FALLBACK_TIMEOUT_SEC = 30L;
    private static final long CONVERT_FALLBACK_TIMEOUT_SEC = 15L;
    private static final int MAX_LOG_ERROR_LEN = 240;

    private static final String TWC_WEATHER_API_CLASS =
            "com.samsung.android.weather.networkapi.api.api.twc.TwcWeatherAndLocationApi";
    private static final String GEOCODE_CLASS =
            "com.samsung.android.weather.networkapi.api.model.input.Geocode";
    private static final String UNIT_GROUP_METRIC_CLASS =
            "com.samsung.android.weather.networkapi.api.model.input.UnitGroup$Metric";
    private static final String WEATHER_CLASS =
            "com.samsung.android.weather.domain.entity.weather.Weather";
    private static final String NETWORK_SERVICE_INJECTOR_CLASS =
            "com.samsung.android.weather.networkapi.di.NetworkServiceInjector";
    private static final String WEATHER_RETROFIT_SERVICE_CLASS =
            "com.samsung.android.weather.networkapi.network.retrofit.WeatherRetrofitService";
    private static final String TWC_PROVIDER_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$TheWeatherChannel";
    private static final String DEFAULT_TWC_BASE_URL = "https://api.weather.com/";

    private static final Pattern API_KEY_LOG_PATTERN = Pattern.compile("apiKey=[^&\\s),]+");

    private static final Set<Object> OWN_TWC_CONTAINERS =
            Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

    private static final AtomicBoolean LOGGED_CONVERTER_READY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TWC_CREDS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CREDS_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MISSING_COORDS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FETCH_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MERGE_SUCCESS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MERGE_ERROR = new AtomicBoolean(false);

    private static volatile Object sConvertRemoteWeather;
    private static volatile Object sKotlinUnit;
    private static volatile String sTwcApiKey;
    private static volatile String sTwcBaseUrl;
    private static volatile String sTwcPartnerCode;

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

    static boolean isOwnTwcContainer(Object container) {
        return container != null && OWN_TWC_CONTAINERS.contains(container);
    }

    private static final class EnrichmentContinuationHandler implements InvocationHandler {
        final ClassLoader cl;
        final Object origCont;
        final Class<?> weatherCls;
        final Object targetUnits;

        EnrichmentContinuationHandler(
                ClassLoader cl, Object origCont, Class<?> weatherCls, Object targetUnits) {
            this.cl = cl;
            this.origCont = origCont;
            this.weatherCls = weatherCls;
            this.targetUnits = targetUnits;
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
            String name = method.getName();
            if ("resumeWith".equals(name)) {
                Object result = (args != null && args.length >= 1) ? args[0] : null;
                if (weatherCls.isInstance(result)
                        && WeatherGoConfig.getSnapshot().shouldEnableChinaHybrid()) {
                    enrichChinaWeatherSafe(
                            cl, result, targetUnits, extractCoroutineContextSafe(origCont));
                }
                return invokeDelegated(method, origCont, args);
            }
            if ("equals".equals(name)) {
                if (args != null && args.length == 1 && args[0] == proxy) {
                    return Boolean.TRUE;
                }
                return origCont.equals(args != null && args.length == 1 ? args[0] : null);
            }
            if ("hashCode".equals(name)) {
                return origCont.hashCode();
            }
            if ("toString".equals(name)) {
                return origCont.toString();
            }
            return invokeDelegated(method, origCont, args);
        }
    }

    static Object wrapContinuationForEnrichment(
            ClassLoader cl,
            Class<?> contIface,
            Object origCont,
            Class<?> weatherCls,
            Object targetUnits) {
        return Proxy.newProxyInstance(
                cl,
                new Class<?>[]{contIface},
                new EnrichmentContinuationHandler(cl, origCont, weatherCls, targetUnits));
    }

    static Object extractWrappedUnits(Object cont) {
        if (cont == null || !Proxy.isProxyClass(cont.getClass())) {
            return null;
        }
        InvocationHandler h = Proxy.getInvocationHandler(cont);
        if (h instanceof EnrichmentContinuationHandler) {
            return ((EnrichmentContinuationHandler) h).targetUnits;
        }
        return null;
    }

    static Object extractWrappedContext(Object cont) {
        if (cont == null || !Proxy.isProxyClass(cont.getClass())) {
            return null;
        }
        InvocationHandler h = Proxy.getInvocationHandler(cont);
        if (h instanceof EnrichmentContinuationHandler) {
            return extractCoroutineContextSafe(((EnrichmentContinuationHandler) h).origCont);
        }
        return null;
    }

    private static Object extractCoroutineContextSafe(Object cont) {
        if (cont == null) {
            return null;
        }
        try {
            return XposedHelpers.callMethod(cont, "getContext");
        } catch (Throwable ignored) {
            return null;
        }
    }

    static void enrichChinaWeatherSafe(
            ClassLoader cl, Object cnWeather, Object targetUnits, Object callerCoroutineContext) {
        try {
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

            double[] coords = extractLatLon(cnWeather);
            if (coords == null) {
                if (LOGGED_MISSING_COORDS.compareAndSet(false, true)) {
                    HookEntry.logI("WeatherHybridHelper: native lat/lon missing, skipped TWC");
                }
                return;
            }

            Object twcWeather = fetchTwcWeather(
                    cl, coords[0], coords[1], targetUnits, callerCoroutineContext);
            if (twcWeather != null) {
                mergeIntoChinaWeather(cnWeather, twcWeather);
            }
        } catch (Throwable t) {
            logFetchErrorOnce("WeatherHybridHelper: hybrid enrichment failed, keeping China data", t);
        }
    }

    private static Object fetchTwcWeather(
            ClassLoader cl,
            double lat,
            double lon,
            Object targetUnits,
            Object callerCoroutineContext) {
        Object container;
        Object ctxToUse;
        try {
            Class<?> geocodeCls = XposedHelpers.findClass(GEOCODE_CLASS, cl);
            Object geocode =
                    geocodeCls.getConstructor(double.class, double.class).newInstance(lat, lon);

            Class<?> unitMetricCls = XposedHelpers.findClass(UNIT_GROUP_METRIC_CLASS, cl);
            Object unitMetric = XposedHelpers.getStaticObjectField(unitMetricCls, "INSTANCE");

            Class<?> twcApiCls = XposedHelpers.findClass(TWC_WEATHER_API_CLASS, cl);
            Object twcApi = XposedHelpers.getStaticObjectField(twcApiCls, "INSTANCE");

            Object flow = XposedHelpers.callMethod(
                    twcApi, "fetchWeatherAndLocation", geocode, unitMetric, 0);
            if (flow == null) {
                return null;
            }
            Method collectMethod = findFlowCollectMethod(flow.getClass());
            if (collectMethod == null) {
                return null;
            }
            Class<?> contIface = collectMethod.getParameterTypes()[1];
            Class<?> ctxIface = contIface.getMethod("getContext").getReturnType();
            ctxToUse = (callerCoroutineContext != null && ctxIface.isInstance(callerCoroutineContext))
                    ? callerCoroutineContext
                    : createEmptyCoroutineContextProxy(cl, ctxIface);

            container = collectFlowFirst(cl, flow, collectMethod, ctxToUse);
            if (container == null) {
                return null;
            }
        } catch (Throwable t) {
            logFetchErrorOnce("WeatherHybridHelper: TWC fetch setup failed", unwrapTarget(t));
            return null;
        }

        return convertContainerToWeather(cl, container, targetUnits, ctxToUse);
    }

    private static Object collectFlowFirst(
            ClassLoader cl, Object flow, Method collectMethod, Object ctxToUse) {
        Class<?> collectorIface = collectMethod.getParameterTypes()[0];
        Class<?> contIface = collectMethod.getParameterTypes()[1];
        Object unitValue = resolveKotlinUnitOrNull(cl);

        CompletableFuture<Object> valueFuture = new CompletableFuture<>();
        Object collectorProxy = Proxy.newProxyInstance(
                cl,
                new Class<?>[]{collectorIface},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("emit".equals(name)) {
                        if (args != null && args.length >= 1 && args[0] != null) {
                            valueFuture.complete(args[0]);
                        }
                        return unitValue;
                    }
                    return handleObjectMethod(proxy, name, args);
                });

        Object collectContProxy = createContinuationProxy(
                cl, contIface, ctxToUse, valueFuture, true);

        Object ret;
        try {
            ret = collectMethod.invoke(flow, collectorProxy, collectContProxy);
        } catch (Throwable t) {
            logFetchErrorOnce("WeatherHybridHelper: TWC fetch failed", unwrapTarget(t));
            return null;
        }

        if (!isCoroutineSuspended(ret)) {
            return valueFuture.isDone() ? valueFuture.getNow(null) : null;
        }

        try {
            return valueFuture.get(FETCH_FALLBACK_TIMEOUT_SEC, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            logFetchErrorOnce(
                    "WeatherHybridHelper: TWC fetch timed out after "
                            + FETCH_FALLBACK_TIMEOUT_SEC
                            + "s, skipping hybrid merge",
                    e);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Throwable t) {
            logFetchErrorOnce("WeatherHybridHelper: TWC fetch failed", unwrapTarget(t));
            return null;
        }
    }

    private static Object convertContainerToWeather(
            ClassLoader cl,
            Object container,
            Object targetUnits,
            Object ctxToUse) {
        Object converter = sConvertRemoteWeather;
        if (converter == null) {
            return null;
        }
        Method invokeMethod = findConvertInvokeMethod(converter.getClass());
        if (invokeMethod == null) {
            return null;
        }
        Class<?> weatherCls = XposedHelpers.findClass(WEATHER_CLASS, cl);
        Class<?> contIface = invokeMethod.getParameterTypes()[2];
        CompletableFuture<Object> convertFuture = new CompletableFuture<>();
        Object convertContProxy = createContinuationProxy(
                cl, contIface, ctxToUse, convertFuture, false);

        OWN_TWC_CONTAINERS.add(container);
        Object ret;
        try {
            ret = invokeMethod.invoke(converter, container, targetUnits, convertContProxy);
        } catch (Throwable t) {
            logFetchErrorOnce("WeatherHybridHelper: TWC convert failed", unwrapTarget(t));
            return null;
        } finally {
            OWN_TWC_CONTAINERS.remove(container);
        }

        if (weatherCls.isInstance(ret)) {
            return ret;
        }
        if (!isCoroutineSuspended(ret)) {
            return null;
        }
        try {
            Object twcWeather = convertFuture.get(CONVERT_FALLBACK_TIMEOUT_SEC, TimeUnit.SECONDS);
            return weatherCls.isInstance(twcWeather) ? twcWeather : null;
        } catch (TimeoutException e) {
            logFetchErrorOnce(
                    "WeatherHybridHelper: TWC convert timed out after "
                            + CONVERT_FALLBACK_TIMEOUT_SEC
                            + "s, skipping hybrid merge",
                    e);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        } catch (Throwable t) {
            logFetchErrorOnce("WeatherHybridHelper: TWC convert failed", unwrapTarget(t));
            return null;
        }
    }

    private static void mergeIntoChinaWeather(Object cnWeather, Object twcWeather) {
        boolean mergedAny = false;
        boolean hasRadar = false;
        int suppsCount = 0;
        int pollenIdxCount = 0;
        int lifeCount = 0;
        int insightsCount = 0;

        // 1. Radar & supplements (synchronous apiKey + non-blocking LOD tuning)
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
            Object twcCond =
                    twcObs != null ? XposedHelpers.callMethod(twcObs, "getCondition") : null;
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

        // 3. Activity forecast (LifeStyle): replace China list with TWC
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

    private static boolean isNonEmptyString(Object value) {
        return value instanceof String && !((String) value).trim().isEmpty();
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
            if (m.isSynthetic() || m.isBridge()) {
                continue;
            }
            if (m.getName().startsWith("invoke")
                    && m.getParameterCount() == 3
                    && m.getParameterTypes()[2].isInterface()) {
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
            Object ctxToUse,
            CompletableFuture<Object> future,
            boolean completeNullIfPending) {
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            if ("getContext".equals(name)) {
                return ctxToUse;
            }
            if ("resumeWith".equals(name)) {
                Object result = (args != null && args.length >= 1) ? args[0] : null;
                if (result != null) {
                    String text = String.valueOf(result);
                    if (text.startsWith("Failure(")) {
                        logFetchErrorOnce(
                                "WeatherHybridHelper: TWC coroutine failed: "
                                        + sanitizeFailureText(text),
                                null);
                        future.complete(null);
                        return null;
                    }
                    if ("kotlin.Unit".equals(text) && sKotlinUnit == null) {
                        sKotlinUnit = result;
                    }
                }
                if (completeNullIfPending) {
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

    private static void logFetchErrorOnce(String msg, Throwable t) {
        if (LOGGED_FETCH_ERROR.compareAndSet(false, true)) {
            HookEntry.logE(msg, t);
        }
    }

    private static String sanitizeFailureText(String raw) {
        if (raw == null) {
            return "";
        }
        String sanitized = API_KEY_LOG_PATTERN.matcher(raw).replaceAll("apiKey=***");
        if (sanitized.length() > MAX_LOG_ERROR_LEN) {
            return sanitized.substring(0, MAX_LOG_ERROR_LEN) + "...";
        }
        return sanitized;
    }

    private static Object invokeDelegated(Method method, Object target, Object[] args)
            throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getTargetException() != null ? e.getTargetException() : e;
        }
    }

    private static Throwable unwrapTarget(Throwable t) {
        if (t instanceof InvocationTargetException) {
            Throwable target = ((InvocationTargetException) t).getTargetException();
            if (target != null) {
                return target;
            }
        }
        return t;
    }

    private static boolean isCoroutineSuspended(Object ret) {
        if (ret instanceof Enum) {
            return "COROUTINE_SUSPENDED".equals(((Enum<?>) ret).name());
        }
        return "COROUTINE_SUSPENDED".equals(String.valueOf(ret));
    }

    private static Object resolveKotlinUnitOrNull(ClassLoader cl) {
        Object cached = sKotlinUnit;
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> unitCls = XposedHelpers.findClass("kotlin.Unit", cl);
            Object unit = XposedHelpers.getStaticObjectField(unitCls, "INSTANCE");
            if (unit != null) {
                sKotlinUnit = unit;
                return unit;
            }
        } catch (Throwable ignored) {
        }
        // Fallback for R8-obfuscated kotlin.Unit (e.g., kg.c0 in daemonapp.apk):
        // probe return types of already-loaded WeatherRetrofitService without scanning DEX.
        try {
            Class<?> serviceCls = XposedHelpers.findClass(WEATHER_RETROFIT_SERVICE_CLASS, cl);
            for (Method m : serviceCls.getDeclaredMethods()) {
                Class<?> ret = m.getReturnType();
                if (ret.isPrimitive()
                        || ret == Void.TYPE
                        || ret == Object.class
                        || ret == String.class) {
                    continue;
                }
                String retName = ret.getName();
                if (retName.startsWith("java.")
                        || retName.startsWith("android.")
                        || retName.startsWith("com.samsung.")) {
                    continue;
                }
                if (!Modifier.isFinal(ret.getModifiers())) {
                    continue;
                }
                for (Field f : ret.getDeclaredFields()) {
                    int mods = f.getModifiers();
                    if (Modifier.isStatic(mods)
                            && Modifier.isFinal(mods)
                            && f.getType() == ret) {
                        f.setAccessible(true);
                        Object val = f.get(null);
                        if (val != null && "kotlin.Unit".equals(String.valueOf(val))) {
                            sKotlinUnit = val;
                            return val;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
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
