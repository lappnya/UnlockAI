package com.lapp.unlockai;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Samsung Weather (com.sec.android.daemonapp) WeatherGo main hooks.
 *
 * Clean 3-layer design:
 * 1. Device Identity (SepDeviceService): single root source of country/sales code when
 *    spoofing overseas full-card region (TWC / KOR / JPN_V4).
 * 2. Active CP Lock & Remote Config Guard: WeatherRegion.getActiveCp (never overriding
 *    parameterized isChina/isGlobal helpers), ForecastProviderManagerImpl,
 *    SettingsLocalDataSourceImpl, WeatherPolicyManagerImpl.supportRemoteCpConfig, and
 *    NetworkServiceInjector provider/HUA URL protection.
 * 3. Persisted Region & Hybrid Enrichment: 0-arg WeatherRegionProviderImpl overrides,
 *    China hybrid 4-card policy gates, native ConvertRemote* suspend enrichment bridge,
 *    ConvertToWeatherEntity radar LOD tuning for pure TWC mode, and
 *    coroutine-thread-switch-proof TWC caller detection on NetworkServiceInjector.
 */
public final class WeatherHook {
    private static final String CONFIG_CACHE_FILE = "unlockai_weathergo_config.properties";
    private static final int MAX_STACK_SCAN_FRAMES = 28;

    private static final String SEP_DEVICE_SERVICE_CLASS =
            "com.samsung.android.weather.system.service.sep.impl.SepDeviceService";
    private static final String FPM_IMPL_CLASS =
            "com.samsung.android.weather.forecast.ForecastProviderManagerImpl";
    private static final String CP_INFO_CLASS =
            "com.samsung.android.weather.domain.entity.forecast.WeatherCpInfo";
    private static final String WEATHER_REGION_CLASS =
            "com.samsung.android.weather.domain.WeatherRegion";
    private static final String WEATHER_REGION_PROVIDER_IMPL_CLASS =
            "com.samsung.android.weather.region.WeatherRegionProviderImpl";
    private static final String WEATHER_POLICY_MANAGER_IMPL_CLASS =
            "com.samsung.android.weather.policy.WeatherPolicyManagerImpl";
    private static final String SETTINGS_LOCAL_DATA_SOURCE_IMPL_CLASS =
            "com.samsung.android.weather.data.source.local.setting.SettingsLocalDataSourceImpl";
    private static final String CONVERT_REMOTE_WEATHER_CLASS =
            "com.samsung.android.weather.data.repo.weather.converter.remote.ConvertRemoteWeather";
    private static final String CONVERT_REMOTE_FORECAST_AND_LOCATION_CLASS =
            "com.samsung.android.weather.data.repo.weather.converter.remote.ConvertRemoteForecastAndLocation";
    private static final String CONVERT_REMOTE_FORECAST_CLASS =
            "com.samsung.android.weather.data.repo.weather.converter.remote.ConvertRemoteForecast";
    private static final String WEATHER_AND_LOCATION_CONTAINER_CLASS =
            "com.samsung.android.weather.networkapi.api.model.container.WeatherAndLocationContainer";
    private static final String FORECAST_AND_LOCATION_CONTAINER_CLASS =
            "com.samsung.android.weather.networkapi.api.model.container.ForecastAndLocationContainer";
    private static final String FORECAST_CONTAINER_CLASS =
            "com.samsung.android.weather.networkapi.api.model.container.ForecastContainer";
    private static final String CONVERT_TO_WEATHER_ENTITY_CLASS =
            "com.samsung.android.weather.data.repo.weather.converter.local.ConvertToWeatherEntity";
    private static final String WEATHER_CLASS =
            "com.samsung.android.weather.domain.entity.weather.Weather";
    private static final String WEATHER_UNITS_CLASS =
            "com.samsung.android.weather.api.unit.WeatherUnits";
    private static final String FORECAST_PROVIDER_PARAMS_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProviderParams";
    private static final String NETWORK_SERVICE_INJECTOR_CLASS =
            "com.samsung.android.weather.networkapi.di.NetworkServiceInjector";
    private static final String WEATHER_RETROFIT_SERVICE_CLASS =
            "com.samsung.android.weather.networkapi.network.retrofit.WeatherRetrofitService";

