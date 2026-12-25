package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Samsung Weather (com.sec.android.daemonapp) WeatherGo hooks.
 * Syncs switch, selected CP (TWC / KOR / JPN_V4 / HUA / BW), and region consistency
 * state from UnlockAI's isolated ContentProvider endpoint:
 * content://com.lapp.unlockai.config/weathergo
 */
public final class WeatherHook {
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/weathergo");
    private static final String CONFIG_METHOD_GET = "get_weathergo_config";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_CP_TYPE = "weathergo_cp_type";
    private static final String KEY_COUNTRY_CODE = "weathergo_country_code";
    private static final String KEY_SALES_CODE = "weathergo_sales_code";
    private static final String KEY_FULL_REGION = "weathergo_full_region";

    private static final String CONFIG_CACHE_FILE = "unlockai_weathergo_config.properties";
    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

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
    private static final String PROFILE_CONFIGURATOR_IMPL_CLASS =
            "com.samsung.android.weather.data.source.local.profile.ProfileConfiguratorImpl";
    private static final String SETTINGS_LOCAL_DATA_SOURCE_IMPL_CLASS =
            "com.samsung.android.weather.data.source.local.setting.SettingsLocalDataSourceImpl";
    private static final String CONVERT_REMOTE_WEATHER_CLASS =
            "com.samsung.android.weather.data.repo.weather.converter.remote.ConvertRemoteWeather";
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
    private static final String TWC_AUTH_INTERCEPTOR_CLASS =
            "com.samsung.android.weather.networkapi.network.retrofit.twc.TwcAuthInterceptor";
    private static final String REFRESH_WORKER_CLASS =
            "com.samsung.android.weather.sync.worker.RefreshWorker";
    private static final String HUA_PROVIDER_CLASS =
            "com.samsung.android.weather.networkapi.config.ForecastProvider$SamsungHuafengAccu";

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();

    private static final AtomicBoolean LOGGED_CONFIG_SYNC = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_GET_DEVICE_CP = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_GET_ACTIVE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SET_ACTIVE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_WEATHER_REGION = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_REGION_PROVIDER = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_REMOTE_CP_CONFIG = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_HYBRID_POLICY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_PROFILE_CONFIG = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SETTINGS_DS = new AtomicBoolean(false);
    private static final AtomicBoolean HOOKED_DEVICE_SERVICE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_DEVICE_COUNTRY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_DEVICE_SALES = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_HUA_BASE_URL_FIX = new AtomicBoolean(false);

    private static volatile Context sAppContext;
    private static volatile boolean sEnabled = false;
    private static volatile String sTargetCp = "TWC";
    private static volatile String sTargetCountryCode = "HK";
    private static volatile String sTargetSalesCode = "TGY";
    private static volatile boolean sFullRegion = true;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;
    private static volatile String sHuaBaseUrl;

    private WeatherHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;

