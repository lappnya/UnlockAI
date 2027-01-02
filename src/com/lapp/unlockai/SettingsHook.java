package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.AttributeSet;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Restores Galaxy AI / Notifications AI assist and summary entries in Samsung Settings
 * (com.android.settings) without mutating Rune.isChinaModel() globally, and adds a
 * shortcut preference to jump into UnlockAI's NotiSum settings.
 */
public final class SettingsHook {
    private static final String TARGET_PACKAGE = "com.android.settings";
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/notisum");
    private static final String CONFIG_METHOD_GET = "get_notisum_config";
    private static final String KEY_ENABLED = "enabled";

    private static final String CLS_RUNE = "com.samsung.android.settings.Rune";
    private static final String CLS_AI_NOTI_CTRL =
            "com.samsung.android.settings.usefulfeature.intelligence.intelligenceservice.controller.NotificationIntelligenceAIController";
    private static final String CLS_NOTI_INTEL_CTRL =
            "com.samsung.android.settings.notification.SecNotificationIntelligenceController";
    private static final String CLS_NOTI_ASSIST_FRAG =
            "com.samsung.android.settings.notification.SecNotificationAssistFragment";
    private static final String CLS_SUMMARIZE_FRAG =
            "com.samsung.android.settings.notification.SecSummarizeContentFragment";
    private static final String CLS_PREFERENCE = "androidx.preference.Preference";
    private static final String CLS_SEC_PREFERENCE = "androidx.preference.SecPreference";
    private static final String CLS_PREFERENCE_SCREEN = "androidx.preference.PreferenceScreen";
    private static final String CLS_PREF_CLICK_LISTENER =
            "androidx.preference.Preference$OnPreferenceClickListener";
    private static final String CLS_APP_SUMMARIZE_CTRL =
            "com.samsung.android.settings.notification.app.SecAppNotificationSummarizePreferenceController";
    private static final String CLS_INM_PROXY = "android.app.INotificationManager$Stub$Proxy";
    private static final Set<String> EXCLUDED_SUMMARY_PKGS = new HashSet<>(Arrays.asList(
            "android",
            "com.android.systemui",
            "com.android.phone",
            "com.samsung.android.incallui",
            "com.android.providers.downloads"));

    private static final String SHORTCUT_KEY = "unlockai_notisum_shortcut";
    private static final String UNLOCKAI_PKG = "com.lapp.unlockai";
    private static final String UNLOCKAI_MAIN = "com.lapp.unlockai.ui.MainActivity";
    private static final String EXTRA_TARGET = "unlockai_target";
    private static final String TARGET_NOTISUM = "notisum";

    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();

    private static final ThreadLocal<Integer> BYPASS_CHINA_DEPTH = new ThreadLocal<>();
    private static final ThreadLocal<Deque<Boolean>> BYPASS_FRAMES = new ThreadLocal<>();
    private static final ThreadLocal<String> APP_SUMMARY_ALLOW_PKG = new ThreadLocal<>();

    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_AI_ENTRY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_NOTI_ENTRY = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_ASSIST_FRAG = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_SHORTCUT = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_PER_APP_SUMMARY = new AtomicBoolean(false);

    private static volatile Context sAppContext;
    private static volatile boolean sNotiSumEnabled = true;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    private SettingsHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null
                || lpparam.classLoader == null
                || !TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        hookApplicationLifecycle();
        hookRuneIsChinaModel(cl);
        wrapChinaBypass(cl, CLS_AI_NOTI_CTRL, "getAvailabilityStatus", LOGGED_AI_ENTRY,
                "NotificationIntelligenceAIController.getAvailabilityStatus");

        Class<?> prefScreenCls = XposedHelpers.findClassIfExists(CLS_PREFERENCE_SCREEN, cl);
        if (prefScreenCls != null) {
            wrapChinaBypass(cl, CLS_NOTI_INTEL_CTRL, "displayPreference", LOGGED_NOTI_ENTRY,
                    "SecNotificationIntelligenceController.displayPreference", prefScreenCls);
        }
        Class<?> prefCls = XposedHelpers.findClassIfExists(CLS_PREFERENCE, cl);
        if (prefCls != null) {
            wrapChinaBypass(cl, CLS_NOTI_INTEL_CTRL, "handlePreferenceTreeClick", LOGGED_NOTI_ENTRY,
                    "SecNotificationIntelligenceController.handlePreferenceTreeClick", prefCls);
        }

