package com.lapp.unlockai;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Executable;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Samsung Creative Studio (com.samsung.android.app.sketchbook) global styles & multi-modal hook.
 *
 * SketchBook (targetSdk=36) lacks QUERY_ALL_PACKAGES so it cannot directly query UnlockAI's
 * ContentProvider. Instead it queries Visual Cloud Core via {@link NiceGalleryLink#querySketchbookState},
 * which holds QUERY_ALL_PACKAGES, reads UnlockAI's live switches, syncs its own style mode, and
 * confirms its LSPosed scope in one round trip.
 *
 * Deliberately preserves Samsung Account country policy, privacy terms URI, and FTU dialog checks.
 */
public final class SketchbookHook {
    private static final String TARGET_PACKAGE = "com.samsung.android.app.sketchbook";

    private static final String CONFIG_CACHE_FILE = "unlockai_sketchbook_config.properties";
    private static final String CACHE_KEY_GLOBAL_STYLES = "global_styles";
    private static final String CACHE_KEY_REMOVE_VISIBLE_WATERMARK = "remove_visible_watermark";

    private static final String CLASS_AI_DRAWING_RUNE =
            "com.samsung.android.app.sketchbook.common.rune.AiDrawingRune";
    private static final String CLASS_STYLE_CONTAINER =
            "com.samsung.android.app.sketchbook.model.styleinfo.stylecontainer.StyleContainer";
    private static final String CLASS_IMAGE_STYLE_CONTAINER =
            "com.samsung.android.app.sketchbook.model.styleinfo.stylecontainer.ImageStyleContainer";
    private static final String CLASS_STICKER_STYLE_CONTAINER =
            "com.samsung.android.app.sketchbook.model.styleinfo.stylecontainer.StickerStyleContainer";
    private static final String CLASS_STYLE_REPOSITORY =
            "com.samsung.android.app.sketchbook.model.styleinfo.repository.StyleRepository";
    private static final String CLASS_ENCRYPTED_STYLE_PROVIDER =
            "com.samsung.android.app.sketchbook.model.styleinfo.stylecontainer.EncryptedStyleListProvider";
    private static final String CLASS_EXECUTOR_DATA_VO =
            "com.samsung.android.app.sketchbook.executor.data.ExecutorDataVO";
    private static final String CLASS_SCS_INPUT_CONSTANTS =
            "com.samsung.android.app.sketchbook.executor.pipeline.inputdata.ScsInputConstants";
    private static final String CLASS_HOMECARD_TEMPLATE_SEED =
            "com.samsung.android.app.sketchbook.template.seed.homecard.HomeCardTemplateSeed";
    private static final String CLASS_MULTIMODAL_INPUT_STEP =
            "com.samsung.android.app.sketchbook.executor.pipeline.inputdata.MakeInputForMultiModalViaNanoBananaScsStep";
    private static final String CLASS_WATERMARK_UTILS =
            "com.samsung.android.app.sketchbook.common.utils.watermark.WatermarkUtils";
    private static final String CLASS_WATERMARK_OVERLAY_UTILS =
            "com.samsung.android.app.sketchbook.common.utils.watermark.WatermarkOverlayUtils";

    private static final Set<String> ALLOWED_CHINA_GATE_CALLERS =
            Collections.unmodifiableSet(
                    new HashSet<>(
                            Arrays.asList(
                                    CLASS_IMAGE_STYLE_CONTAINER + "#<init>",
                                    CLASS_STICKER_STYLE_CONTAINER + "#<init>",
                                    CLASS_EXECUTOR_DATA_VO + "#needNanoBanana2",
                                    CLASS_SCS_INPUT_CONSTANTS + "#getMAX_INPUT_IMAGE_LONG_EDGE",
                                    CLASS_HOMECARD_TEMPLATE_SEED + "#getTemplates")));

    private static final long INIT_SYNC_TIMEOUT_MS = 350L;
    private static final long STYLE_ANSWER_TIMEOUT_MS = 2_500L;
    private static final long RESTART_DELAY_MS = 300L;
    private static final long RESTART_AFTER_CLOSE_MS = 5_000L;
    private static final long CONFIG_TTL_MS = 15_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();
    private static final Object SYNC_FUTURE_LOCK = new Object();
    private static final Object CACHE_IO_LOCK = new Object();

    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_FILTERED_DYNAMIC = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_HOMECARD_VERSION = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_WATERMARK_SKIPPED = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_OVERLAY_HIDDEN = new AtomicBoolean(false);
    private static final Set<String> LOGGED_CHINA_BYPASS = ConcurrentHashMap.newKeySet();
    private static final Set<String> LOGGED_STYLE_MAP = ConcurrentHashMap.newKeySet();

    private static volatile Context sAppContext;
    private static volatile boolean sGlobalStyles = false;
    private static volatile boolean sRemoveVisibleWatermark = false;
    private static volatile Boolean sCloudCoreConfirmed = null;
    private static volatile Boolean sStylesOpen = null;
    private static volatile Future<?> sActiveSyncFuture = null;
    /** Used on the main thread only. */
    private static int sOpenActivities = 0;

    private static volatile boolean sConfigLoaded = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    private SketchbookHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null
                || lpparam.classLoader == null
                || !TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        hookApplicationLifecycle(cl);
        hookChinaGate(cl);
        hookStyleDatabaseRefresh(cl);
        hookChinaDynamicStylesFilter(cl);
        hookHomeCardSeedVersion(cl);
        hookNanoBananaStyleFallback(cl);
        hookVisibleWatermark(cl);
        HookEntry.logI("SketchbookHook: installed");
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
                    });
        } catch (Throwable t) {
            HookEntry.logE("SketchbookHook: hook Application.onCreate failed", t);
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
        watchActivities(app);

        loadLocalCache(ctx);
        Future<?> sync = startSync(ctx, "init_sync");
        if (sync != null) {
            try {
                sync.get(INIT_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
                // Do not stall Application.onCreate if Visual Cloud Core is cold or slow.
            }
        }
    }

    private static void watchActivities(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle state) {
                sOpenActivities++;
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                if (sOpenActivities > 0) {
                    sOpenActivities--;
                }
                if (sOpenActivities == 0 && isOutdated()) {
                    restartIfOutdated(RESTART_AFTER_CLOSE_MS);
                }
            }

            @Override
            public void onActivityStarted(Activity activity) {
            }

            @Override
            public void onActivityResumed(Activity activity) {
                maybeScheduleRefresh();
            }

            @Override
            public void onActivityPaused(Activity activity) {
            }

            @Override
            public void onActivityStopped(Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(Activity activity, Bundle state) {
            }
        });
    }

    private static void restartIfOutdated(long delayMs) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (sOpenActivities == 0 && isOutdated()) {
                HookEntry.logI("SketchbookHook: switches changed, ending idle SketchBook");
                Process.killProcess(Process.myPid());
            }
        }, delayMs);
    }

    private static boolean isOutdated() {
        Boolean open = sStylesOpen;
        if (open == null) {
            return false;
        }
        boolean desiredOpen = Boolean.TRUE.equals(sCloudCoreConfirmed) && sGlobalStyles;
        return open.booleanValue() != desiredOpen;
    }

    private static void maybeScheduleRefresh() {
        Context ctx = sAppContext;
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (sCloudCoreConfirmed == null || !sConfigLoaded) {
            if (now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS) {
                startSync(ctx, "retry");
            }
            return;
        }
        if (now - sLastRefreshElapsedMs >= CONFIG_TTL_MS
                && now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS) {
            startSync(ctx, "ttl");
        }
    }

    private static Future<?> startSync(Context ctx, String reason) {
        if (ctx == null) {
            return null;
        }
        synchronized (SYNC_FUTURE_LOCK) {
            Future<?> existing = sActiveSyncFuture;
            if (existing != null && !existing.isDone()) {
                return existing;
            }
            Future<?> next = CONFIG_EXECUTOR.submit(() -> syncBlocking(ctx, reason));
            sActiveSyncFuture = next;
            return next;
        }
    }

    private static void syncBlocking(Context ctx, String reason) {
        if (ctx == null) {
            return;
        }
        sLastAttemptElapsedMs = SystemClock.elapsedRealtime();
        try {
            String state = NiceGalleryLink.querySketchbookState(ctx);
            if (state != null) {
                boolean globalStyles = state.contains("g1");
                boolean removeWm = state.contains("w1");
                boolean prevGlobal = sGlobalStyles;
                boolean prevWm = sRemoveVisibleWatermark;
                boolean changed =
                        !sConfigLoaded
                                || !Boolean.TRUE.equals(sCloudCoreConfirmed)
                                || prevGlobal != globalStyles
                                || prevWm != removeWm;

                sGlobalStyles = globalStyles;
                sRemoveVisibleWatermark = removeWm;
                sCloudCoreConfirmed = true;
                sConfigLoaded = true;
                sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
                LOGGED_CONFIG_ERROR.set(false);

                if (changed) {
                    if (prevWm != removeWm) {
                        LOGGED_WATERMARK_SKIPPED.set(false);
                        LOGGED_OVERLAY_HIDDEN.set(false);
                    }
                    saveLocalCache(ctx);
                    HookEntry.logI(
                            "SketchbookHook: synced via VisualCloudCore ("
                                    + reason
                                    + ") globalStyles="
                                    + globalStyles
                                    + ", removeVisibleWm="
                                    + removeWm);
                }
                if (isOutdated()) {
                    restartIfOutdated(RESTART_DELAY_MS);
                }
            } else {
                sCloudCoreConfirmed = false;
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logI(
                            "SketchbookHook: Visual Cloud Core did not answer ("
                                    + reason
                                    + "), keeping stock China styles. Check its LSPosed scope");
                }
            }
        } catch (Throwable t) {
            sCloudCoreConfirmed = false;
            if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("SketchbookHook: config sync failed (" + reason + ")", t);
            }
        }
    }

    private static boolean loadLocalCache(Context ctx) {
        synchronized (CACHE_IO_LOCK) {
            File cacheFile = new File(ctx.getCacheDir(), CONFIG_CACHE_FILE);
            if (!cacheFile.isFile()) {
                return false;
            }
            Properties props = new Properties();
            try (FileInputStream fis = new FileInputStream(cacheFile)) {
                props.load(fis);
                String val = props.getProperty(CACHE_KEY_GLOBAL_STYLES);
                if (val == null) {
                    return false;
                }
                sGlobalStyles = Boolean.parseBoolean(val);
                sRemoveVisibleWatermark =
                        Boolean.parseBoolean(props.getProperty(CACHE_KEY_REMOVE_VISIBLE_WATERMARK));
                sConfigLoaded = true;
                return true;
            } catch (Throwable t) {
                HookEntry.logE("SketchbookHook: loadLocalCache failed", t);
                return false;
            }
        }
    }

    private static void saveLocalCache(Context ctx) {
        synchronized (CACHE_IO_LOCK) {
            File cacheDir = ctx.getCacheDir();
            File cacheFile = new File(cacheDir, CONFIG_CACHE_FILE);
            File tmp = new File(cacheDir, CONFIG_CACHE_FILE + ".tmp." + Process.myPid());
            Properties props = new Properties();
            props.setProperty(CACHE_KEY_GLOBAL_STYLES, String.valueOf(sGlobalStyles));
            props.setProperty(
                    CACHE_KEY_REMOVE_VISIBLE_WATERMARK, String.valueOf(sRemoveVisibleWatermark));
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                props.store(fos, "UnlockAI SketchBook config cache");
            } catch (Throwable t) {
                tmp.delete();
                HookEntry.logE("SketchbookHook: saveLocalCache failed", t);
                return;
            }
            if (!tmp.renameTo(cacheFile)) {
                tmp.delete();
            }
        }
    }

    private static boolean stylesOpen() {
        Boolean open = sStylesOpen;
        if (open != null) {
            return open;
        }
        Context ctx = sAppContext;
        if (sCloudCoreConfirmed == null && ctx != null) {
            Future<?> sync = startSync(ctx, "styles_open");
            if (sync != null && Looper.myLooper() != Looper.getMainLooper()) {
                try {
                    sync.get(STYLE_ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception ignored) {
                    // Timeout counts as unconfirmed.
                }
            }
        }
        synchronized (REFRESH_LOCK) {
            if (sStylesOpen == null) {
                boolean confirmed = Boolean.TRUE.equals(sCloudCoreConfirmed);
                boolean result = confirmed && sGlobalStyles;
                sStylesOpen = result;
                HookEntry.logI(
                        "SketchbookHook: process styles="
                                + (result ? "global" : "stock")
                                + " (confirmed="
                                + confirmed
                                + ", globalStyles="
                                + sGlobalStyles
                                + ")");
            }
            return sStylesOpen;
        }
    }

    private static void hookChinaGate(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_AI_DRAWING_RUNE,
                    cl,
                    "getSUPPORT_AI_DRAWING_CHINA",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            maybeScheduleRefresh();
                            if (!stylesOpen()) {
                                return;
                            }
                            String caller = nearestCaller(ALLOWED_CHINA_GATE_CALLERS);
                            if (caller != null) {
                                param.setResult(false);
                                if (LOGGED_CHINA_BYPASS.add(caller)) {
                                    HookEntry.logI(
                                            "SketchbookHook: China gate bypassed for " + caller);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SketchbookHook: hook getSUPPORT_AI_DRAWING_CHINA failed", t);
            return;
        }

        deoptimizeCallers(cl);
    }

    private static void deoptimizeCallers(ClassLoader cl) {
        int done = 0;
        Executable[] targets = resolveDeoptimizeTargets(cl);
        for (Executable exe : targets) {
            if (exe == null) {
                continue;
            }
            try {
                XposedBridge.deoptimizeMethod(exe);
                done++;
            } catch (NoSuchMethodError e) {
                HookEntry.logE("SketchbookHook: this Xposed framework cannot deoptimize", e);
                return;
            } catch (Throwable t) {
                HookEntry.logE(
                        "SketchbookHook: deoptimize failed for "
                                + exe.getDeclaringClass().getName()
                                + "#"
                                + exe.getName(),
                        t);
            }
        }
        HookEntry.logI(
                "SketchbookHook: China gate hooked, deoptimized callers "
                        + done
                        + "/"
                        + targets.length);
    }

    private static Executable[] resolveDeoptimizeTargets(ClassLoader cl) {
        List<Executable> list = new ArrayList<>();
        try {
            Class<?> styleRepoCls = XposedHelpers.findClass(CLASS_STYLE_REPOSITORY, cl);
            addConstructor(list, cl, CLASS_IMAGE_STYLE_CONTAINER, Context.class, styleRepoCls);
            addConstructor(list, cl, CLASS_STICKER_STYLE_CONTAINER, Context.class, styleRepoCls);
        } catch (Throwable t) {
            HookEntry.logE("SketchbookHook: resolve StyleRepository failed", t);
        }
        addMethod(list, cl, CLASS_EXECUTOR_DATA_VO, "needNanoBanana2");
        addMethod(list, cl, CLASS_SCS_INPUT_CONSTANTS, "getMAX_INPUT_IMAGE_LONG_EDGE");
        addMethod(list, cl, CLASS_HOMECARD_TEMPLATE_SEED, "getTemplates", Context.class);
        return list.toArray(new Executable[0]);
    }

    private static void addConstructor(
            List<Executable> out, ClassLoader cl, String className, Class<?>... params) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, cl);
            out.add(cls.getDeclaredConstructor(params));
        } catch (Throwable t) {
            HookEntry.logE("SketchbookHook: resolve constructor failed for " + className, t);
        }
    }

    private static void addMethod(
            List<Executable> out,
            ClassLoader cl,
            String className,
            String methodName,
            Class<?>... params) {
        try {
            Class<?> cls = XposedHelpers.findClass(className, cl);
            out.add(cls.getDeclaredMethod(methodName, params));
        } catch (Throwable t) {
            HookEntry.logE(
                    "SketchbookHook: resolve method failed for " + className + "#" + methodName, t);
        }
    }

    private static String nearestCaller(Set<String> knownCallers) {
        return StackWalker.getInstance()
                .walk(
                        frames ->
                                frames.map(f -> f.getClassName() + "#" + f.getMethodName())
                                        .filter(knownCallers::contains)
                                        .findFirst()
                                        .orElse(null));
    }

    private static void hookStyleDatabaseRefresh(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_STYLE_CONTAINER,
                    cl,
                    "loadStylesFromDatabase",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getThrowable() != null || param.thisObject == null) {
                                return;
                            }
                            Object container = param.thisObject;
                            String clsName = container.getClass().getName();
                            boolean isImage = CLASS_IMAGE_STYLE_CONTAINER.equals(clsName);
                            boolean isSticker = CLASS_STICKER_STYLE_CONTAINER.equals(clsName);
                            if (!isImage && !isSticker) {
                                // Explicitly skip MyStyleContainer so user custom styles stay untouched.
                                return;
                            }
                            try {
                                boolean global = stylesOpen();
                                Object loadedObj = XposedHelpers.callMethod(container, "get_styleList");
                                Object defaultsObj =
                                        XposedHelpers.callMethod(container, "getDefaultLocalStyleList");
                                if (!(defaultsObj instanceof List<?>)) {
                                    return;
                                }
                                List<?> defaults = (List<?>) defaultsObj;
                                if (defaults.isEmpty()) {
                                    return;
                                }
                                Set<String> loadedNames =
                                        loadedObj instanceof List<?>
                                                ? extractStyleNames((List<?>) loadedObj)
                                                : Collections.emptySet();
                                Set<String> defaultNames = extractStyleNames(defaults);
                                boolean needsRefresh;
                                if (isImage) {
                                    boolean hasBd = false;
                                    for (String name : loadedNames) {
                                        if (name.startsWith("bd_")) {
                                            hasBd = true;
                                            break;
                                        }
                                    }
                                    if (global) {
                                        needsRefresh =
                                                loadedNames.isEmpty()
                                                        || hasBd
                                                        || !loadedNames.contains("art_nouveau");
                                    } else {
                                        needsRefresh =
                                                loadedNames.isEmpty()
                                                        || (!hasBd
                                                                && (loadedNames.contains("art_nouveau")
                                                                        || loadedNames.contains(
                                                                                "webtoon")));
                                    }
                                } else {
                                    if (global) {
                                        needsRefresh = !loadedNames.containsAll(defaultNames);
                                    } else {
                                        needsRefresh =
                                                loadedNames.isEmpty()
                                                        || loadedNames.contains("ukiyo_e")
                                                        || loadedNames.contains("polygon")
                                                        || loadedNames.contains("anime")
                                                        || loadedNames.contains("pixel_art")
                                                        || loadedNames.contains("vivid");
                                    }
                                }
                                if (needsRefresh) {
                                    XposedHelpers.callMethod(container, "set_styleList", defaults);
                                    XposedHelpers.callMethod(
                                            container, "saveStylesToDatabase", defaults);
                                    HookEntry.logI(
                                            "SketchbookHook: refreshed "
                                                    + container.getClass().getSimpleName()
                                                    + " DB ("
                                                    + (global ? "global" : "stock")
                                                    + ", count="
                                                    + defaults.size()
                                                    + ")");
                                }
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "SketchbookHook: refresh style DB failed for " + clsName, t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SketchbookHook: hook StyleContainer.loadStylesFromDatabase failed", t);
        }
    }

    private static Set<String> extractStyleNames(List<?> styles) {
        Set<String> names = new HashSet<>();
        for (Object style : styles) {
            if (style == null) {
                continue;
            }
            try {
                Object val = XposedHelpers.callMethod(style, "getStyleNameForScs");
                if (val instanceof String) {
                    String s = ((String) val).trim().toLowerCase(Locale.US);
                    if (!s.isEmpty()) {
                        names.add(s);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return names;
    }

    private static void hookChinaDynamicStylesFilter(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_ENCRYPTED_STYLE_PROVIDER,
                    cl,
                    "parseEncryptedJsonStringFromDataFolder",
                    Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getThrowable() != null || !stylesOpen()) {
                                return;
                            }
                            Object result = param.getResult();
                            if (!(result instanceof List<?>)) {
                                return;
                            }
                            List<?> raw = (List<?>) result;
                            List<Object> filtered = new ArrayList<>(raw.size());
                            int removed = 0;
                            for (Object dto : raw) {
                                if (dto == null) {
                                    continue;
                                }
                                boolean isChina = false;
                                try {
                                    Object val = XposedHelpers.callMethod(dto, "getStyleNameForScs");
                                    if (val instanceof String) {
                                        isChina = ((String) val)
                                                .trim()
                                                .toLowerCase(Locale.US)
                                                .startsWith("bd_");
                                    }
                                } catch (Throwable ignored) {
                                }
                                if (isChina) {
                                    removed++;
                                } else {
                                    filtered.add(dto);
                                }
                            }
                            if (removed > 0) {
                                param.setResult(filtered);
                                if (LOGGED_FILTERED_DYNAMIC.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "SketchbookHook: filtered "
                                                    + removed
                                                    + " China dynamic image styles");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "SketchbookHook: hook EncryptedStyleListProvider failed", t);
        }
    }

    private static void hookHomeCardSeedVersion(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_HOMECARD_TEMPLATE_SEED,
                    cl,
                    "getVersion",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getThrowable() != null || !stylesOpen()) {
                                return;
                            }
                            Object result = param.getResult();
                            if (result instanceof Double) {
                                double v = (Double) result;
                                double bumped = v + 100.0;
                                param.setResult(bumped);
                                if (LOGGED_HOMECARD_VERSION.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "SketchbookHook: bumped HomeCardTemplateSeed version "
                                                    + v
                                                    + " -> "
                                                    + bumped);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SketchbookHook: hook HomeCardTemplateSeed.getVersion failed", t);
        }
    }

    private static void hookNanoBananaStyleFallback(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_MULTIMODAL_INPUT_STEP,
                    cl,
                    "getStyleName",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getThrowable() != null || !stylesOpen()) {
                                return;
                            }
                            Object result = param.getResult();
                            if (!(result instanceof String)) {
                                return;
                            }
                            String raw = ((String) result).trim();
                            String lower = raw.toLowerCase(Locale.US);
                            if (!lower.startsWith("bd_")) {
                                return;
                            }
                            String mapped = mapChinaStyleToGlobal(lower);
                            param.setResult(mapped);
                            String key = raw + "->" + mapped;
                            if (LOGGED_STYLE_MAP.add(key)) {
                                HookEntry.logI(
                                        "SketchbookHook: mapped China style "
                                                + raw
                                                + " -> "
                                                + mapped);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "SketchbookHook: hook MakeInputForMultiModalViaNanoBananaScsStep.getStyleName"
                            + " failed",
                    t);
        }
    }

    private static boolean shouldRemoveVisibleWatermark() {
        return sRemoveVisibleWatermark && !Boolean.FALSE.equals(sCloudCoreConfirmed);
    }

    private static void hookVisibleWatermark(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_WATERMARK_UTILS,
                    cl,
                    "drawWatermark",
                    Context.class,
                    Canvas.class,
                    Bitmap.class,
                    Bitmap.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            maybeScheduleRefresh();
                            if (shouldRemoveVisibleWatermark()) {
                                param.setResult(null);
                                if (LOGGED_WATERMARK_SKIPPED.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "SketchbookHook: skipped visible AI watermark drawing");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "SketchbookHook: hook WatermarkUtils.drawWatermark failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_WATERMARK_OVERLAY_UTILS,
                    cl,
                    "setupWatermarkOverlay",
                    LinearLayout.class,
                    ImageView.class,
                    TextView.class,
                    Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            maybeScheduleRefresh();
                            if (shouldRemoveVisibleWatermark()) {
                                if (param.args != null
                                        && param.args.length > 0
                                        && param.args[0] instanceof View) {
                                    ((View) param.args[0]).setVisibility(View.GONE);
                                }
                                param.setResult(null);
                                if (LOGGED_OVERLAY_HIDDEN.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "SketchbookHook: hid visible AI watermark preview"
                                                    + " overlay");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "SketchbookHook: hook WatermarkOverlayUtils.setupWatermarkOverlay failed", t);
        }
    }

    private static String mapChinaStyleToGlobal(String lowerStyle) {
        switch (lowerStyle) {
            case "bd_watercolor":
                return "watercolor";
            case "bd_illustration":
                return "illustration";
            case "bd_pop_art":
                return "pop_art";
            case "bd_pencil_drawing":
                return "sketch";
            case "bd_3d_cartoon":
                return "3d_cartoon";
            case "bd_oil_painting":
                return "oil_painting";
            case "bd_webtoon":
                return "webtoon";
            case "bd_poster":
                return "illustration";
            case "bd_embroidery":
                return "soft_illustration";
            case "bd_wool":
                return "3d_cartoon";
            case "bd_pixel_art":
                return "pop_art";
            case "bd_figurine":
                return "3d_cartoon";
            default:
                return "illustration";
        }
    }
}