    private static final String FP_TWC_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$TheWeatherChannel";
    private static final String FP_KOR_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$WeatherNewsKorea";
    private static final String FP_JPN_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$WeatherNewsJapan";
    private static final String FP_HUA_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$SamsungHuafengAccu";
    private static final String FP_BW_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$BestWeather";

    private static final AtomicBoolean LOGGED_DEVICE_COUNTRY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_DEVICE_SALES = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_GET_DEVICE_CP = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_GET_ACTIVE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SET_ACTIVE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_WEATHER_REGION = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_REGION_PROVIDER = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_REMOTE_CP_CONFIG = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_HYBRID_POLICY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SETTINGS_DS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_HUA_BASE_URL_FIX = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_TWC_STACK_ISOLATION = new AtomicBoolean(false);
    // Scoped strictly to a single synchronous before->after invocation of getApiBaseUrl().
    private static final ThreadLocal<Boolean> GET_BASE_URL_HANDLED_AS_TWC = new ThreadLocal<>();

    private static volatile String sHuaBaseUrl;

    private WeatherHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;

        WeatherGoConfig.install("WeatherHook", CONFIG_CACHE_FILE, false, null);

        // Layer 1: Device region identity root (hooked once before Hilt/WeatherStaticPolicy init)
        hookSepDeviceService(cl);

        // Layer 2: Active CP lock & remote-config override prevention
        hookWeatherRegionActiveCp(cl);
        hookForecastProviderManager(cl);
        hookSettingsLocalDataSourceImpl(cl);
        hookWeatherPolicyManagerImpl(cl);