        hookNotiAssistFragment(cl);
        hookShortcutOnResume(cl, CLS_NOTI_ASSIST_FRAG, false);
        hookShortcutOnResume(cl, CLS_SUMMARIZE_FRAG, true);
        hookPerAppSummarySwitch(cl);
    }

    private static void hookApplicationLifecycle() {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (!(param.thisObject instanceof Application)) {
                                    return;
                                }
                                Context ctx = ((Application) param.thisObject).getApplicationContext();
                                if (ctx == null) {
                                    ctx = (Context) param.thisObject;
                                }
                                sAppContext = ctx;
                                registerConfigObserverOnce(ctx);
                                refreshConfigAsync(ctx, "init");
                            } catch (Throwable t) {
                                HookEntry.logE("SettingsHook: Application.onCreate failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: hook Application.onCreate failed", t);
        }
    }

    private static void registerConfigObserverOnce(Context ctx) {
        if (sObserverRegistered || ctx == null) {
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
                        refreshConfigAsync(ctx, "observer");
                    }
                };
                ctx.getContentResolver().registerContentObserver(CONFIG_URI, true, observer);
                sObserverRegistered = true;
            } catch (Throwable t) {
                HookEntry.logE("SettingsHook: register ContentObserver failed", t);
            }
        }
    }

    private static void maybeScheduleRefresh() {
        Context ctx = sAppContext;
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long minInterval = sConfigLoaded ? CONFIG_TTL_MS : CONFIG_RETRY_BACKOFF_MS;
        if (sLastAttemptElapsedMs != 0L && (now - sLastAttemptElapsedMs) < minInterval) {
            return;
        }
        if (sConfigLoaded
                && sLastRefreshElapsedMs != 0L
                && (now - sLastRefreshElapsedMs) < CONFIG_TTL_MS) {
            return;
        }
        refreshConfigAsync(ctx, sConfigLoaded ? "ttl" : "retry");
    }

    private static void refreshConfigAsync(Context ctx, String reason) {
        if (ctx == null) {
            return;
        }
        sLastAttemptElapsedMs = Math.max(1L, SystemClock.elapsedRealtime());
        CONFIG_EXECUTOR.execute(() -> {
            try {
                Bundle res = ctx.getContentResolver().call(CONFIG_URI, CONFIG_METHOD_GET, null, null);
                if (res == null) {
                    return;
                }
                boolean enabled = res.getBoolean(KEY_ENABLED, true);
                boolean changed = !sConfigLoaded || sNotiSumEnabled != enabled;
                sNotiSumEnabled = enabled;
                sConfigLoaded = true;
                sLastRefreshElapsedMs = Math.max(1L, SystemClock.elapsedRealtime());
                LOGGED_CONFIG_ERROR.set(false);
                if (changed) {
                    HookEntry.logI("SettingsHook: config synced (" + reason + ") notisum=" + enabled);
                }
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE("SettingsHook: config sync failed (" + reason + ")", t);
                }
            }
        });
    }

    private static boolean pushBypassFrame() {
        maybeScheduleRefresh();
        boolean enter = sNotiSumEnabled;
        Deque<Boolean> frames = BYPASS_FRAMES.get();
        if (frames == null) {
            frames = new ArrayDeque<>(4);
            BYPASS_FRAMES.set(frames);
        }
        frames.push(enter);
        if (enter) {
            Integer depth = BYPASS_CHINA_DEPTH.get();
            BYPASS_CHINA_DEPTH.set(depth == null ? 1 : depth + 1);
        }
        return enter;
    }

    private static void popBypassFrame() {
        Deque<Boolean> frames = BYPASS_FRAMES.get();
        if (frames == null || frames.isEmpty()) {
            BYPASS_FRAMES.remove();
            BYPASS_CHINA_DEPTH.remove();
            return;
        }
        boolean entered = Boolean.TRUE.equals(frames.pop());
        if (frames.isEmpty()) {
            BYPASS_FRAMES.remove();
        }
        if (entered) {
            Integer depth = BYPASS_CHINA_DEPTH.get();
            if (depth == null || depth <= 1) {
                BYPASS_CHINA_DEPTH.remove();
            } else {
                BYPASS_CHINA_DEPTH.set(depth - 1);
            }
        }
    }

    private static void hookRuneIsChinaModel(ClassLoader cl) {
        try {
            Class<?> runeCls = XposedHelpers.findClassIfExists(CLS_RUNE, cl);
            if (runeCls == null) {
                HookEntry.logE("SettingsHook: Rune class not found", null);
                return;
            }
            Method target = runeCls.getDeclaredMethod("isChinaModel");
            try {
                XposedBridge.deoptimizeMethod(target);
            } catch (Throwable ignored) {
            }
            XposedBridge.hookMethod(
                    target,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Integer depth = BYPASS_CHINA_DEPTH.get();
                            if (sNotiSumEnabled && depth != null && depth > 0) {
                                param.setResult(Boolean.FALSE);
                            }
                        }
                    });
            HookEntry.logI("SettingsHook: hooked Rune.isChinaModel()");
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: hook Rune.isChinaModel() failed", t);
        }
    }

    private static void wrapChinaBypass(
            ClassLoader cl,
            String className,
            String methodName,
            AtomicBoolean loggedFlag,
            String logLabel,
            Class<?>... paramTypes) {
        try {
            Class<?> cls = XposedHelpers.findClassIfExists(className, cl);
            if (cls == null) {
                HookEntry.logI("SettingsHook: class not found, skipping " + logLabel);
                return;
            }
            Method method = cls.getDeclaredMethod(methodName, paramTypes);
            try {
                XposedBridge.deoptimizeMethod(method);
            } catch (Throwable ignored) {
            }
            XposedBridge.hookMethod(
                    method,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (pushBypassFrame() && loggedFlag.compareAndSet(false, true)) {
                                    HookEntry.logI("SettingsHook: bypassed China check in " + logLabel);
                                }
                            } catch (Throwable t) {
                                HookEntry.logE("SettingsHook: before " + logLabel + " failed", t);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                popBypassFrame();
                            } catch (Throwable t) {
                                HookEntry.logE("SettingsHook: after " + logLabel + " failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: hook " + logLabel + " failed", t);
        }
    }

    private static void hookNotiAssistFragment(ClassLoader cl) {
        try {
            Class<?> fragCls = XposedHelpers.findClassIfExists(CLS_NOTI_ASSIST_FRAG, cl);
            if (fragCls == null) {
                HookEntry.logI("SettingsHook: SecNotificationAssistFragment not found");
                return;
            }
            Method onCreate = fragCls.getDeclaredMethod("onCreate", Bundle.class);
            try {
                XposedBridge.deoptimizeMethod(onCreate);
            } catch (Throwable ignored) {
            }
            XposedBridge.hookMethod(
                    onCreate,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                pushBypassFrame();
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "SettingsHook: before SecNotificationAssistFragment.onCreate failed",
                                        t);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                popBypassFrame();
                                if (sNotiSumEnabled && param.thisObject != null) {
                                    XposedHelpers.setBooleanField(
                                            param.thisObject, "mIsChinaModel", false);
                                    if (LOGGED_ASSIST_FRAG.compareAndSet(false, true)) {
                                        HookEntry.logI(
                                                "SettingsHook: SecNotificationAssistFragment.mIsChinaModel -> false");
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "SettingsHook: after SecNotificationAssistFragment.onCreate failed",
                                        t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: hook SecNotificationAssistFragment.onCreate failed", t);
        }
    }

    private static void hookShortcutOnResume(
            ClassLoader cl, String className, boolean requireSummaryPath) {
        try {
            Class<?> fragCls = XposedHelpers.findClassIfExists(className, cl);
            if (fragCls == null) {
                return;
            }
            XposedHelpers.findAndHookMethod(
                    fragCls,
                    "onResume",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                maybeScheduleRefresh();
                                if (!sNotiSumEnabled || param.thisObject == null) {
                                    return;
                                }
                                if (requireSummaryPath) {
                                    boolean isSummaryPath =
                                            XposedHelpers.getBooleanField(param.thisObject, "mPath");
                                    if (!isSummaryPath) {
                                        return;
                                    }
                                }
                                ensureNotiSumShortcut(param.thisObject, cl);
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "SettingsHook: add shortcut failed in " + className, t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: hook onResume failed for " + className, t);
        }
    }

    private static void ensureNotiSumShortcut(Object fragment, ClassLoader cl) {
        try {
            Object screen = XposedHelpers.callMethod(fragment, "getPreferenceScreen");
            if (screen == null) {
                return;
            }
            if (XposedHelpers.callMethod(screen, "findPreference", SHORTCUT_KEY) != null) {
                return;
            }
            Object ctxObj = XposedHelpers.callMethod(fragment, "getContext");
            if (!(ctxObj instanceof Context)) {
                return;
            }
            final Context ctx = (Context) ctxObj;

            Object pref = createShortcutPreference(cl, ctx);
            if (pref == null) {
                return;
            }
            XposedHelpers.callMethod(pref, "setKey", SHORTCUT_KEY);
            XposedHelpers.callMethod(pref, "setTitle", "NotiSum 高级设置");
            XposedHelpers.callMethod(pref, "setPersistent", false);
            XposedHelpers.callMethod(pref, "setOrder", 999);

            Class<?> listenerCls = XposedHelpers.findClassIfExists(CLS_PREF_CLICK_LISTENER, cl);
            if (listenerCls != null) {
                Object proxy = Proxy.newProxyInstance(
                        cl,
                        new Class<?>[] {listenerCls},
                        (p, method, args) -> {
                            String name = method.getName();
                            if ("onPreferenceClick".equals(name)) {
                                launchNotiSumSettings(ctx);
                                return Boolean.TRUE;
                            }
                            if ("equals".equals(name)) {
                                return args != null && args.length == 1 && p == args[0];
                            }
                            if ("hashCode".equals(name)) {
                                return System.identityHashCode(p);
                            }
                            if ("toString".equals(name)) {
                                return "UnlockAiNotiSumClickListener";
                            }
                            return null;
                        });
                XposedHelpers.callMethod(pref, "setOnPreferenceClickListener", proxy);
            }

            XposedHelpers.callMethod(screen, "addPreference", pref);
            if (LOGGED_SHORTCUT.compareAndSet(false, true)) {
                HookEntry.logI("SettingsHook: added NotiSum shortcut preference");
            }
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: ensureNotiSumShortcut failed", t);
        }
    }

    private static Object createShortcutPreference(ClassLoader cl, Context ctx) throws Throwable {
        Class<?> secPrefCls = XposedHelpers.findClassIfExists(CLS_SEC_PREFERENCE, cl);
        if (secPrefCls != null) {
            try {
                Constructor<?> ctor = secPrefCls.getConstructor(Context.class, AttributeSet.class);
                return ctor.newInstance(ctx, null);
            } catch (NoSuchMethodException ignored) {
                try {
                    Constructor<?> ctor = secPrefCls.getConstructor(Context.class);
                    return ctor.newInstance(ctx);
                } catch (NoSuchMethodException ignored2) {
                }
            }
        }
        Class<?> prefCls = XposedHelpers.findClassIfExists(CLS_PREFERENCE, cl);
        if (prefCls == null) {
            return null;
        }
        Constructor<?> ctor = prefCls.getConstructor(Context.class);
        return ctor.newInstance(ctx);
    }

    private static void hookPerAppSummarySwitch(ClassLoader cl) {
        try {
            Class<?> proxyCls = XposedHelpers.findClassIfExists(CLS_INM_PROXY, cl);
            if (proxyCls == null) {
                HookEntry.logI("SettingsHook: INotificationManager proxy not found");
                return;
            }
            XposedHelpers.findAndHookMethod(
                    proxyCls,
                    "getAllowedSummaryAppList",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            String pkg = APP_SUMMARY_ALLOW_PKG.get();
                            if (pkg == null) {
                                return;
                            }
                            List<String> copy = new ArrayList<>();
                            if (param.getResult() instanceof List) {
                                for (Object item : (List<?>) param.getResult()) {
                                    if (item instanceof String) {
                                        copy.add((String) item);
                                    }
                                }
                            }
                            if (!copy.contains(pkg)) {
                                copy.add(pkg);
                                param.setResult(copy);
                                if (LOGGED_PER_APP_SUMMARY.compareAndSet(false, true)) {
                                    HookEntry.logI("SettingsHook: unlocked per-app summary switch");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: hook getAllowedSummaryAppList failed", t);
            return;
        }
        try {
            Class<?> ctrlCls = XposedHelpers.findClassIfExists(CLS_APP_SUMMARIZE_CTRL, cl);
            if (ctrlCls == null) {
                HookEntry.logI("SettingsHook: SecAppNotificationSummarizePreferenceController not found");
                return;
            }
            XposedHelpers.findAndHookMethod(
                    ctrlCls,
                    "isAvailable",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                maybeScheduleRefresh();
                                if (!sNotiSumEnabled || param.thisObject == null) {
                                    return;
                                }
                                Object appRow = XposedHelpers.getObjectField(param.thisObject, "mAppRow");
                                if (appRow == null) {
                                    return;
                                }
                                Object pkgObj = XposedHelpers.getObjectField(appRow, "pkg");
                                if (pkgObj instanceof String) {
                                    String pkg = (String) pkgObj;
                                    if (!pkg.isEmpty() && !EXCLUDED_SUMMARY_PKGS.contains(pkg)) {
                                        APP_SUMMARY_ALLOW_PKG.set(pkg);
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE("SettingsHook: per-app isAvailable before failed", t);
                            }
                        }

                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            APP_SUMMARY_ALLOW_PKG.remove();
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: hook per-app isAvailable failed", t);
        }
    }

    private static void launchNotiSumSettings(Context ctx) {
        try {
            Intent intent = new Intent();
            intent.setClassName(UNLOCKAI_PKG, UNLOCKAI_MAIN);
            intent.putExtra(EXTRA_TARGET, TARGET_NOTISUM);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ctx.startActivity(intent);
        } catch (Throwable t) {
            HookEntry.logE("SettingsHook: launch NotiSum settings failed", t);
        }
    }
}
