package com.lapp.unlockai;

import android.content.ContentProvider;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Experimental Weather Wallpaper hook for DressRoom (com.samsung.android.app.dressroom)
 * and SpriteWallpaper (com.samsung.android.wallpaper.live).
 *
 * Enables the Weather Wallpaper entry, templates, and non-AI real-time weather particle
 * effects without attempting AI image generation (CHC lacks com.samsung.android.aicore).
 *
 * Uses shared WeatherGoConfig and lazily resolves DressRoom obfuscated anchors ONLY when
 * the experimental Weather Wallpaper toggle is actually enabled.
 */
public final class WeatherWallpaperHook {
    private static final String CONFIG_CACHE_FILE =
            "unlockai_weathergo_wallpaper_config.properties";
    private static final String FLOATING_FEATURE_CLASS =
            "com.samsung.android.feature.SemFloatingFeature";
    private static final String WALLPAPER_STYLE_KEY =
            "SEC_FLOATING_FEATURE_LOCKSCREEN_CONFIG_WALLPAPER_STYLE";
    private static final String GENWEATHER_TOKEN = "GENWEATHER";

    private static final String DRESSROOM_PKG = "com.samsung.android.app.dressroom";
    private static final String CSC_FEATURE_CLASS =
            "com.samsung.android.feature.SemCscFeature";
    private static final String CSC_Z_PROJECT_KEY =
            "CscFeature_Common_SupportZProjectFunctionInGlobal";
    private static final String CLS_SETTINGS_MENU_PROVIDER =
            "com.samsung.android.app.dressroom.presentation.search.SettingsDynamicMenuProvider";
    private static final String CLS_ADVANCED_INTEL_ACTIVITY =
            "com.samsung.android.app.dressroom.presentation.landing.AdvancedIntelligenceActivity";
    private static final String FEATURE_WALLPAPER = "FEATURE_WALLPAPER";
    private static final String FEATURE_DOWNLOAD = "FEATURE_DOWNLOAD";
    private static final int FEATURE_AVAILABLE = 0;
    private static final long SCAN_RETRY_BACKOFF_MS = 15_000L;

    private static final Object DRESSROOM_HOOK_LOCK = new Object();
    private static final ThreadLocal<Integer> BYPASS_Z_PROJECT_DEPTH = new ThreadLocal<>();
    private static final AtomicBoolean DRESSROOM_HOOKS_INSTALLED = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_STYLE_OVERRIDE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FEATURE_WALLPAPER = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FEATURE_DOWNLOAD = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MODEL_CHECK_BYPASS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_GALAXY_AI_WEATHER = new AtomicBoolean(false);

    private static volatile String sCurrentPkg = "unknown";
    private static volatile XC_LoadPackage.LoadPackageParam sLoadPackageParam;
    private static volatile long sLastScanFailElapsedMs = 0L;

    private WeatherWallpaperHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        sLoadPackageParam = lpparam;
        sCurrentPkg = lpparam.packageName != null ? lpparam.packageName : "unknown";

        WeatherGoConfig.install(
                "WeatherWallpaperHook",
                CONFIG_CACHE_FILE,
                true,
                WeatherWallpaperHook::onConfigUpdated);