        // Layer 3: Persisted device-region overrides (0-arg only) & hybrid network/data bridge
        hookWeatherRegionProviderImpl(cl);
        hookNetworkServiceInjector(cl);
        hookHybridDataEnrichment(cl);
    }

    // -------------------------------------------------------------------------
    // Layer 1: Device Identity (SepDeviceService)
    // -------------------------------------------------------------------------

    private static void hookSepDeviceService(ClassLoader cl) {
        Class<?> sepCls;
        try {
            sepCls = XposedHelpers.findClass(SEP_DEVICE_SERVICE_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: SepDeviceService not found", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    sepCls,
                    "getCountryCode",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult(snap.countryCode);
                            if (LOGGED_DEVICE_COUNTRY.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: SepDeviceService.getCountryCode -> "
                                                + snap.countryCode);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook SepDeviceService.getCountryCode failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    sepCls,
                    "getSalesCode",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult(snap.salesCode);
                            if (LOGGED_DEVICE_SALES.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: SepDeviceService.getSalesCode -> "
                                                + snap.salesCode);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook SepDeviceService.getSalesCode failed", t);
        }
    }

    // -------------------------------------------------------------------------
    // Layer 2: Active CP Selection & Remote Config Guard
    // -------------------------------------------------------------------------

    private static void hookWeatherRegionActiveCp(ClassLoader cl) {
        // Deliberately hooks ONLY getActiveCp(String, int) and leaves pure parameterized
        // helpers like isChina(String) and isGlobal(String, int) untouched.
        try {
            Class<?> regionCls = XposedHelpers.findClass(WEATHER_REGION_CLASS, cl);
            XposedHelpers.findAndHookMethod(
                    regionCls,
                    "getActiveCp",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.isActive()) {
                                return;
                            }
                            param.setResult(snap.cpType);
                            if (LOGGED_WEATHER_REGION.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: WeatherRegion.getActiveCp -> "
                                                + snap.cpType);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegion.getActiveCp failed", t);
        }
    }

    private static void hookForecastProviderManager(ClassLoader cl) {
        Class<?> fpmCls;
        try {
            fpmCls = XposedHelpers.findClass(FPM_IMPL_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: ForecastProviderManagerImpl not found", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    fpmCls,
                    "getDeviceCpType",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.isActive()) {
                                return;
                            }
                            Object targetInfo = resolveTargetCpInfo(param.thisObject, snap.cpType);
                            if (targetInfo != null) {
                                param.setResult(targetInfo);
                                if (LOGGED_GET_DEVICE_CP.compareAndSet(false, true)) {
                                    HookEntry.logI("WeatherHook: getDeviceCpType -> " + snap.cpType);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook getDeviceCpType failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    fpmCls,
                    "getActive",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.isActive()) {
                                return;
                            }
                            Object targetInfo = resolveTargetCpInfo(param.thisObject, snap.cpType);
                            if (targetInfo != null) {
                                param.setResult(targetInfo);
                                if (LOGGED_GET_ACTIVE.compareAndSet(false, true)) {
                                    HookEntry.logI("WeatherHook: getActive -> " + snap.cpType);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook getActive failed", t);
        }

        try {
            Class<?> cpInfoCls = XposedHelpers.findClass(CP_INFO_CLASS, cl);
            XposedHelpers.findAndHookMethod(
                    fpmCls,
                    "setActive",
                    cpInfoCls,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.isActive() || param.args == null || param.args.length == 0) {
                                return;
                            }
                            Object targetInfo = resolveTargetCpInfo(param.thisObject, snap.cpType);
                            if (targetInfo == null) {
                                return;
                            }
                            Object origName = null;
                            if (param.args[0] != null) {
                                try {
                                    origName = XposedHelpers.callMethod(param.args[0], "getName");
                                } catch (Throwable ignored) {
                                }
                            }
                            if (!snap.cpType.equals(origName)) {
                                param.args[0] = targetInfo;
                                if (LOGGED_SET_ACTIVE.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: setActive overridden ("
                                                    + origName
                                                    + " -> "
                                                    + snap.cpType
                                                    + ")");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook setActive failed", t);
        }
    }

    private static Object resolveTargetCpInfo(Object manager, String targetCp) {
        if (manager == null || targetCp == null || targetCp.isEmpty()) {
            return null;
        }
        try {
            Object info = XposedHelpers.callMethod(manager, "getInfo", targetCp);
            if (info == null) {
                return null;
            }
            Object name = XposedHelpers.callMethod(info, "getName");
            return targetCp.equals(name) ? info : null;
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: resolveTargetCpInfo failed", t);
            return null;
        }
    }

    private static void hookSettingsLocalDataSourceImpl(ClassLoader cl) {
        Class<?> dsCls;
        try {
            dsCls = XposedHelpers.findClass(SETTINGS_LOCAL_DATA_SOURCE_IMPL_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: SettingsLocalDataSourceImpl not found", t);
            return;
        }

        String[] methods = {"getActiveCpType", "getHomeCpType", "getInitialCpType"};
        for (String methodName : methods) {
            try {
                XposedBridge.hookAllMethods(
                        dsCls,
                        methodName,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                                if (!snap.isActive()) {
                                    return;
                                }
                                param.setResult(snap.cpType);
                                if (LOGGED_SETTINGS_DS.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: SettingsLocalDataSourceImpl CP -> "
                                                    + snap.cpType);
                                }
                            }
                        });
            } catch (Throwable t) {
                HookEntry.logE(
                        "WeatherHook: hook SettingsLocalDataSourceImpl." + methodName + " failed",
                        t);
            }
        }
    }

    private static void hookWeatherPolicyManagerImpl(ClassLoader cl) {
        Class<?> policyCls;
        try {
            policyCls = XposedHelpers.findClass(WEATHER_POLICY_MANAGER_IMPL_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: WeatherPolicyManagerImpl not found", t);
            return;
        }

        try {
            XposedBridge.hookAllMethods(
                    policyCls,
                    "supportRemoteCpConfig",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!WeatherGoConfig.getSnapshot().isActive()) {
                                return;
                            }
                            param.setResult(Boolean.FALSE);
                            if (LOGGED_REMOTE_CP_CONFIG.compareAndSet(false, true)) {
                                HookEntry.logI("WeatherHook: supportRemoteCpConfig -> false");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook supportRemoteCpConfig failed", t);
        }

        String[] hybridPolicyMethods = {
                "supportLifeStyle",
                "supportRadar",
                "supportPollen",
                "supportInsightCard"
        };
        for (String methodName : hybridPolicyMethods) {
            try {
                XposedHelpers.findAndHookMethod(
                        policyCls,
                        methodName,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                                if (!snap.shouldEnableChinaHybrid()) {
                                    return;
                                }
                                param.setResult(Boolean.TRUE);
                                if (LOGGED_HYBRID_POLICY.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: China hybrid policy enabled (LifeStyle/Radar/Pollen/Insight) for "
                                                    + snap.cpType);
                                }
                            }
                        });
            } catch (Throwable t) {
                HookEntry.logE("WeatherHook: hook " + methodName + " failed", t);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Layer 3: Persisted Device Region (0-arg only) & NetworkServiceInjector
    // -------------------------------------------------------------------------

    private static void hookWeatherRegionProviderImpl(ClassLoader cl) {
        // Hooks ONLY the 0-arg current-device region queries; leaves 1-arg (String cpName)
        // helpers intact.
        Class<?> providerCls;
        try {
            providerCls = XposedHelpers.findClass(WEATHER_REGION_PROVIDER_IMPL_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: WeatherRegionProviderImpl not found", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    providerCls,
                    "isChina",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult(Boolean.FALSE);
                            if (LOGGED_REGION_PROVIDER.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: WeatherRegionProviderImpl -> "
                                                + snap.cpType
                                                + " (non-CN)");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isChina() failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    providerCls,
                    "isGlobal",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult("TWC".equals(snap.cpType));
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isGlobal() failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    providerCls,
                    "isKorea",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult("KOR".equals(snap.cpType));
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isKorea() failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    providerCls,
                    "isJapan",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult("JPN_V4".equals(snap.cpType));
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isJapan() failed", t);
        }
    }

    private static void hookNetworkServiceInjector(ClassLoader cl) {
        Class<?> injectorCls;
        try {
            injectorCls = XposedHelpers.findClass(NETWORK_SERVICE_INJECTOR_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: NetworkServiceInjector not found", t);
            return;
        }

        // Ensure fallback provider selection matches user-chosen CP even on One UI 8.5/9.0.
        try {
            XposedHelpers.findAndHookMethod(
                    injectorCls,
                    "getForecastProviderByCountryCode",
                    int.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.isActive()) {
                                return;
                            }
                            Object fp = resolveForecastProviderSingleton(cl, snap.cpType);
                            if (fp != null) {
                                param.setResult(fp);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "WeatherHook: hook NetworkServiceInjector.getForecastProviderByCountryCode failed",
                    t);
        }

        for (Method m : injectorCls.getDeclaredMethods()) {
            if (m.isSynthetic() || m.isBridge()) {
                continue;
            }
            if (m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == String.class
                    && matchesKotlinInternalMethod(m, "setApiBaseUrl")) {
                hookSetApiBaseUrl(cl, m);
                continue;
            }
            if (m.getParameterCount() != 0 || m.getReturnType() != String.class) {
                continue;
            }
            if (matchesKotlinInternalMethod(m, "getApiBaseUrl")) {
                hookGetApiBaseUrl(cl, m);
            } else if (matchesKotlinInternalMethod(m, "getApiKey")) {
                hookTwcScopedStringGetter(m, WeatherHybridHelper::getTwcApiKey);
            } else if (matchesKotlinInternalMethod(m, "getPartnerCode")) {
                hookTwcScopedStringGetter(m, WeatherHybridHelper::getTwcPartnerCode);
            } else if (matchesKotlinInternalMethod(m, "getCountryCode")) {
                hookTwcScopedStringGetter(m, () -> "HK");
            } else if (matchesKotlinInternalMethod(m, "getSalesCode")) {
                hookTwcScopedStringGetter(m, () -> "TGY");
            }
        }
    }

    private interface StringSupplier {
        String get();
    }

    private static void hookSetApiBaseUrl(ClassLoader cl, Method m) {
        try {
            HookEntry.hookExactMethod(
                    m,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.isActive()
                                    || !"HUA".equals(snap.cpType)
                                    || param.args == null
                                    || param.args.length == 0
                                    || !(param.args[0] instanceof String)) {
                                return;
                            }
                            String huaBase = resolveHuaBaseUrl(cl);
                            if (huaBase == null || huaBase.isEmpty()) {
                                return;
                            }
                            String incoming = ((String) param.args[0]).trim();
                            String normIncoming = incoming.endsWith("/") ? incoming : (incoming + "/");
                            if (!huaBase.equals(normIncoming)) {
                                param.args[0] = huaBase;
                                if (LOGGED_HUA_BASE_URL_FIX.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: protected HUA srcBaseUrl at setApiBaseUrl");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook NetworkServiceInjector.setApiBaseUrl failed", t);
        }
    }

    private static void hookGetApiBaseUrl(ClassLoader cl, Method m) {
        try {
            HookEntry.hookExactMethod(
                    m,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            GET_BASE_URL_HANDLED_AS_TWC.remove();
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.shouldEnableChinaHybrid() || !isTwcCallerOnStack()) {
                                return;
                            }
                            String baseUrl = WeatherHybridHelper.getTwcBaseUrl();
                            if (baseUrl == null || baseUrl.isEmpty()) {
                                WeatherHybridHelper.captureTwcBaseUrlIfNeeded(
                                        cl, WeatherGoConfig.getAppContext());
                                baseUrl = WeatherHybridHelper.getTwcBaseUrl();
                            }
                            if (baseUrl != null && !baseUrl.isEmpty()) {
                                param.setResult(baseUrl);
                                GET_BASE_URL_HANDLED_AS_TWC.set(Boolean.TRUE);
                                logTwcStackIsolationOnce();
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Boolean handledAsTwc = GET_BASE_URL_HANDLED_AS_TWC.get();
                            if (handledAsTwc != null) {
                                GET_BASE_URL_HANDLED_AS_TWC.remove();
                                return;
                            }
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (!snap.isActive() || !"HUA".equals(snap.cpType)) {
                                return;
                            }
                            Object res = param.getResult();
                            if (!(res instanceof String)) {
                                return;
                            }
                            String huaBase = resolveHuaBaseUrl(cl);
                            if (huaBase == null || huaBase.isEmpty()) {
                                return;
                            }
                            String url = ((String) res).trim();
                            String normUrl = url.endsWith("/") ? url : (url + "/");
                            if (!huaBase.equals(normUrl)) {
                                param.setResult(huaBase);
                                if (LOGGED_HUA_BASE_URL_FIX.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: restored HUA srcBaseUrl at getApiBaseUrl");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook NetworkServiceInjector.getApiBaseUrl failed", t);
        }
    }

    private static void hookTwcScopedStringGetter(Method m, StringSupplier valueSupplier) {
        try {
            HookEntry.hookExactMethod(
                    m,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!WeatherGoConfig.getSnapshot().shouldEnableChinaHybrid()) {
                                return;
                            }
                            if (!isTwcCallerOnStack()) {
                                return;
                            }
                            String value = valueSupplier.get();
                            if (value != null && !value.isEmpty()) {
                                param.setResult(value);
                                logTwcStackIsolationOnce();
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook NetworkServiceInjector." + m.getName() + " failed", t);
        }
    }

    private static void logTwcStackIsolationOnce() {
        if (LOGGED_TWC_STACK_ISOLATION.compareAndSet(false, true)) {
            HookEntry.logI("WeatherHook: cross-thread TWC caller isolation active");
        }
    }

    private static boolean matchesKotlinInternalMethod(Method method, String exactBaseName) {
        String name = method.getName();
        return exactBaseName.equals(name) || name.startsWith(exactBaseName + "$");
    }

    /**
     * Identifies whether the current NetworkServiceInjector getter call belongs to a TWC
     * network/converter pipeline. Unlike ThreadLocal flags, call-stack inspection stays
     * 100% accurate across Kotlin coroutine dispatches and OkHttp worker thread hops while
     * keeping China CP (HUA/BW) requests completely isolated.
     */
    private static boolean isTwcCallerOnStack() {
        StackTraceElement[] frames = Thread.currentThread().getStackTrace();
        int limit = Math.min(frames.length, MAX_STACK_SCAN_FRAMES);
        for (int i = 2; i < limit; i++) {
            StackTraceElement frame = frames[i];
            String cls = frame.getClassName();
            if (cls == null
                    || cls.startsWith("com.lapp.unlockai.")
                    || cls.startsWith("java.")
                    || cls.startsWith("dalvik.")
                    || cls.startsWith("de.robv.android.xposed.")) {
                continue;
            }
            if (cls.contains(".twc.")) {
                return true;
            }
            if (WEATHER_RETROFIT_SERVICE_CLASS.equals(cls)) {
                String methodName = frame.getMethodName();
                if (methodName != null
                        && methodName.toLowerCase(Locale.US).contains("twcretrofitservice")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object resolveForecastProviderSingleton(ClassLoader cl, String cpType) {
        if (cl == null || cpType == null) {
            return null;
        }
        String className;
        switch (cpType) {
            case "TWC":
                className = FP_TWC_CLASS;
                break;
            case "KOR":
                className = FP_KOR_CLASS;
                break;
            case "JPN_V4":
                className = FP_JPN_CLASS;
                break;
            case "HUA":
                className = FP_HUA_CLASS;
                break;
            case "BW":
                className = FP_BW_CLASS;
                break;
            default:
                return null;
        }
        try {
            Class<?> fpCls = XposedHelpers.findClass(className, cl);
            return XposedHelpers.getStaticObjectField(fpCls, "INSTANCE");
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String resolveHuaBaseUrl(ClassLoader cl) {
        String cached = sHuaBaseUrl;
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        if (cl == null) {
            return null;
        }
        try {
            Class<?> injectorCls = XposedHelpers.findClass(NETWORK_SERVICE_INJECTOR_CLASS, cl);
            Object injector = XposedHelpers.getStaticObjectField(injectorCls, "INSTANCE");
            if (injector == null) {
                return null;
            }
            Context ctx = WeatherGoConfig.getAppContext();
            if (ctx == null) {
                try {
                    Object appObj = XposedHelpers.getObjectField(injector, "application");
                    if (appObj instanceof Context) {
                        ctx = (Context) appObj;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (ctx == null) {
                return null;
            }
            Object huaProvider = resolveForecastProviderSingleton(cl, "HUA");
            if (huaProvider == null) {
                return null;
            }
            Object baseUrlObj = XposedHelpers.callMethod(
                    injector, "getBaseUrl", ctx, huaProvider);
            if (baseUrlObj instanceof String) {
                String trimmed = ((String) baseUrlObj).trim();
                if (!trimmed.isEmpty()) {
                    String normalized = trimmed.endsWith("/") ? trimmed : (trimmed + "/");
                    sHuaBaseUrl = normalized;
                    return normalized;
                }
            }
        } catch (Throwable t) {
            if (LOGGED_HUA_BASE_URL_FIX.compareAndSet(false, true)) {
                HookEntry.logE("WeatherHook: resolveHuaBaseUrl failed", t);
            }
        }
        return null;
    }

    // -------------------------------------------------------------------------
    // Hybrid Data Enrichment (Native Remote Converter Hooks)
    // -------------------------------------------------------------------------

    private static void hookHybridDataEnrichment(ClassLoader cl) {
        try {
            Class<?> convertRemoteWeatherCls = XposedHelpers.findClass(
                    CONVERT_REMOTE_WEATHER_CLASS, cl);
            XposedBridge.hookAllConstructors(
                    convertRemoteWeatherCls,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            WeatherHybridHelper.setConvertRemoteWeather(param.thisObject);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook ConvertRemoteWeather constructors failed", t);
        }

        try {
            Class<?> paramsCls = XposedHelpers.findClass(FORECAST_PROVIDER_PARAMS_CLASS, cl);
            XposedBridge.hookAllConstructors(
                    paramsCls,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            WeatherHybridHelper.captureTwcCredentials(param.thisObject);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook ForecastProviderParams constructors failed", t);
        }

        try {
            Class<?> weatherCls = XposedHelpers.findClass(WEATHER_CLASS, cl);
            Class<?> weatherUnitsCls = XposedHelpers.findClass(WEATHER_UNITS_CLASS, cl);

            hookRemoteConverterInvoke(
                    cl,
                    CONVERT_REMOTE_WEATHER_CLASS,
                    WEATHER_AND_LOCATION_CONTAINER_CLASS,
                    3,
                    weatherCls,
                    weatherUnitsCls,
                    true);
            hookRemoteConverterInvoke(
                    cl,
                    CONVERT_REMOTE_FORECAST_AND_LOCATION_CLASS,
                    FORECAST_AND_LOCATION_CONTAINER_CLASS,
                    3,
                    weatherCls,
                    weatherUnitsCls,
                    false);
            hookRemoteConverterInvoke(
                    cl,
                    CONVERT_REMOTE_FORECAST_CLASS,
                    FORECAST_CONTAINER_CLASS,
                    5,
                    weatherCls,
                    weatherUnitsCls,
                    false);

            Class<?> convertToEntityCls = XposedHelpers.findClass(
                    CONVERT_TO_WEATHER_ENTITY_CLASS, cl);
            XposedHelpers.findAndHookMethod(
                    convertToEntityCls,
                    "invoke",
                    weatherCls,
                    weatherUnitsCls,
                    weatherUnitsCls,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length < 3) {
                                return;
                            }
                            WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot();
                            if (snap.isActive() && "TWC".equals(snap.cpType)) {
                                WeatherRadarTuner.tuneWeatherRadarsNonBlocking(param.args[0]);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook converter pipeline failed", t);
        }
    }

    private static void hookRemoteConverterInvoke(
            ClassLoader cl,
            String converterClassName,
            String expectedContainerClassName,
            int expectedParamCount,
            Class<?> weatherCls,
            Class<?> weatherUnitsCls,
            boolean captureConverterInstance) {
        try {
            Class<?> converterCls = XposedHelpers.findClass(converterClassName, cl);
            Class<?> containerCls = XposedHelpers.findClass(expectedContainerClassName, cl);
            List<Method> matches = new ArrayList<>();
            for (Method m : converterCls.getDeclaredMethods()) {
                if (m.isSynthetic() || m.isBridge()) {
                    continue;
                }
                if (!m.getName().startsWith("invoke")
                        || m.getParameterCount() != expectedParamCount) {
                    continue;
                }
                Class<?>[] params = m.getParameterTypes();
                if (params[0] == containerCls
                        && params[expectedParamCount - 2] == weatherUnitsCls
                        && params[expectedParamCount - 1].isInterface()) {
                    matches.add(m);
                }
            }
            if (matches.size() != 1) {
                HookEntry.logE(
                        "WeatherHook: expected unique invoke on "
                                + converterClassName
                                + ", found "
                                + matches.size(),
                        null);
                return;
            }
            Method target = matches.get(0);
            final Class<?> contIface = target.getParameterTypes()[expectedParamCount - 1];
            HookEntry.hookExactMethod(
                    target,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (captureConverterInstance && param.thisObject != null) {
                                WeatherHybridHelper.setConvertRemoteWeather(param.thisObject);
                            }
                            if (!WeatherGoConfig.getSnapshot().shouldEnableChinaHybrid()) {
                                return;
                            }
                            if (param.args == null
                                    || param.args.length != expectedParamCount
                                    || param.args[0] == null) {
                                return;
                            }
                            if (WeatherHybridHelper.isOwnTwcContainer(param.args[0])) {
                                return;
                            }
                            Object units = param.args[expectedParamCount - 2];
                            Object origCont = param.args[expectedParamCount - 1];
                            if (origCont == null || units == null) {
                                return;
                            }
                            param.args[expectedParamCount - 1] =
                                    WeatherHybridHelper.wrapContinuationForEnrichment(
                                            cl, contIface, origCont, weatherCls, units);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args == null || param.args.length != expectedParamCount) {
                                return;
                            }
                            Object cont = param.args[expectedParamCount - 1];
                            Object units = WeatherHybridHelper.extractWrappedUnits(cont);
                            if (units == null) {
                                return;
                            }
                            Object res = param.getResult();
                            if (!weatherCls.isInstance(res)) {
                                return;
                            }
                            Object callerCtx = WeatherHybridHelper.extractWrappedContext(cont);
                            WeatherHybridHelper.enrichChinaWeatherSafe(cl, res, units, callerCtx);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook " + converterClassName + " failed", t);
        }
    }
}
