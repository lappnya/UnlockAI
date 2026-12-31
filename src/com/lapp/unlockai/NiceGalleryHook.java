package com.lapp.unlockai;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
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
    private static final String KEY_GLOBAL_STYLES = "nicegallery_global_styles";
    private static final String KEY_KEEP_CHINA_ONLY = "keep_china_only";

    private static final String DEFAULT_COUNTRY_ISO = "KR";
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
    private static final String CACHE_KEY_GLOBAL_STYLES = "global_styles";
    private static final String CACHE_KEY_KEEP_CHINA_ONLY = "keep_china_only";

    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    private static final long STYLE_ANSWER_TIMEOUT_MS = 2_500L;
    private static final long LATCH_MAX_AGE_MS = 1_000L;
    /** Lets the answer to the settings page go out first. */
    private static final long RESTART_DELAY_MS = 300L;
    /** Lets a save that the user left behind finish, but ends before the system freezes the app. */
    private static final long RESTART_AFTER_CLOSE_MS = 5_000L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();
    private static final Object CACHE_IO_LOCK = new Object();
    private static final ConcurrentHashMap<String, String> LAST_LOGGED_ACTIVE_ENDPOINT =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, String> LAST_LOGGED_TARGET =
            new ConcurrentHashMap<>();

    private static final AtomicBoolean LOGGED_COUNTRY_ISO = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_PROP_COUNTRY_ISO = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_WATERMARK_SKIPPED = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SKETCH_UNLOCKED = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_REGENERATE_UNLOCKED = new AtomicBoolean(false);
    private static volatile String sLoggedMccCountry = null;
    private static volatile String sLoggedNetCountry = null;

    private static volatile ClassLoader sTargetClassLoader;
    private static volatile Context sAppContext;
    /** Whether the editing tools go abroad. The styles and the watermark have their own switch. */
    private static volatile boolean sEnabled = false;
    private static volatile String sTargetCountryIso = DEFAULT_COUNTRY_ISO;
    private static volatile boolean sRemoveVisibleWatermark = false;
    private static volatile boolean sGlobalStyles = false;
    /** Whether portrait styles that only exist in China stay in the menu. */
    private static volatile boolean sKeepChinaOnly = false;
    private static volatile GateSwitches sGateSwitches = null;
    private static volatile boolean sStylesHooked = false;
    /** The answer of Visual Cloud Core, asked once per process. */
    private static FutureTask<Integer> sStyleAnswer = null;
    private static Boolean sAnnouncedGlobalStyles = null;
    private static volatile Boolean sStylesOpen = null;
    private static volatile boolean sCloudCoreKeepsChina = false;
    /** Used on the main thread only. */
    private static int sOpenActivities = 0;
    /** The server of the latest request. */
    private static volatile String sLastTarget = null;
    private static volatile Boolean sLastAppliedEnabled = null;
    private static volatile String sLastAppliedCountryIso = null;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    /** The switch positions that hold for the life of this process. */
    private static final class GateSwitches {
        static final GateSwitches OFF = new GateSwitches(false, false, false);
        final boolean creative;
        final boolean styles;
        final boolean chinaOnly;

        GateSwitches(boolean creative, boolean styles, boolean chinaOnly) {
            this.creative = creative;
            this.styles = styles;
            this.chinaOnly = styles && chinaOnly;
        }
    }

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
        hookScopeCheck(cl);
        NiceGalleryConnection.watchPhotoEditor(cl, () -> sAppContext, () -> sLastTarget, CONFIG_EXECUTOR);

        NiceGalleryDexResolver.Anchors anchors = NiceGalleryDexResolver.resolve(lpparam);
        HookEntry.logI("NiceGalleryHook: DEX anchors " + anchors.summary());
        if (anchors.hasVisibleWatermark()) {
            hookVisibleWatermark(
                    cl, anchors.visibleWatermarkClass, anchors.visibleWatermarkMethod);
        } else {
            HookEntry.logI(
                    "NiceGalleryHook: visible AI watermark anchor missing, skipping");
        }
        hookFeatureGates(cl, anchors);
    }

    /** Answers the settings page, see {@link NiceGalleryLink}. */
    private static void hookScopeCheck(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    NiceGalleryLink.EDITOR_PROVIDER,
                    cl,
                    "getType",
                    Uri.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (NiceGalleryLink.messageOf(param.args[0]) == null) {
                                return;
                            }
                            param.setResult(NiceGalleryLink.ANSWER);
                            Context ctx = sAppContext;
                            if (ctx != null && sGateSwitches != null) {
                                refreshConfigWithTimeout(ctx, LATCH_MAX_AGE_MS);
                                restartIfOutdated(RESTART_DELAY_MS);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook scope check failed", t);
        }
    }

    /**
     * Ends this process when it still holds earlier switches, see {@link #gateSwitches}. An open
     * editor is left alone, because it may hold unsaved edits.
     */
    private static void restartIfOutdated(long delayMs) {
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (sOpenActivities == 0 && isOutdated()) {
                HookEntry.logI("NiceGalleryHook: switches changed, ending the idle editor");
                Process.killProcess(Process.myPid());
            }
        }, delayMs);
    }

    private static boolean isOutdated() {
        GateSwitches switches = sGateSwitches;
        if (switches == null) {
            return false;
        }
        // Visual Cloud Core may confirm now what it did not confirm at first.
        boolean unconfirmed = sGlobalStyles && Boolean.FALSE.equals(sStylesOpen);
        return switches.creative != sEnabled
                || switches.styles != sGlobalStyles
                || switches.chinaOnly != (sGlobalStyles && sKeepChinaOnly)
                || unconfirmed;
    }

    private static void watchActivities(Application app) {
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(Activity activity, Bundle state) {
                sOpenActivities++;
            }

            @Override
            public void onActivityDestroyed(Activity activity) {
                sOpenActivities--;
                if (sOpenActivities == 0 && isOutdated()) {
                    restartIfOutdated(RESTART_AFTER_CLOSE_MS);
                }
            }

            @Override
            public void onActivityStarted(Activity activity) {
            }

            @Override
            public void onActivityResumed(Activity activity) {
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

    /** Installs sketch and regeneration, and the global styles. Either can fail on its own. */
    private static void hookFeatureGates(
            ClassLoader cl, NiceGalleryDexResolver.Anchors anchors) {
        boolean creative = false;
        if (anchors.hasCreativeGates()) {
            try {
                hookSketch(cl, anchors);
                creative = true;
            } catch (Throwable t) {
                HookEntry.logE("NiceGalleryHook: hook sketch gate failed", t);
            }
        }
        boolean styles = false;
        if (anchors.hasStyleGates()) {
            try {
                NiceGalleryStyleHook.install(
                        cl,
                        anchors,
                        NiceGalleryHook::stylesOpen,
                        NiceGalleryHook::chinaPortraitsOpen);
                styles = true;
            } catch (Throwable t) {
                HookEntry.logE("NiceGalleryHook: hook global styles failed", t);
            }
        }
        if (creative || styles) {
            try {
                hookIsNotChina(cl, anchors, creative, styles);
                sStylesHooked = styles;
                HookEntry.logI(
                        "NiceGalleryHook: feature gates hooked, deoptimized callers "
                                + deoptimizeAll(cl, anchors.deoptimizeTargets)
                                + "/"
                                + anchors.deoptimizeTargets.size());
            } catch (Throwable t) {
                HookEntry.logE("NiceGalleryHook: hook isNotChina gate failed", t);
            }
        }
        if (!creative || !styles) {
            HookEntry.logI(
                    "NiceGalleryHook: unavailable features: "
                            + (creative ? "" : "sketch and regeneration <"
                                    + anchors.creativeProblem + "> ")
                            + (styles ? "" : "global styles <" + anchors.styleProblem + ">"));
        }
    }

    private static void hookSketch(ClassLoader cl, NiceGalleryDexResolver.Anchors anchors)
            throws ReflectiveOperationException {
        Class<?> gate = Class.forName(anchors.gateClass, false, cl);
        XposedBridge.hookMethod(
                findBooleanGetter(gate, anchors.sketchMethod),
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        maybeScheduleRefresh();
                        if (!gateSwitches().creative) {
                            return;
                        }
                        param.setResult(true);
                        if (LOGGED_SKETCH_UNLOCKED.compareAndSet(false, true)) {
                            HookEntry.logI("NiceGalleryHook: sketch entry unlocked");
                        }
                    }
                });
    }

    /**
     * Portrait generation asks the same gate which model version to request, and follows the
     * global styles. Every other caller belongs to the creation tools.
     */
    private static void hookIsNotChina(
            ClassLoader cl,
            NiceGalleryDexResolver.Anchors anchors,
            boolean creativeReady,
            boolean stylesReady
    ) throws ReflectiveOperationException {
        Class<?> gate = Class.forName(anchors.gateClass, false, cl);
        Set<String> callers = callerKeys(anchors.isNotChinaCallers);
        String portraitGenerator =
                NiceGalleryDexResolver.callerKey(anchors.portraitGenerator);
        XposedBridge.hookMethod(
                findBooleanGetter(gate, anchors.isNotChinaMethod),
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        maybeScheduleRefresh();
                        GateSwitches switches = gateSwitches();
                        boolean creative = creativeReady && switches.creative;
                        if (!creative && !(stylesReady && switches.styles)) {
                            return;
                        }
                        String caller = nearestCaller(callers);
                        if (caller == null) {
                            return;
                        }
                        if (caller.equals(portraitGenerator)) {
                            if (stylesReady && stylesOpen()) {
                                param.setResult(true);
                            }
                            return;
                        }
                        if (!creative) {
                            return;
                        }
                        param.setResult(true);
                        if (LOGGED_REGENERATE_UNLOCKED.compareAndSet(false, true)) {
                            HookEntry.logI(
                                    "NiceGalleryHook: regeneration unlocked, first caller "
                                            + caller);
                        }
                    }
                });
    }

    /**
     * The editor copies the gates into static values, such as how many images one request
     * returns and which style IDs exist. Following the switches live would mix both flows and
     * overrun its result list, so the first answer after the config loads holds until the
     * process restarts.
     */
    private static GateSwitches gateSwitches() {
        GateSwitches switches = sGateSwitches;
        if (switches != null) {
            return switches;
        }
        if (!sConfigLoaded) {
            return GateSwitches.OFF;
        }
        // The scope check can start this process in the background long before the editor opens.
        Context ctx = sAppContext;
        if (ctx != null
                && SystemClock.elapsedRealtime() - sLastRefreshElapsedMs > LATCH_MAX_AGE_MS) {
            refreshConfigWithTimeout(ctx, INIT_SYNC_TIMEOUT_MS);
        }
        synchronized (REFRESH_LOCK) {
            if (sGateSwitches == null) {
                sGateSwitches = new GateSwitches(sEnabled, sGlobalStyles, sKeepChinaOnly);
                HookEntry.logI(
                        "NiceGalleryHook: this process runs with creative="
                                + sEnabled
                                + ", globalStyles="
                                + sGlobalStyles
                                + ", chinaOnly="
                                + sGateSwitches.chinaOnly);
                announceStyles(sGlobalStyles);
            }
            return sGateSwitches;
        }
    }

    /** Asks early and in the background, because Visual Cloud Core may have to start first. */
    private static FutureTask<Integer> announceStyles(boolean globalStyles) {
        synchronized (REFRESH_LOCK) {
            boolean global = globalStyles && sStylesHooked;
            if (sStyleAnswer == null || !Boolean.valueOf(global).equals(sAnnouncedGlobalStyles)) {
                Context ctx = sAppContext;
                sAnnouncedGlobalStyles = global;
                sStyleAnswer = new FutureTask<>(() -> NiceGalleryLink.announce(ctx, global));
                new Thread(sStyleAnswer, "UnlockAI-styles").start();
            }
            return sStyleAnswer;
        }
    }

    private static FutureTask<Integer> announceStylesAgain(FutureTask<Integer> failed) {
        synchronized (REFRESH_LOCK) {
            if (sStyleAnswer == failed) {
                sStyleAnswer = null;
            }
            return announceStyles(true);
        }
    }

    /** Too late counts as no. */
    private static int confirmed(FutureTask<Integer> answer, long deadline) {
        try {
            long left = Math.max(0L, deadline - SystemClock.elapsedRealtime());
            return answer.get(left, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // No answer.
        }
        return NiceGalleryLink.STYLES_NOT_CONFIRMED;
    }

    /**
     * Global styles need Visual Cloud Core to use the chosen region as well. Without its answer
     * this process keeps the stock styles.
     */
    private static boolean stylesOpen() {
        if (!sStylesHooked || !gateSwitches().styles) {
            return false;
        }
        Boolean open = sStylesOpen;
        if (open != null) {
            return open;
        }
        long deadline = SystemClock.elapsedRealtime() + STYLE_ANSWER_TIMEOUT_MS;
        FutureTask<Integer> answer = announceStyles(true);
        int result = confirmed(answer, deadline);
        if (result == NiceGalleryLink.STYLES_NOT_CONFIRMED && answer.isDone()) {
            // The system can freeze an idle editor while it waits, which loses the answer.
            answer = announceStylesAgain(answer);
            result = confirmed(answer, deadline);
        }
        boolean confirmed = result != NiceGalleryLink.STYLES_NOT_CONFIRMED;
        synchronized (REFRESH_LOCK) {
            if (sStylesOpen == null) {
                sCloudCoreKeepsChina = result == NiceGalleryLink.STYLES_KEEP_CHINA;
                sStylesOpen = confirmed;
                if (confirmed) {
                    HookEntry.logI("NiceGalleryHook: Visual Cloud Core confirmed global styles");
                } else {
                    HookEntry.logI(
                            "NiceGalleryHook: Visual Cloud Core did not confirm, global styles"
                                    + " stay off. Check its LSPosed scope");
                    withdrawStyles(answer);
                }
            }
            return sStylesOpen;
        }
    }

    /** Needs global styles, the option, and a Visual Cloud Core that can tell the requests apart. */
    private static boolean chinaPortraitsOpen() {
        return stylesOpen() && gateSwitches().chinaOnly && sCloudCoreKeepsChina;
    }

    /** A late confirmation would leave Visual Cloud Core abroad with stock IDs, so take it back. */
    private static void withdrawStyles(FutureTask<Integer> answer) {
        Context ctx = sAppContext;
        new Thread(() -> {
            try {
                answer.get();
            } catch (Exception ignored) {
                // Only the order matters.
            }
            NiceGalleryLink.announce(ctx, false);
        }, "UnlockAI-styles").start();
    }

    /** R8 can overload by return type alone, so a lookup by name is not enough. */
    static Method findBooleanGetter(Class<?> cls, String name)
            throws NoSuchMethodException {
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name)
                    && m.getParameterCount() == 0
                    && m.getReturnType() == boolean.class
                    && Modifier.isStatic(m.getModifiers())) {
                return m;
            }
        }
        throw new NoSuchMethodException(cls.getName() + "#" + name + "()Z");
    }

    /** Finds a method from class#name(params)return without initializing its class. */
    static Executable findExecutable(ClassLoader cl, String spec)
            throws ReflectiveOperationException {
        int hash = spec.indexOf('#');
        int open = spec.indexOf('(');
        Class<?> cls = Class.forName(spec.substring(0, hash), false, cl);
        String name = spec.substring(hash + 1, open);
        String signature = spec.substring(open);
        Executable[] candidates =
                "<init>".equals(name) ? cls.getDeclaredConstructors() : cls.getDeclaredMethods();
        for (Executable e : candidates) {
            if (("<init>".equals(name) || e.getName().equals(name))
                    && signatureOf(e).equals(signature)) {
                return e;
            }
        }
        throw new NoSuchMethodException(spec);
    }

    private static String signatureOf(Executable e) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : e.getParameterTypes()) {
            sb.append(p.descriptorString());
        }
        Class<?> ret = e instanceof Method ? ((Method) e).getReturnType() : void.class;
        return sb.append(')').append(ret.descriptorString()).toString();
    }

    static Set<String> callerKeys(List<String> specs) {
        Set<String> keys = new HashSet<>();
        for (String spec : specs) {
            keys.add(NiceGalleryDexResolver.callerKey(spec));
        }
        return keys;
    }

    /** Hook frames sit between the gate and its caller, so match against the known callers. */
    static String nearestCaller(Set<String> knownCallers) {
        return StackWalker.getInstance()
                .walk(
                        frames ->
                                frames.map(f -> f.getClassName() + "#" + f.getMethodName())
                                        .filter(knownCallers::contains)
                                        .findFirst()
                                        .orElse(null));
    }

    /** A caller that fails here only risks an inlined gate, so the others still proceed. */
    private static int deoptimizeAll(ClassLoader cl, List<String> callerSpecs) {
        int done = 0;
        for (String spec : callerSpecs) {
            if (spec.contains("#<clinit>")) {
                continue; // Reflection cannot reach static initializers.
            }
            try {
                XposedBridge.deoptimizeMethod(findExecutable(cl, spec));
                done++;
            } catch (NoSuchMethodError e) {
                HookEntry.logE("NiceGalleryHook: this Xposed framework cannot deoptimize", e);
                return done;
            } catch (Throwable t) {
                HookEntry.logE("NiceGalleryHook: deoptimize failed for " + spec, t);
            }
        }
        return done;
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
                            if (sRemoveVisibleWatermark) {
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
                            Object res = param.getResult();
                            if (!(res instanceof String)) {
                                return;
                            }
                            String orig = ((String) res).trim();
                            sLastTarget = orig;
                            if (!sEnabled) {
                                return;
                            }
                            if (orig.isEmpty()) {
                                return;
                            }
                            String targetCountry = sTargetCountryIso;
                            String rewritten = rewriteEndpointCluster(orig, targetCountry);
                            if (!rewritten.equals(orig)) {
                                param.setResult(rewritten);
                            }
                            sLastTarget = rewritten;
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
        watchActivities(app);

        loadLocalCache(ctx);
        // The gates keep their first answer, so prefer the current switches over the cached ones.
        refreshConfigWithTimeout(ctx, INIT_SYNC_TIMEOUT_MS);
        registerConfigObserverIfNeeded(ctx);
        refreshConfigAsync(ctx, "init");
        if (!sStylesHooked) {
            // Without the gates nobody else would tell Visual Cloud Core to go back to stock.
            announceStyles(false);
        } else if (sConfigLoaded) {
            announceStyles(sGlobalStyles);
        }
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
            boolean globalStyles = bundle.getBoolean(KEY_GLOBAL_STYLES, false);
            boolean keepChinaOnly = bundle.getBoolean(KEY_KEEP_CHINA_ONLY, false);

            boolean prevEnabled = sEnabled;
            String prevCountry = sTargetCountryIso;
            boolean prevRemoveWatermark = sRemoveVisibleWatermark;
            boolean prevGlobalStyles = sGlobalStyles;
            boolean changed =
                    !sConfigLoaded
                            || prevEnabled != enabled
                            || !prevCountry.equalsIgnoreCase(country)
                            || prevRemoveWatermark != removeWatermark
                            || prevGlobalStyles != globalStyles
                            || sKeepChinaOnly != keepChinaOnly;

            sEnabled = enabled;
            sTargetCountryIso = country;
            sRemoveVisibleWatermark = removeWatermark;
            sGlobalStyles = globalStyles;
            sKeepChinaOnly = keepChinaOnly;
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
                                + removeWatermark
                                + ", globalStyles="
                                + globalStyles
                                + ", keepChinaOnly="
                                + keepChinaOnly);
                ClassLoader cl = sTargetClassLoader;
                if (cl != null && !"init_sync".equals(reason)) {
                    reconcileAllEndpointCaches(ctx, cl, "config_change:" + reason);
                }
                if (sGateSwitches == null && sStylesHooked && prevGlobalStyles != globalStyles) {
                    announceStyles(globalStyles);
                }
                if (isOutdated()) {
                    restartIfOutdated(RESTART_DELAY_MS);
                }
            }
        } catch (Throwable t) {
            if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("NiceGalleryHook: config sync failed (" + reason + ")", t);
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
                String enabledVal = props.getProperty(CACHE_KEY_ENABLED);
                String countryVal = props.getProperty(CACHE_KEY_COUNTRY_ISO);
                if (enabledVal == null) {
                    return false;
                }
                sEnabled = Boolean.parseBoolean(enabledVal);
                sTargetCountryIso = normalizeCountryIso(countryVal);
                String removeWmVal = props.getProperty(CACHE_KEY_REMOVE_VISIBLE_WATERMARK);
                sRemoveVisibleWatermark = Boolean.parseBoolean(removeWmVal);
                sGlobalStyles = Boolean.parseBoolean(props.getProperty(CACHE_KEY_GLOBAL_STYLES));
                sKeepChinaOnly =
                        Boolean.parseBoolean(props.getProperty(CACHE_KEY_KEEP_CHINA_ONLY));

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
    }

    private static void saveLocalCache(Context ctx) {
        synchronized (CACHE_IO_LOCK) {
            File cacheDir = ctx.getCacheDir();
            File cacheFile = new File(cacheDir, CONFIG_CACHE_FILE);
            File tmp = new File(cacheDir, CONFIG_CACHE_FILE + ".tmp." + Process.myPid());
            Properties props = new Properties();
            props.setProperty(CACHE_KEY_ENABLED, String.valueOf(sEnabled));
            props.setProperty(CACHE_KEY_COUNTRY_ISO, sTargetCountryIso);
            props.setProperty(
                    CACHE_KEY_REMOVE_VISIBLE_WATERMARK, String.valueOf(sRemoveVisibleWatermark));
            props.setProperty(CACHE_KEY_GLOBAL_STYLES, String.valueOf(sGlobalStyles));
            props.setProperty(CACHE_KEY_KEEP_CHINA_ONLY, String.valueOf(sKeepChinaOnly));
            if (sLastAppliedEnabled != null) {
                props.setProperty(
                        CACHE_KEY_LAST_APPLIED_ENABLED, String.valueOf(sLastAppliedEnabled));
            }
            if (sLastAppliedCountryIso != null) {
                props.setProperty(CACHE_KEY_LAST_APPLIED_COUNTRY, sLastAppliedCountryIso);
            }
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                props.store(fos, "UnlockAI NiceGallery config cache");
            } catch (Throwable t) {
                tmp.delete();
                HookEntry.logE("NiceGalleryHook: saveLocalCache failed", t);
                return;
            }
            if (!tmp.renameTo(cacheFile)) {
                tmp.delete();
            }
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

    static boolean isChinaEndpoint(String endpoint) {
        if (endpoint == null) {
            return false;
        }
        String lower = endpoint.toLowerCase(Locale.US);
        return lower.contains("cnn1") || lower.contains(".com.cn");
    }

    static String mccForCountry(String country) {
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

    static String clusterForCountry(String country) {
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

    static String rewriteEndpointCluster(String endpoint, String targetCountry) {
        if (endpoint == null || endpoint.trim().isEmpty()) {
            return endpoint;
        }
        String cluster = clusterForCountry(targetCountry);
        String replacement = "-" + cluster + ".bixbyllm.com";
        return BIXBYLLM_CLUSTER_PATTERN.matcher(endpoint.trim()).replaceFirst(replacement);
    }
}