        hookFloatingFeature(lpparam.classLoader);
        if (DRESSROOM_PKG.equals(sCurrentPkg)) {
            hookGalaxyAiWeatherEntry(lpparam.classLoader);
        }
    }

    private static void onConfigUpdated(WeatherGoConfig.Snapshot snap) {
        if (snap != null && snap.isWallpaperActive()) {
            ensureDressRoomHooksInstalled();
        }
    }

    private static boolean isProbeActive(Context hintCtx) {
        WeatherGoConfig.Snapshot snap = WeatherGoConfig.getSnapshot(hintCtx);
        if (snap.isWallpaperActive()) {
            ensureDressRoomHooksInstalled();
            return true;
        }
        return false;
    }

    private static void ensureDressRoomHooksInstalled() {
        if (!DRESSROOM_PKG.equals(sCurrentPkg) || DRESSROOM_HOOKS_INSTALLED.get()) {
            return;
        }
        XC_LoadPackage.LoadPackageParam lpparam = sLoadPackageParam;
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        synchronized (DRESSROOM_HOOK_LOCK) {
            if (DRESSROOM_HOOKS_INSTALLED.get()) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            if (sLastScanFailElapsedMs != 0L
                    && (now - sLastScanFailElapsedMs) < SCAN_RETRY_BACKOFF_MS) {
                return;
            }
            DressRoomDexResolver.Anchors anchors = DressRoomDexResolver.resolve(lpparam);
            HookEntry.logI("WeatherWallpaperHook: DressRoom anchors " + anchors.summary());
            if (anchors.scanFailed) {
                sLastScanFailElapsedMs = SystemClock.elapsedRealtime();
                return;
            }
            if (anchors.hasFeatureCheck()) {
                hookDressRoomFeatureCheck(
                        lpparam.classLoader,
                        anchors.featureCheckClass,
                        anchors.featureCheckMethod);
            } else {
                HookEntry.logI(
                        "WeatherWallpaperHook: DressRoom feature check anchor missing, skipping");
            }
            if (anchors.hasModelCheck()) {
                hookDressRoomModelCheck(
                        lpparam.classLoader,
                        anchors.modelCheckClass,
                        anchors.modelCheckMethod);
            } else {
                HookEntry.logI(
                        "WeatherWallpaperHook: DressRoom model check anchor missing, skipping");
            }
            // Mark installed ONLY after DEX resolution and both hooks are in place so
            // concurrent callers wait inside DRESSROOM_HOOK_LOCK rather than bypassing.
            DRESSROOM_HOOKS_INSTALLED.set(true);
        }
    }

    private static void hookFloatingFeature(ClassLoader cl) {
        try {
            Class<?> ffCls = XposedHelpers.findClass(FLOATING_FEATURE_CLASS, cl);
            XposedBridge.hookAllMethods(
                    ffCls,
                    "getString",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args == null
                                    || param.args.length == 0
                                    || !WALLPAPER_STYLE_KEY.equals(param.args[0])) {
                                return;
                            }
                            if (!isProbeActive(null)) {
                                return;
                            }
                            Object res = param.getResult();
                            String orig = (res instanceof String) ? (String) res : "";
                            if (!orig.contains(GENWEATHER_TOKEN)) {
                                String updated = orig.isEmpty()
                                        ? GENWEATHER_TOKEN
                                        : (orig + "," + GENWEATHER_TOKEN);
                                param.setResult(updated);
                                if (LOGGED_STYLE_OVERRIDE.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherWallpaperHook: WALLPAPER_STYLE overridden ("
                                                    + orig
                                                    + " -> "
                                                    + updated
                                                    + ") in "
                                                    + sCurrentPkg);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherWallpaperHook: hookFloatingFeature failed", t);
        }
    }

    private static void hookGalaxyAiWeatherEntry(ClassLoader cl) {
        try {
            Class<?> cscCls = XposedHelpers.findClass(CSC_FEATURE_CLASS, cl);
            XposedBridge.hookAllMethods(cscCls, "getBoolean", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null
                            && param.args.length > 0
                            && CSC_Z_PROJECT_KEY.equals(param.args[0])
                            && BYPASS_Z_PROJECT_DEPTH.get() != null
                            && isProbeActive(null)) {
                        param.setResult(Boolean.FALSE);
                        if (LOGGED_GALAXY_AI_WEATHER.compareAndSet(false, true)) {
                            HookEntry.logI(
                                    "WeatherWallpaperHook: bypassed ZProject gate for Galaxy AI Weather Wallpaper");
                        }
                    }
                }
            });
        } catch (Throwable t) {
            HookEntry.logE("WeatherWallpaperHook: hook SemCscFeature failed", t);
            return;
        }
        XC_MethodHook scopeHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Integer depth = BYPASS_Z_PROJECT_DEPTH.get();
                BYPASS_Z_PROJECT_DEPTH.set(depth == null ? 1 : depth + 1);
                Context ctx = param.thisObject instanceof ContentProvider
                        ? ((ContentProvider) param.thisObject).getContext()
                        : (param.thisObject instanceof Context ? (Context) param.thisObject : null);
                isProbeActive(ctx);
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Integer depth = BYPASS_Z_PROJECT_DEPTH.get();
                if (depth == null || depth <= 1) {
                    BYPASS_Z_PROJECT_DEPTH.remove();
                } else {
                    BYPASS_Z_PROJECT_DEPTH.set(depth - 1);
                }
            }
        };
        hookScopeMethod(cl, CLS_SETTINGS_MENU_PROVIDER, "onCreateData", scopeHook);
        hookScopeMethod(cl, CLS_SETTINGS_MENU_PROVIDER, "call", scopeHook,
                String.class, String.class, String.class, Bundle.class);
        hookScopeMethod(cl, CLS_ADVANCED_INTEL_ACTIVITY, "onCreate", scopeHook, Bundle.class);
    }

    private static void hookScopeMethod(
            ClassLoader cl, String className, String methodName,
            XC_MethodHook hook, Class<?>... paramTypes) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(className, cl);
            if (cls == null) {
                return;
            }
            Method target = cls.getDeclaredMethod(methodName, paramTypes);
            try {
                XposedBridge.deoptimizeMethod(target);
            } catch (Throwable ignored) {
            }
            XposedBridge.hookMethod(target, hook);
        } catch (Throwable t) {
            HookEntry.logE("WeatherWallpaperHook: hook " + className + "." + methodName + " failed", t);
        }
    }

    private static void hookDressRoomFeatureCheck(
            ClassLoader cl, String className, String methodName) {
        try {
            Class<?> featureCls = XposedHelpers.findClassIfExists(className, cl);
            if (featureCls == null) {
                return;
            }
            Method target = featureCls.getDeclaredMethod(
                    methodName, Context.class, String.class);
            if (target.getReturnType() != int.class) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    featureCls,
                    methodName,
                    Context.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null
                                    || param.args.length < 2
                                    || !(param.args[1] instanceof String)) {
                                return;
                            }
                            String feature = (String) param.args[1];
                            boolean isWallpaper = FEATURE_WALLPAPER.equals(feature);
                            boolean isDownload = FEATURE_DOWNLOAD.equals(feature);
                            if (!isWallpaper && !isDownload) {
                                return;
                            }
                            Context hintCtx = (param.args[0] instanceof Context)
                                    ? (Context) param.args[0]
                                    : null;
                            if (!isProbeActive(hintCtx)) {
                                return;
                            }
                            param.setResult(FEATURE_AVAILABLE);
                            AtomicBoolean flag = isWallpaper
                                    ? LOGGED_FEATURE_WALLPAPER
                                    : LOGGED_FEATURE_DOWNLOAD;
                            if (flag.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "WeatherWallpaperHook: "
                                                + className
                                                + "."
                                                + methodName
                                                + "("
                                                + feature
                                                + ") -> 0 in "
                                                + sCurrentPkg);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherWallpaperHook: hookDressRoomFeatureCheck failed", t);
        }
    }

    private static void hookDressRoomModelCheck(
            ClassLoader cl, String className, String methodName) {
        try {
            Class<?> ctrlCls = XposedHelpers.findClassIfExists(className, cl);
            if (ctrlCls == null) {
                return;
            }
            Method target = ctrlCls.getDeclaredMethod(
                    methodName, Context.class, Consumer.class);
            if (target.getReturnType() != void.class) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    ctrlCls,
                    methodName,
                    Context.class,
                    Consumer.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Context hintCtx = (param.args != null
                                    && param.args.length >= 1
                                    && param.args[0] instanceof Context)
                                    ? (Context) param.args[0]
                                    : null;
                            if (!isProbeActive(hintCtx)) {
                                return;
                            }
                            if (param.args != null
                                    && param.args.length >= 2
                                    && param.args[1] instanceof Consumer) {
                                @SuppressWarnings("unchecked")
                                final Consumer<Boolean> consumer =
                                        (Consumer<Boolean>) param.args[1];
                                new Handler(Looper.getMainLooper()).post(() -> {
                                    try {
                                        consumer.accept(Boolean.TRUE);
                                    } catch (Throwable t) {
                                        HookEntry.logE(
                                                "WeatherWallpaperHook: consumer.accept(true) failed",
                                                t);
                                    }
                                });
                                param.setResult(null);
                                if (LOGGED_MODEL_CHECK_BYPASS.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "WeatherWallpaperHook: "
                                                    + className
                                                    + "."
                                                    + methodName
                                                    + "(visionlvm) -> true in "
                                                    + sCurrentPkg);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("WeatherWallpaperHook: hookDressRoomModelCheck failed", t);
        }
    }
}
