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
import java.util.function.Consumer;

/**
 * Experimental Weather Wallpaper hook for DressRoom (com.samsung.android.app.dressroom)
 * and SpriteWallpaper (com.samsung.android.wallpaper.live).
 * Enables the Weather Wallpaper entry, templates, and non-AI real-time weather particle
 * effects without attempting AI image generation (CHC lacks com.samsung.android.aicore).
 */
public final class WeatherWallpaperHook {
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/weathergo");
    private static final String CONFIG_METHOD_GET = "get_weathergo_config";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_WALLPAPER_PROBE = "weathergo_wallpaper_probe";

    private static final String FLOATING_FEATURE_CLASS =
            "com.samsung.android.feature.SemFloatingFeature";
    private static final String WALLPAPER_STYLE_KEY =
            "SEC_FLOATING_FEATURE_LOCKSCREEN_CONFIG_WALLPAPER_STYLE";
    private static final String GENWEATHER_TOKEN = "GENWEATHER";

    private static final String DRESSROOM_PKG = "com.samsung.android.app.dressroom";
    private static final String FEATURE_WALLPAPER = "FEATURE_WALLPAPER";
    private static final String FEATURE_DOWNLOAD = "FEATURE_DOWNLOAD";
    private static final int FEATURE_AVAILABLE = 0;

    private static final String CONFIG_CACHE_FILE =
            "unlockai_weathergo_wallpaper_config.properties";
    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();

    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_STYLE_OVERRIDE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FEATURE_WALLPAPER = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FEATURE_DOWNLOAD = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_MODEL_CHECK_BYPASS = new AtomicBoolean(false);

    private static volatile String sCurrentPkg = "unknown";
    private static volatile Context sAppContext;
    private static volatile boolean sEnabled = false;
    private static volatile boolean sWallpaperProbe = false;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    private WeatherWallpaperHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        sCurrentPkg = lpparam.packageName != null ? lpparam.packageName : "unknown";
        hookApplicationLifecycle();
        hookFloatingFeature(lpparam.classLoader);
        if (DRESSROOM_PKG.equals(sCurrentPkg)) {
            DressRoomDexResolver.Anchors anchors = DressRoomDexResolver.resolve(lpparam);
            HookEntry.logI("WeatherWallpaperHook: DressRoom anchors " + anchors.summary());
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
        }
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
            HookEntry.logE("WeatherWallpaperHook: hook Application.onCreate failed", t);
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
                            if (!isProbeActive()) {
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
            HookEntry.logE(
                    "WeatherWallpaperHook: hookDressRoomFeatureCheck failed",
                    t);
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
                HookEntry.logE("WeatherWallpaperHook: registerConfigObserver failed", t);
            }
        }
    }

    private static boolean isProbeActive() {
        return isProbeActive(null);
    }

    private static boolean isProbeActive(Context hintCtx) {
        ensureConfigFresh(hintCtx);
        return sConfigLoaded && sEnabled && sWallpaperProbe;
    }

    private static void ensureConfigFresh(Context hintCtx) {
        if (sAppContext == null && hintCtx != null) {
            ensureInitialized(hintCtx);
        }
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
                boolean wallpaperProbe = res.getBoolean(KEY_WALLPAPER_PROBE, false);
                sEnabled = enabled;
                sWallpaperProbe = wallpaperProbe;
                sConfigLoaded = true;
                sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
                LOGGED_CONFIG_ERROR.set(false);
                saveDiskCacheQuietly(ctx, enabled, wallpaperProbe);
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE("WeatherWallpaperHook: refreshConfigSync failed", t);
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
                String probeVal = p.getProperty(KEY_WALLPAPER_PROBE);
                if (enabledVal == null || probeVal == null) {
                    return;
                }
                sEnabled = Boolean.parseBoolean(enabledVal);
                sWallpaperProbe = Boolean.parseBoolean(probeVal);
                sConfigLoaded = true;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void saveDiskCacheQuietly(
            Context ctx, boolean enabled, boolean wallpaperProbe) {
        File file = resolveConfigCacheFile(ctx);
        if (file == null) {
            return;
        }
        try {
            Properties p = new Properties();
            p.setProperty(KEY_ENABLED, Boolean.toString(enabled));
            p.setProperty(KEY_WALLPAPER_PROBE, Boolean.toString(wallpaperProbe));
            try (FileOutputStream fos = new FileOutputStream(file)) {
                p.store(fos, "UnlockAI WeatherWallpaper config cache");
            }
        } catch (Throwable ignored) {
        }
    }
}