        // Load config synchronously at the start of Application.onCreate before
        // Hilt/WeatherStaticPolicy initializes, and register live observer.
        hookApplicationLifecycle();
        // Hook SepDeviceService before WeatherStaticPolicy initializes.
        hookSepDeviceServiceEarly(cl);
        hookForecastProviderManager(cl);
        hookWeatherRegion(cl);
        hookWeatherRegionProviderImpl(cl);
        hookWeatherPolicyManagerImpl(cl);
        hookProfileConfiguratorImpl(cl);
        hookSettingsLocalDataSourceImpl(cl);
        hookHybridDataEnrichment(cl);
    }

    private static void hookApplicationLifecycle() {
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
            HookEntry.logE("WeatherHook: hook Application.onCreate failed", t);
        }
    }

    private static void ensureInitialized(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        if (appCtx == null) {
            appCtx = ctx;
        }
        sAppContext = appCtx;
        registerConfigObserverOnce(appCtx);
        if (!sConfigLoaded) {
            loadDiskCacheIfPresent(appCtx);
        }
        final Context refreshCtx = appCtx;
        if (!sConfigLoaded) {
            try {
                Future<?> f = CONFIG_EXECUTOR.submit(() -> refreshConfigSync(refreshCtx, true));
                f.get(INIT_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
                // Bounded wait exceeded or interrupted; background refresh will finish & cache.
            }
        } else {
            CONFIG_EXECUTOR.execute(() -> refreshConfigSync(refreshCtx, true));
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
                        CONFIG_EXECUTOR.execute(() -> refreshConfigSync(ctx, true));
                    }
                };
                ctx.getContentResolver().registerContentObserver(CONFIG_URI, true, observer);
                sObserverRegistered = true;
            } catch (Throwable t) {
                HookEntry.logE("WeatherHook: registerConfigObserver failed", t);
            }
        }
    }

    private static boolean isActive() {
        ensureConfigFresh();
        return sConfigLoaded && sEnabled;
    }

    private static boolean isChinaTarget(String cp) {
        return "HUA".equals(cp) || "BW".equals(cp);
    }

    private static boolean shouldSpoofRegion() {
        if (!isActive()) {
            return false;
        }
        return sFullRegion && !isChinaTarget(sTargetCp);
    }

    private static boolean shouldEnableChinaHybridCards() {
        return isActive() && sFullRegion && isChinaTarget(sTargetCp);
    }

    private static void ensureConfigFresh() {
        Context ctx = resolveAppContext();
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!sConfigLoaded) {
            loadDiskCacheIfPresent(ctx);
        }
        if (!sConfigLoaded) {
            if (now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    sLastAttemptElapsedMs = now;
                    final Context refreshCtx = ctx;
                    CONFIG_EXECUTOR.execute(() -> refreshConfigSync(refreshCtx, false));
                } else {
                    refreshConfigSync(ctx, false);
                }
            }
            return;
        }
        if (now - sLastRefreshElapsedMs >= CONFIG_TTL_MS
                && now - sLastAttemptElapsedMs >= CONFIG_TTL_MS) {
            sLastAttemptElapsedMs = now;
            final Context refreshCtx = ctx;
            CONFIG_EXECUTOR.execute(() -> refreshConfigSync(refreshCtx, false));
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

    private static void refreshConfigSync(Context ctx, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force) {
            if (sConfigLoaded && now - sLastRefreshElapsedMs < CONFIG_TTL_MS) {
                return;
            }
            if (!sConfigLoaded && now - sLastAttemptElapsedMs < CONFIG_RETRY_BACKOFF_MS) {
                return;
            }
        }
        synchronized (REFRESH_LOCK) {
            now = SystemClock.elapsedRealtime();
            if (!force) {
                if (sConfigLoaded && now - sLastRefreshElapsedMs < CONFIG_TTL_MS) {
                    return;
                }
                if (!sConfigLoaded && now - sLastAttemptElapsedMs < CONFIG_RETRY_BACKOFF_MS) {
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
                boolean enabled = res.getBoolean(KEY_ENABLED, false);
                String cp = res.getString(KEY_CP_TYPE, "TWC");
                if (cp == null || cp.isEmpty()) {
                    cp = "TWC";
                }
                String country = res.getString(KEY_COUNTRY_CODE, "HK");
                if (country == null || country.isEmpty()) {
                    country = "HK";
                }
                String sales = res.getString(KEY_SALES_CODE, "TGY");
                if (sales == null || sales.isEmpty()) {
                    sales = "TGY";
                }
                boolean fullRegion = res.getBoolean(KEY_FULL_REGION, true);

                boolean changed = !sConfigLoaded
                        || sEnabled != enabled
                        || !cp.equals(sTargetCp)
                        || !country.equals(sTargetCountryCode)
                        || !sales.equals(sTargetSalesCode)
                        || sFullRegion != fullRegion;

                sEnabled = enabled;
                sTargetCp = cp;
                sTargetCountryCode = country;
                sTargetSalesCode = sales;
                sFullRegion = fullRegion;
                sConfigLoaded = true;
                sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
                LOGGED_CONFIG_ERROR.set(false);
                saveDiskCacheQuietly(ctx, enabled, cp, country, sales, fullRegion);

                if (changed && LOGGED_CONFIG_SYNC.compareAndSet(false, true)) {
                    HookEntry.logI(
                            "WeatherHook: config synced enabled="
                                    + sEnabled
                                    + ", cp="
                                    + sTargetCp
                                    + ", fullRegion="
                                    + sFullRegion
                                    + ", region="
                                    + sTargetCountryCode
                                    + "/"
                                    + sTargetSalesCode);
                }
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE("WeatherHook: refreshConfigSync failed", t);
                }
            }
        }
    }

    private static File resolveConfigCacheFile(Context ctx) {
        try {
            File cacheDir = ctx.getCacheDir();
            return cacheDir != null ? new File(cacheDir, CONFIG_CACHE_FILE) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void loadDiskCacheIfPresent(Context ctx) {
        File file = resolveConfigCacheFile(ctx);
        if (file == null || !file.isFile()) {
            return;
        }
        synchronized (REFRESH_LOCK) {
            if (sConfigLoaded) {
                return;
            }
            try (FileInputStream fis = new FileInputStream(file)) {
                Properties p = new Properties();
                p.load(fis);
                String enabledVal = p.getProperty(KEY_ENABLED);
                if (enabledVal == null) {
                    return;
                }
                String cp = p.getProperty(KEY_CP_TYPE, "TWC");
                if (cp == null || cp.isEmpty()) {
                    cp = "TWC";
                }
                String country = p.getProperty(KEY_COUNTRY_CODE, "HK");
                if (country == null || country.isEmpty()) {
                    country = "HK";
                }
                String sales = p.getProperty(KEY_SALES_CODE, "TGY");
                if (sales == null || sales.isEmpty()) {
                    sales = "TGY";
                }
                boolean fullRegion = Boolean.parseBoolean(p.getProperty(KEY_FULL_REGION, "true"));
                sEnabled = Boolean.parseBoolean(enabledVal);
                sTargetCp = cp;
                sTargetCountryCode = country;
                sTargetSalesCode = sales;
                sFullRegion = fullRegion;
                sConfigLoaded = true;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void saveDiskCacheQuietly(
            Context ctx,
            boolean enabled,
            String cp,
            String country,
            String sales,
            boolean fullRegion) {
        File file = resolveConfigCacheFile(ctx);
        if (file == null) {
            return;
        }
        try {
            Properties p = new Properties();
            p.setProperty(KEY_ENABLED, Boolean.toString(enabled));
            p.setProperty(KEY_CP_TYPE, cp);
            p.setProperty(KEY_COUNTRY_CODE, country);
            p.setProperty(KEY_SALES_CODE, sales);
            p.setProperty(KEY_FULL_REGION, Boolean.toString(fullRegion));
            try (FileOutputStream fos = new FileOutputStream(file)) {
                p.store(fos, "UnlockAI WeatherGo config cache");
            }
        } catch (Throwable ignored) {
        }
    }

    private static void hookSepDeviceServiceEarly(ClassLoader cl) {
        try {
            Class<?> sepCls = XposedHelpers.findClass(SEP_DEVICE_SERVICE_CLASS, cl);
            hookDeviceServiceClassOnce(sepCls);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: SepDeviceService early hook failed", t);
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

        hookGetDeviceCpType(fpmCls);
        hookGetActive(fpmCls);
        hookSetActive(fpmCls, cl);
        hookFpmConstructorsForDeviceService(fpmCls);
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

    private static void hookGetDeviceCpType(Class<?> fpmCls) {
        try {
            XposedHelpers.findAndHookMethod(
                    fpmCls,
                    "getDeviceCpType",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isActive()) {
                                return;
                            }
                            String targetCp = sTargetCp;
                            Object targetInfo = resolveTargetCpInfo(param.thisObject, targetCp);
                            if (targetInfo != null) {
                                param.setResult(targetInfo);
                                if (LOGGED_GET_DEVICE_CP.compareAndSet(false, true)) {
                                    HookEntry.logI("WeatherHook: getDeviceCpType -> " + targetCp);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hookGetDeviceCpType failed", t);
        }
    }

    private static void hookGetActive(Class<?> fpmCls) {
        try {
            XposedHelpers.findAndHookMethod(
                    fpmCls,
                    "getActive",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isActive()) {
                                return;
                            }
                            String targetCp = sTargetCp;
                            Object targetInfo = resolveTargetCpInfo(param.thisObject, targetCp);
                            if (targetInfo != null) {
                                param.setResult(targetInfo);
                                if (LOGGED_GET_ACTIVE.compareAndSet(false, true)) {
                                    HookEntry.logI("WeatherHook: getActive -> " + targetCp);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hookGetActive failed", t);
        }
    }

    private static void hookSetActive(Class<?> fpmCls, ClassLoader cl) {
        try {
            Class<?> cpInfoCls = XposedHelpers.findClass(CP_INFO_CLASS, cl);
            XposedHelpers.findAndHookMethod(
                    fpmCls,
                    "setActive",
                    cpInfoCls,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isActive() || param.args == null || param.args.length == 0) {
                                return;
                            }
                            String targetCp = sTargetCp;
                            Object targetInfo = resolveTargetCpInfo(param.thisObject, targetCp);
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
                            if (!targetCp.equals(origName)) {
                                param.args[0] = targetInfo;
                                if (LOGGED_SET_ACTIVE.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: setActive overridden ("
                                                    + origName
                                                    + " -> "
                                                    + targetCp
                                                    + ")");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hookSetActive failed", t);
        }
    }

    private static void hookFpmConstructorsForDeviceService(Class<?> fpmCls) {
        try {
            XposedBridge.hookAllConstructors(
                    fpmCls,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (HOOKED_DEVICE_SERVICE.get() || param.thisObject == null) {
                                return;
                            }
                            try {
                                Object ssp = XposedHelpers.getObjectField(
                                        param.thisObject, "systemServiceProvider");
                                if (ssp == null) {
                                    return;
                                }
                                Object systemService = XposedHelpers.callMethod(ssp, "invoke");
                                if (systemService == null) {
                                    return;
                                }
                                Object deviceService = XposedHelpers.callMethod(
                                        systemService, "getDeviceService");
                                hookDeviceServiceOnce(deviceService);
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "WeatherHook: extract DeviceService from FPM failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hookFpmConstructorsForDeviceService failed", t);
        }
    }

    private static void hookWeatherRegion(ClassLoader cl) {
        Class<?> regionCls;
        try {
            regionCls = XposedHelpers.findClass(WEATHER_REGION_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: WeatherRegion not found", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    regionCls,
                    "getActiveCp",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isActive()) {
                                return;
                            }
                            String targetCp = sTargetCp;
                            param.setResult(targetCp);
                            if (LOGGED_WEATHER_REGION.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: WeatherRegion.getActiveCp -> " + targetCp);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegion.getActiveCp failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    regionCls,
                    "isChina",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult(Boolean.FALSE);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegion.isChina(String) failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    regionCls,
                    "isGlobal",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult("TWC".equals(sTargetCp));
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegion.isGlobal(String,int) failed", t);
        }
    }

    private static void hookWeatherRegionProviderImpl(ClassLoader cl) {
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
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult(Boolean.FALSE);
                            if (LOGGED_REGION_PROVIDER.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: WeatherRegionProviderImpl -> "
                                                + sTargetCp
                                                + " (non-CN)");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isChina failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    providerCls,
                    "isGlobal",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult("TWC".equals(sTargetCp));
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isGlobal failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    providerCls,
                    "isKorea",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult("KOR".equals(sTargetCp));
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isKorea failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    providerCls,
                    "isJapan",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult("JPN_V4".equals(sTargetCp));
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook WeatherRegionProviderImpl.isJapan failed", t);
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
                            if (!isActive()) {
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
                                if (!shouldEnableChinaHybridCards()) {
                                    return;
                                }
                                param.setResult(Boolean.TRUE);
                                if (LOGGED_HYBRID_POLICY.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: China hybrid policy enabled (LifeStyle/Radar/Pollen/Insight) for "
                                                    + sTargetCp);
                                }
                            }
                        });
            } catch (Throwable t) {
                HookEntry.logE("WeatherHook: hook " + methodName + " failed", t);
            }
        }
    }

    private static void hookProfileConfiguratorImpl(ClassLoader cl) {
        Class<?> profileCfgCls;
        try {
            profileCfgCls = XposedHelpers.findClass(PROFILE_CONFIGURATOR_IMPL_CLASS, cl);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: ProfileConfiguratorImpl not found", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    profileCfgCls,
                    "countryCode",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            String country = sTargetCountryCode;
                            param.setResult(country);
                            if (LOGGED_PROFILE_CONFIG.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: ProfileConfiguratorImpl.countryCode -> "
                                                + country);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook ProfileConfiguratorImpl.countryCode failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    profileCfgCls,
                    "homeCpType",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!isActive()) {
                                return;
                            }
                            param.setResult(sTargetCp);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook ProfileConfiguratorImpl.homeCpType failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    profileCfgCls,
                    "salesCode",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            param.setResult(sTargetSalesCode);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook ProfileConfiguratorImpl.salesCode failed", t);
        }

        try {
            XposedBridge.hookAllConstructors(
                    profileCfgCls,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (HOOKED_DEVICE_SERVICE.get() || param.thisObject == null) {
                                return;
                            }
                            try {
                                Object systemService = XposedHelpers.getObjectField(
                                        param.thisObject, "systemService");
                                if (systemService == null) {
                                    return;
                                }
                                Object deviceService = XposedHelpers.callMethod(
                                        systemService, "getDeviceService");
                                hookDeviceServiceOnce(deviceService);
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "WeatherHook: extract DeviceService from ProfileCfg failed",
                                        t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook ProfileConfiguratorImpl constructors failed", t);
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
                                if (!isActive()) {
                                    return;
                                }
                                String targetCp = sTargetCp;
                                param.setResult(targetCp);
                                if (LOGGED_SETTINGS_DS.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherHook: SettingsLocalDataSourceImpl CP -> "
                                                    + targetCp);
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

    private static void hookDeviceServiceOnce(Object deviceService) {
        if (deviceService == null) {
            return;
        }
        hookDeviceServiceClassOnce(deviceService.getClass());
    }

    private static void hookDeviceServiceClassOnce(Class<?> dsCls) {
        if (dsCls == null) {
            return;
        }
        if (!HOOKED_DEVICE_SERVICE.compareAndSet(false, true)) {
            return;
        }
        boolean hookedAny = false;
        try {
            XposedHelpers.findAndHookMethod(
                    dsCls,
                    "getCountryCode",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            String country = sTargetCountryCode;
                            param.setResult(country);
                            if (LOGGED_DEVICE_COUNTRY.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: DeviceService.getCountryCode -> "
                                                + country
                                                + " ("
                                                + dsCls.getName()
                                                + ")");
                            }
                        }
                    });
            hookedAny = true;
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook DeviceService.getCountryCode failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    dsCls,
                    "getSalesCode",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldSpoofRegion()) {
                                return;
                            }
                            String sales = sTargetSalesCode;
                            param.setResult(sales);
                            if (LOGGED_DEVICE_SALES.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherHook: DeviceService.getSalesCode -> "
                                                + sales
                                                + " ("
                                                + dsCls.getName()
                                                + ")");
                            }
                        }
                    });
            hookedAny = true;
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook DeviceService.getSalesCode failed", t);
        }

        if (!hookedAny) {
            HOOKED_DEVICE_SERVICE.set(false);
        }
    }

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
            Class<?> convertToEntityCls = XposedHelpers.findClass(
                    CONVERT_TO_WEATHER_ENTITY_CLASS, cl);
            Class<?> weatherCls = XposedHelpers.findClass(WEATHER_CLASS, cl);
            Class<?> weatherUnitsCls = XposedHelpers.findClass(WEATHER_UNITS_CLASS, cl);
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
                            if (shouldEnableChinaHybridCards()) {
                                Object units = param.args[1] != null ? param.args[1] : param.args[2];
                                WeatherHybridHelper.enrichChinaWeatherIfNeeded(
                                        cl, param.args[0], units);
                            } else if (isActive() && "TWC".equals(sTargetCp)) {
                                WeatherHybridHelper.tuneRadarPrecisionForWeather(param.args[0]);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook ConvertToWeatherEntity.invoke failed", t);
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
            Class<?> retrofitCls = XposedHelpers.findClass(WEATHER_RETROFIT_SERVICE_CLASS, cl);
            XposedBridge.hookAllMethods(
                    retrofitCls,
                    "getTwcRetrofitService",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldEnableChinaHybridCards()) {
                                return;
                            }
                            WeatherHybridHelper.captureTwcBaseUrlIfNeeded(cl, sAppContext);
                            WeatherHybridHelper.setInTwcBaseUrl(true);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            WeatherHybridHelper.setInTwcBaseUrl(false);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "WeatherHook: hook WeatherRetrofitService.getTwcRetrofitService failed", t);
        }

        try {
            Class<?> authCls = XposedHelpers.findClass(TWC_AUTH_INTERCEPTOR_CLASS, cl);
            XposedBridge.hookAllMethods(
                    authCls,
                    "intercept",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldEnableChinaHybridCards()) {
                                return;
                            }
                            WeatherHybridHelper.setInTwcAuth(true);
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            WeatherHybridHelper.setInTwcAuth(false);
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook TwcAuthInterceptor.intercept failed", t);
        }

        try {
            Class<?> injectorCls = XposedHelpers.findClass(NETWORK_SERVICE_INJECTOR_CLASS, cl);
            for (Method m : injectorCls.getDeclaredMethods()) {
                if (m.getParameterCount() != 0 || m.isSynthetic() || m.isBridge()) {
                    continue;
                }
                String name = m.getName();
                if (name.startsWith("getApiBaseUrl")) {
                    HookEntry.hookExactMethod(
                            m,
                            new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!WeatherHybridHelper.isInTwcBaseUrl()) {
                                        return;
                                    }
                                    String baseUrl = WeatherHybridHelper.getTwcBaseUrl();
                                    if (baseUrl != null && !baseUrl.isEmpty()) {
                                        param.setResult(baseUrl);
                                    }
                                }

                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    if (!isActive()
                                            || !"HUA".equals(sTargetCp)
                                            || WeatherHybridHelper.isInTwcBaseUrl()) {
                                        return;
                                    }
                                    Object res = param.getResult();
                                    if (!(res instanceof String)) {
                                        return;
                                    }
                                    String url = ((String) res).trim();
                                    String huaBase = resolveHuaBaseUrl(cl);
                                    if (huaBase == null || huaBase.isEmpty()) {
                                        return;
                                    }
                                    String normUrl = url.endsWith("/") ? url : (url + "/");
                                    if (!huaBase.equals(normUrl)) {
                                        param.setResult(huaBase);
                                        if (LOGGED_HUA_BASE_URL_FIX.compareAndSet(false, true)) {
                                            HookEntry.logI(
                                                    "WeatherHook: restored HUA srcBaseUrl for getApiBaseUrl");
                                        }
                                    }
                                }
                            });
                } else if (name.startsWith("getApiKey")) {
                    HookEntry.hookExactMethod(
                            m,
                            new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!WeatherHybridHelper.isInTwcAuth()
                                            && !WeatherHybridHelper.isInTwcFetch()) {
                                        return;
                                    }
                                    String apiKey = WeatherHybridHelper.getTwcApiKey();
                                    if (apiKey != null && !apiKey.isEmpty()) {
                                        param.setResult(apiKey);
                                    }
                                }
                            });
                } else if (name.startsWith("getPartnerCode")) {
                    HookEntry.hookExactMethod(
                            m,
                            new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!WeatherHybridHelper.isInTwcAuth()
                                            && !WeatherHybridHelper.isInTwcFetch()) {
                                        return;
                                    }
                                    String partner = WeatherHybridHelper.getTwcPartnerCode();
                                    if (partner != null && !partner.isEmpty()) {
                                        param.setResult(partner);
                                    }
                                }
                            });
                } else if (name.startsWith("getCountryCode")) {
                    HookEntry.hookExactMethod(
                            m,
                            new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    if (!WeatherHybridHelper.isInTwcFetch()) {
                                        return;
                                    }
                                    param.setResult("HK");
                                }
                            });
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook NetworkServiceInjector getters failed", t);
        }

        try {
            Class<?> workerCls = XposedHelpers.findClass(REFRESH_WORKER_CLASS, cl);
            XposedBridge.hookAllMethods(
                    workerCls,
                    "run",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldEnableChinaHybridCards()) {
                                return;
                            }
                            if (isManualRefreshWorker(param.thisObject)) {
                                WeatherHybridHelper.markManualRefreshStarted();
                            } else {
                                WeatherHybridHelper.markBackgroundRefreshStarted();
                            }
                        }
                    });
            XC_MethodHook endHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (isManualRefreshWorker(param.thisObject)) {
                        WeatherHybridHelper.markManualRefreshEnded();
                    }
                }
            };
            XposedBridge.hookAllMethods(workerCls, "success", endHook);
            XposedBridge.hookAllMethods(workerCls, "failure", endHook);
            XposedBridge.hookAllMethods(workerCls, "idle", endHook);
            XposedBridge.hookAllMethods(workerCls, "cancel", endHook);
        } catch (Throwable t) {
            HookEntry.logE("WeatherHook: hook RefreshWorker failed", t);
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
            Context ctx = sAppContext;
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
            Class<?> huaProviderCls = XposedHelpers.findClass(HUA_PROVIDER_CLASS, cl);
            Object huaProvider = XposedHelpers.getStaticObjectField(huaProviderCls, "INSTANCE");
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

    private static boolean isManualRefreshWorker(Object worker) {
        if (worker == null) {
            return false;
        }
        try {
            Object workerParam = XposedHelpers.callMethod(worker, "getWorkerParam");
            if (workerParam == null) {
                return false;
            }
            Object refreshParam = XposedHelpers.callMethod(workerParam, "getRefreshParam");
            if (refreshParam == null) {
                return false;
            }
            Object reason = XposedHelpers.callMethod(refreshParam, "getReason");
            if (reason == null) {
                return false;
            }
            if (reason instanceof Enum<?>) {
                return "Manual".equals(((Enum<?>) reason).name());
            }
            return "Manual".equals(String.valueOf(reason));
        } catch (Throwable ignored) {
            return false;
        }
    }
}
