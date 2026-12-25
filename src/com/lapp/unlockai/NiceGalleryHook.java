package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Canvas;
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
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * Samsung Photo Editor (com.sec.android.mimage.photoretouching) cloud AI region hook.
 * Syncs switch and target country ISO from UnlockAI's isolated ContentProvider endpoint
 * (content://com.lapp.unlockai.config/nicegallery) and automatically manages endpoint caches.
 */
public final class NiceGalleryHook {
    private static final String TARGET_PACKAGE = "com.sec.android.mimage.photoretouching";
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/nicegallery");
    private static final String CONFIG_METHOD_GET = "get_nicegallery_config";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_COUNTRY_ISO = "nicegallery_country_iso";
    private static final String KEY_REMOVE_VISIBLE_WATERMARK =
            "nicegallery_remove_visible_watermark";

    private static final String DEFAULT_COUNTRY_ISO = "US";
    private static final String GLOBAL_CONFIG_SERVER = "scs-config-use2.bixbyllm.com";
    private static final String CLASS_SEM_SYS_PROPS = "android.os.SemSystemProperties";
    private static final String CLASS_SCS_CONFIG =
            "com.samsung.android.connsource.direct.scs.SCSConfiguration";
    private static final String CLASS_SCS_LLM_CONFIG =
            "com.samsung.android.connsource.direct.scs.SCSLLMConfiguration";
    private static final String CLASS_DEVICE_UTILS =
            "com.samsung.android.connsource.utils.DeviceUtils";
    private static final String PROP_COUNTRY_ISO = "ro.csc.countryiso_code";
    private static final Pattern BIXBYLLM_CLUSTER_PATTERN =
            Pattern.compile("-(cnn1|apne2|euw1|use2)\\.bixbyllm\\.com(\\.cn)?$", Pattern.CASE_INSENSITIVE);

    private static final String CONFIG_CACHE_FILE = "unlockai_nicegallery_config.properties";
    private static final String CACHE_KEY_ENABLED = "enabled";
    private static final String CACHE_KEY_COUNTRY_ISO = "country_iso";
    private static final String CACHE_KEY_LAST_APPLIED_ENABLED = "last_applied_enabled";
    private static final String CACHE_KEY_LAST_APPLIED_COUNTRY = "last_applied_country_iso";
    private static final String CACHE_KEY_REMOVE_VISIBLE_WATERMARK = "remove_visible_watermark";

    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();
    private static final ConcurrentHashMap<String, String> LAST_LOGGED_ACTIVE_ENDPOINT =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> LAST_LOGGED_TARGET =
            new ConcurrentHashMap<>();

    private static final AtomicBoolean LOGGED_COUNTRY_ISO = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_PROP_COUNTRY_ISO = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_WATERMARK_SKIPPED = new AtomicBoolean(false);
    private static volatile String sLoggedMccCountry = null;
    private static volatile String sLoggedNetCountry = null;

    private static volatile ClassLoader sTargetClassLoader;
    private static volatile Context sAppContext;
    private static volatile boolean sEnabled = false;
    private static volatile String sTargetCountryIso = DEFAULT_COUNTRY_ISO;
    private static volatile boolean sRemoveVisibleWatermark = false;
    private static volatile Boolean sLastAppliedEnabled = null;
    private static volatile String sLastAppliedCountryIso = null;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    private NiceGalleryHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null
                || lpparam.classLoader == null
                || !TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }

        ClassLoader cl = lpparam.classLoader;
        sTargetClassLoader = cl;
        hookApplicationLifecycle(cl);
        hookSystemCountryIso(cl);
        hookDeviceUtils(cl);
        hookScsConfigClass(cl, CLASS_SCS_CONFIG, "SCSConfiguration");
        hookScsConfigClass(cl, CLASS_SCS_LLM_CONFIG, "SCSLLMConfiguration");

        NiceGalleryDexResolver.Anchors anchors = NiceGalleryDexResolver.resolve(lpparam);
        HookEntry.logI("NiceGalleryHook: DEX anchors " + anchors.summary());
        if (anchors.hasVisibleWatermark()) {
            hookVisibleWatermark(
                    cl, anchors.visibleWatermarkClass, anchors.visibleWatermarkMethod);
        } else {
            HookEntry.logI(
                    "NiceGalleryHook: visible AI watermark anchor missing, skipping");
        }
    }

    private static void hookVisibleWatermark(
            ClassLoader cl, String className, String methodName) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, cl);
            XposedHelpers.findAndHookMethod(
                    cls,
                    methodName,
                    Canvas.class,
                    Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            maybeScheduleRefresh();
                            if (sEnabled && sRemoveVisibleWatermark) {
                                param.setResult(null);
                                if (LOGGED_WATERMARK_SKIPPED.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "NiceGalleryHook: skipped visible AI watermark ("
                                                    + className
                                                    + "."
                                                    + methodName
                                                    + ")");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: hook visible watermark "
                            + className
                            + "."
                            + methodName
                            + " failed",
                    t);
        }
    }

    private static void hookApplicationLifecycle(ClassLoader cl) {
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

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object target = param.thisObject;
                            if (target instanceof Application) {
                                reconcileAllEndpointCaches(
                                        (Application) target, cl, "app_onCreate");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook Application.onCreate failed", t);
        }
    }

    private static void hookSystemCountryIso(ClassLoader cl) {
        Class<?> sysPropsCls;
        try {
            sysPropsCls = XposedHelpers.findClass(CLASS_SEM_SYS_PROPS, cl);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: find " + CLASS_SEM_SYS_PROPS + " failed", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    sysPropsCls,
                    "getCountryIso",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            maybeScheduleRefresh();
                            if (!sEnabled) {
                                return;
                            }
                            Object orig = param.getResult();
                            String target = sTargetCountryIso;
                            param.setResult(target);
                            if (LOGGED_COUNTRY_ISO.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "NiceGalleryHook: getCountryIso overridden ("
                                                + orig
                                                + " -> "
                                                + target
                                                + ")");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook SemSystemProperties.getCountryIso failed", t);
        }

        XC_MethodHook propHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (param.args == null || param.args.length == 0) {
                    return;
                }
                if (!PROP_COUNTRY_ISO.equals(param.args[0])) {
                    return;
                }
                maybeScheduleRefresh();
                if (!sEnabled) {
                    return;
                }
                Object orig = param.getResult();
                String target = sTargetCountryIso;
                param.setResult(target);
                if (LOGGED_PROP_COUNTRY_ISO.compareAndSet(false, true)) {
                    HookEntry.logI(
                            "NiceGalleryHook: "
                                    + PROP_COUNTRY_ISO
                                    + " overridden ("
                                    + orig
                                    + " -> "
                                    + target
                                    + ")");
                }
            }
        };

        try {
            XposedHelpers.findAndHookMethod(sysPropsCls, "get", String.class, propHook);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook SemSystemProperties.get(String) failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    sysPropsCls, "get", String.class, String.class, propHook);
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: hook SemSystemProperties.get(String, String) failed", t);
        }
    }

    private static void hookDeviceUtils(ClassLoader cl) {
        Class<?> deviceUtilsCls;
        try {
            deviceUtilsCls = XposedHelpers.findClass(CLASS_DEVICE_UTILS, cl);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: find " + CLASS_DEVICE_UTILS + " failed", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    deviceUtilsCls,
                    "setMcc",
                    Context.class,
                    Map.class,
                    new XC_MethodHook() {
                        @Override
                        @SuppressWarnings("unchecked")
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!sEnabled) {
                                return;
                            }
                            Object result = param.getResult();
                            if (result instanceof Map) {
                                String country = sTargetCountryIso;
                                String mcc = mccForCountry(country);
                                ((Map<String, Object>) result).put("mcc", mcc);
                                if (!country.equals(sLoggedMccCountry)) {
                                    sLoggedMccCountry = country;
                                    HookEntry.logI(
                                            "NiceGalleryHook: DeviceUtils.setMcc overridden -> "
                                                    + mcc
                                                    + " (country="
                                                    + country
                                                    + ")");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook DeviceUtils.setMcc failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    deviceUtilsCls,
                    "setNetworkCountryCode",
                    Context.class,
                    Map.class,
                    new XC_MethodHook() {
                        @Override
                        @SuppressWarnings("unchecked")
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!sEnabled) {
                                return;
                            }
                            Object result = param.getResult();
                            if (result instanceof Map) {
                                String country = sTargetCountryIso;
                                String netCountry = country.toLowerCase(Locale.US);
                                ((Map<String, Object>) result)
                                        .put("network-country-code", netCountry);
                                if (!country.equals(sLoggedNetCountry)) {
                                    sLoggedNetCountry = country;
                                    HookEntry.logI(
                                            "NiceGalleryHook: DeviceUtils.setNetworkCountryCode overridden -> "
                                                    + netCountry
                                                    + " (country="
                                                    + country
                                                    + ")");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: hook DeviceUtils.setNetworkCountryCode failed", t);
        }
    }

    private static void hookScsConfigClass(ClassLoader cl, String className, String simpleName) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(className, cl);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: find " + className + " failed", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    cls,
                    "setConfigServer",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            maybeScheduleRefresh();
                            if (!sEnabled || param.args == null || param.args.length == 0) {
                                return;
                            }
                            String host = (String) param.args[0];
                            if (host == null || host.trim().isEmpty() || isChinaEndpoint(host)) {
                                param.args[0] = GLOBAL_CONFIG_SERVER;
                                HookEntry.logI(
                                        "NiceGalleryHook: "
                                                + simpleName
                                                + ".setConfigServer rewritten "
                                                + host
                                                + " -> "
                                                + GLOBAL_CONFIG_SERVER);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook " + simpleName + ".setConfigServer failed", t);
        }

        try {
            XposedBridge.hookAllMethods(
                    cls,
                    "updateEndpoint",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            maybeScheduleRefresh();
                            if (param.args != null
                                    && param.args.length > 0
                                    && param.args[0] instanceof Context) {
                                Context ctx = (Context) param.args[0];
                                boolean changed =
                                        reconcileEndpointCache(
                                                ctx, cls, simpleName, "updateEndpoint");
                                if (changed) {
                                    ClassLoader targetCl = sTargetClassLoader;
                                    if (targetCl != null) {
                                        reconcileAllEndpointCaches(
                                                ctx, targetCl, "updateEndpoint_sync");
                                    } else {
                                        sLastAppliedEnabled = sEnabled;
                                        sLastAppliedCountryIso = sTargetCountryIso;
                                        saveLocalCache(ctx);
                                    }
                                }
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args != null
                                    && param.args.length > 0
                                    && param.args[0] instanceof Context) {
                                logActiveEndpointIfChanged(
                                        (Context) param.args[0], cls, simpleName);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook " + simpleName + ".updateEndpoint failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    cls,
                    "getServerTarget",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!sEnabled) {
                                return;
                            }
                            Object res = param.getResult();
                            if (!(res instanceof String)) {
                                return;
                            }
                            String orig = ((String) res).trim();
                            if (orig.isEmpty()) {
                                return;
                            }
                            String targetCountry = sTargetCountryIso;
                            String rewritten = rewriteEndpointCluster(orig, targetCountry);
                            if (!rewritten.equals(orig)) {
                                param.setResult(rewritten);
                            }
                            String prev = LAST_LOGGED_TARGET.put(simpleName, rewritten);
                            if (!rewritten.equals(prev)) {
                                HookEntry.logI(
                                        "NiceGalleryHook: "
                                                + simpleName
                                                + ".getServerTarget -> "
                                                + rewritten
                                                + " (orig="
                                                + orig
                                                + ", country="
                                                + targetCountry
                                                + ")");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook " + simpleName + ".getServerTarget failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    cls,
                    "saveSCSEndpoint",
                    Context.class,
                    String.class,
                    long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sEnabled || param.args == null || param.args.length < 2) {
                                return;
                            }
                            if (param.args[1] instanceof String) {
                                String orig = (String) param.args[1];
                                String rewritten =
                                        rewriteEndpointCluster(orig, sTargetCountryIso);
                                if (!rewritten.equals(orig)) {
                                    param.args[1] = rewritten;
                                    HookEntry.logI(
                                            "NiceGalleryHook: "
                                                    + simpleName
                                                    + ".saveSCSEndpoint rewritten "
                                                    + orig
                                                    + " -> "
                                                    + rewritten);
                                }
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length >= 2) {
                                String endpoint = String.valueOf(param.args[1]);
                                LAST_LOGGED_ACTIVE_ENDPOINT.put(simpleName, endpoint);
                                HookEntry.logI(
                                        "NiceGalleryHook: "
                                                + simpleName
                                                + ".saveSCSEndpoint -> "
                                                + endpoint
                                                + " (enabled="
                                                + sEnabled
                                                + ", country="
                                                + sTargetCountryIso
                                                + ")");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook " + simpleName + ".saveSCSEndpoint failed", t);
        }
    }

    private static void ensureInitialized(Application app) {
        if (app == null) {
            return;
        }
        Context ctx = app.getApplicationContext();
        if (ctx == null) {
            ctx = app;
        }
        sAppContext = ctx;

        boolean hasCache = loadLocalCache(ctx);
        if (!sConfigLoaded && !hasCache) {
            refreshConfigWithTimeout(ctx, INIT_SYNC_TIMEOUT_MS);
        }
        registerConfigObserverIfNeeded(ctx);
        refreshConfigAsync(ctx, "init");
    }

    private static void registerConfigObserverIfNeeded(Context ctx) {
        if (sObserverRegistered || ctx == null) {
            return;
        }
        synchronized (REFRESH_LOCK) {
            if (sObserverRegistered) {
                return;
            }
            try {
                Handler handler = new Handler(Looper.getMainLooper());
                ctx.getContentResolver()
                        .registerContentObserver(
                                CONFIG_URI,
                                true,
                                new ContentObserver(handler) {
                                    @Override
                                    public void onChange(boolean selfChange) {
                                        refreshConfigAsync(ctx, "observer");
                                    }
                                });
                sObserverRegistered = true;
            } catch (Throwable t) {
                HookEntry.logE("NiceGalleryHook: register ContentObserver failed", t);
            }
        }
    }

    private static void maybeScheduleRefresh() {
        Context ctx = sAppContext;
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!sConfigLoaded) {
            if (now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS) {
                refreshConfigAsync(ctx, "retry");
            }
            return;
        }
        if (now - sLastRefreshElapsedMs >= CONFIG_TTL_MS
                && now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS) {
            refreshConfigAsync(ctx, "ttl");
        }
    }

    private static void refreshConfigWithTimeout(Context ctx, long timeoutMs) {
        try {
            Future<?> future = CONFIG_EXECUTOR.submit(() -> refreshConfigBlocking(ctx, "init_sync"));
            future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            // Do not stall Application.onCreate if provider is cold or slow.
        }
    }

    private static void refreshConfigAsync(Context ctx, String reason) {
        if (ctx == null) {
            return;
        }
        CONFIG_EXECUTOR.execute(() -> refreshConfigBlocking(ctx, reason));
    }

    private static void refreshConfigBlocking(Context ctx, String reason) {
        if (ctx == null) {
            return;
        }
        sLastAttemptElapsedMs = SystemClock.elapsedRealtime();
        try {
            Bundle bundle =
                    ctx.getContentResolver().call(CONFIG_URI, CONFIG_METHOD_GET, null, null);
            if (bundle == null) {
                return;
            }
            boolean enabled = bundle.getBoolean(KEY_ENABLED, false);
            String country = normalizeCountryIso(bundle.getString(KEY_COUNTRY_ISO));
            boolean removeWatermark = bundle.getBoolean(KEY_REMOVE_VISIBLE_WATERMARK, false);

            boolean prevEnabled = sEnabled;
            String prevCountry = sTargetCountryIso;
            boolean prevRemoveWatermark = sRemoveVisibleWatermark;
            boolean changed =
                    !sConfigLoaded
                            || prevEnabled != enabled
                            || !prevCountry.equalsIgnoreCase(country)
                            || prevRemoveWatermark != removeWatermark;

            sEnabled = enabled;
            sTargetCountryIso = country;
            sRemoveVisibleWatermark = removeWatermark;
            sConfigLoaded = true;
            sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
            LOGGED_CONFIG_ERROR.set(false);

            if (changed) {
                LOGGED_COUNTRY_ISO.set(false);
                LOGGED_PROP_COUNTRY_ISO.set(false);
                LOGGED_WATERMARK_SKIPPED.set(false);
                LAST_LOGGED_TARGET.clear();
                sLoggedMccCountry = null;
                sLoggedNetCountry = null;
                saveLocalCache(ctx);
                HookEntry.logI(
                        "NiceGalleryHook: config synced ("
                                + reason
                                + ") enabled="
                                + enabled
                                + ", country="
                                + country
                                + ", removeVisibleWm="
                                + removeWatermark);
                ClassLoader cl = sTargetClassLoader;
                if (cl != null && !"init_sync".equals(reason)) {
                    reconcileAllEndpointCaches(ctx, cl, "config_change:" + reason);
                }
            }
        } catch (Throwable t) {
            if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("NiceGalleryHook: config sync failed (" + reason + ")", t);
            }
        }
    }

    private static boolean loadLocalCache(Context ctx) {
        File cacheFile = new File(ctx.getCacheDir(), CONFIG_CACHE_FILE);
        if (!cacheFile.isFile()) {
            return false;
        }
        Properties props = new Properties();
        try (FileInputStream fis = new FileInputStream(cacheFile)) {
            props.load(fis);
            String enabledVal = props.getProperty(CACHE_KEY_ENABLED);
            String countryVal = props.getProperty(CACHE_KEY_COUNTRY_ISO);
            if (enabledVal == null) {
                return false;
            }
            sEnabled = Boolean.parseBoolean(enabledVal);
            sTargetCountryIso = normalizeCountryIso(countryVal);
            String removeWmVal = props.getProperty(CACHE_KEY_REMOVE_VISIBLE_WATERMARK);
            sRemoveVisibleWatermark = Boolean.parseBoolean(removeWmVal);

            String lastAppliedEnabledVal = props.getProperty(CACHE_KEY_LAST_APPLIED_ENABLED);
            if (lastAppliedEnabledVal != null) {
                sLastAppliedEnabled = Boolean.parseBoolean(lastAppliedEnabledVal);
            }
            String lastAppliedCountryVal = props.getProperty(CACHE_KEY_LAST_APPLIED_COUNTRY);
            if (lastAppliedCountryVal != null && !lastAppliedCountryVal.trim().isEmpty()) {
                sLastAppliedCountryIso = normalizeCountryIso(lastAppliedCountryVal);
            }
            sConfigLoaded = true;
            return true;
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: loadLocalCache failed", t);
            return false;
        }
    }

    private static void saveLocalCache(Context ctx) {
        File cacheFile = new File(ctx.getCacheDir(), CONFIG_CACHE_FILE);
        Properties props = new Properties();
        props.setProperty(CACHE_KEY_ENABLED, String.valueOf(sEnabled));
        props.setProperty(CACHE_KEY_COUNTRY_ISO, sTargetCountryIso);
        props.setProperty(
                CACHE_KEY_REMOVE_VISIBLE_WATERMARK, String.valueOf(sRemoveVisibleWatermark));
        if (sLastAppliedEnabled != null) {
            props.setProperty(CACHE_KEY_LAST_APPLIED_ENABLED, String.valueOf(sLastAppliedEnabled));
        }
        if (sLastAppliedCountryIso != null) {
            props.setProperty(CACHE_KEY_LAST_APPLIED_COUNTRY, sLastAppliedCountryIso);
        }
        try (FileOutputStream fos = new FileOutputStream(cacheFile)) {
            props.store(fos, "UnlockAI NiceGallery config cache");
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: saveLocalCache failed", t);
        }
    }

    private static void reconcileAllEndpointCaches(Context ctx, ClassLoader cl, String reason) {
        if (ctx == null || cl == null || !sConfigLoaded) {
            return;
        }
        try {
            Class<?> scsCls = XposedHelpers.findClass(CLASS_SCS_CONFIG, cl);
            reconcileEndpointCache(ctx, scsCls, "SCSConfiguration", reason);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: reconcile SCSConfiguration failed (" + reason + ")", t);
        }

        try {
            Class<?> llmCls = XposedHelpers.findClass(CLASS_SCS_LLM_CONFIG, cl);
            reconcileEndpointCache(ctx, llmCls, "SCSLLMConfiguration", reason);
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: reconcile SCSLLMConfiguration failed (" + reason + ")", t);
        }

        sLastAppliedEnabled = sEnabled;
        sLastAppliedCountryIso = sTargetCountryIso;
        saveLocalCache(ctx);
    }

    private static boolean reconcileEndpointCache(
            Context ctx, Class<?> configCls, String simpleName, String reason) {
        try {
            if (ctx == null || !sConfigLoaded) {
                return false;
            }
            Object instance = XposedHelpers.callStaticMethod(configCls, "getInstance");
            if (instance == null) {
                return false;
            }
            Object cachedObj = XposedHelpers.callMethod(instance, "getLastSavedEndpoint", ctx);
            String cached = cachedObj instanceof String ? ((String) cachedObj).trim() : "";
            boolean enabled = sEnabled;
            String targetCountry = sTargetCountryIso;
            String lastCountry = sLastAppliedCountryIso;

            String resetReason = null;
            if (enabled) {
                String desiredCluster = clusterForCountry(targetCountry);
                if (!cached.isEmpty() && isChinaEndpoint(cached)) {
                    resetReason = "enabled_with_china_cache";
                } else if (!cached.isEmpty()
                        && !cached.toLowerCase(Locale.US).contains("-" + desiredCluster + ".")) {
                    resetReason = "cluster_mismatch_want_" + desiredCluster;
                } else if (lastCountry != null
                        && !lastCountry.equalsIgnoreCase(targetCountry)
                        && !cached.isEmpty()) {
                    resetReason = "region_changed_" + lastCountry + "_to_" + targetCountry;
                }
            } else {
                if (!cached.isEmpty() && !isChinaEndpoint(cached)) {
                    resetReason = "disabled_with_overseas_cache";
                }
            }

            if (resetReason != null) {
                XposedHelpers.callMethod(instance, "resetEndPointSharedPrefs", ctx);
                LAST_LOGGED_ACTIVE_ENDPOINT.remove(simpleName);
                HookEntry.logI(
                        "NiceGalleryHook: reset endpoint cache in "
                                + simpleName
                                + " (old="
                                + cached
                                + ", trigger="
                                + resetReason
                                + ", reason="
                                + reason
                                + ")");
                return true;
            }
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: reconcileEndpointCache failed for "
                            + simpleName
                            + " ("
                            + reason
                            + ")",
                    t);
        }
        return false;
    }

    private static void logActiveEndpointIfChanged(
            Context ctx, Class<?> configCls, String simpleName) {
        try {
            Object instance = XposedHelpers.callStaticMethod(configCls, "getInstance");
            if (instance == null) {
                return;
            }
            Object cachedObj = XposedHelpers.callMethod(instance, "getLastSavedEndpoint", ctx);
            String endpoint = cachedObj instanceof String ? ((String) cachedObj).trim() : "";
            if (endpoint.isEmpty()) {
                return;
            }
            String prev = LAST_LOGGED_ACTIVE_ENDPOINT.put(simpleName, endpoint);
            if (!endpoint.equals(prev)) {
                HookEntry.logI(
                        "NiceGalleryHook: active endpoint "
                                + simpleName
                                + " -> "
                                + endpoint
                                + " (enabled="
                                + sEnabled
                                + ", country="
                                + sTargetCountryIso
                                + ")");
            }
        } catch (Throwable ignored) {
        }
    }

    private static String normalizeCountryIso(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return DEFAULT_COUNTRY_ISO;
        }
        return raw.trim().toUpperCase(Locale.US);
    }

    private static boolean isChinaEndpoint(String endpoint) {
        if (endpoint == null) {
            return false;
        }
        String lower = endpoint.toLowerCase(Locale.US);
        return lower.contains("cnn1") || lower.contains(".com.cn");
    }

    private static String mccForCountry(String country) {
        if (country == null) {
            return "310";
        }
        switch (country.toUpperCase(Locale.US)) {
            case "GB":
                return "234";
            case "KR":
                return "450";
            case "JP":
                return "440";
            case "SG":
                return "525";
            case "HK":
                return "454";
            case "US":
            default:
                return "310";
        }
    }

    private static String clusterForCountry(String country) {
        if (country == null) {
            return "use2";
        }
        switch (country.toUpperCase(Locale.US)) {
            case "GB":
                return "euw1";
            case "KR":
            case "JP":
            case "SG":
            case "HK":
                return "apne2";
            case "US":
            default:
                return "use2";
        }
    }

    private static String rewriteEndpointCluster(String endpoint, String targetCountry) {
        if (endpoint == null || endpoint.trim().isEmpty()) {
            return endpoint;
        }
        String cluster = clusterForCountry(targetCountry);
        String replacement = "-" + cluster + ".bixbyllm.com";
        return BIXBYLLM_CLUSTER_PATTERN.matcher(endpoint.trim()).replaceFirst(replacement);
    }
}
