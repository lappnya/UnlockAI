package com.lapp.unlockai;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Person;
import android.content.BroadcastReceiver;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Parcelable;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import org.json.JSONObject;

public final class SystemServerHook {
    private static final String PKG_WECHAT = "com.tencent.mm";
    private static final String PKG_QQ = "com.tencent.mobileqq";
    private static final Uri GOODNUDGE_CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/goodnudge");
    private static final String GOODNUDGE_CONFIG_METHOD_GET = "get_goodnudge_config";
    private static final int SINGLE_MIN_TEXT_LEN = 50;
    private static final int GROUP_MIN_TOTAL_LEN = 12;
    private static final int MAX_GROUP_ITEMS = 12;
    private static final int MAX_WECHAT_HISTORY = 25;
    private static final int CLOUD_MAX_GROUP_ITEMS = 30;
    private static final int CLOUD_MAX_TOTAL_CHARS = 6000;
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/notisum");
    private static final String CONFIG_METHOD_GET = "get_notisum_config";
    private static final String CONFIG_METHOD_SUMMARIZE_REMOTE = "summarize_remote";
    private static final String MODE_LOCAL = "local";
    private static final String MODE_NETWORK = "network";
    private static final String MODE_HYBRID = "hybrid";
    private static final int DEFAULT_HYBRID_TIMEOUT_SEC = 30;
    private static final long REMOTE_WAKELOCK_CAP_MS = 180_000L;
    private static final int MAX_NOTIFICATION_SUMMARY_CHARS = 400;
    private static final long CONFIG_SYNC_THROTTLE_MS = 10_000L;
    private static final long DEFAULT_ALARM_FIRST_DELAY_MS = 3000L;
    private static final long DEFAULT_ALARM_INTERVAL_MS = 5000L;
    private static final String ACTION_SUMMARY_ALARM =
            "com.android.server.notification.sec.summarize.ACTION_SUMMARY_ALARM";
    private static final int ALARM_REQ_CODE = 3838;

    private static volatile boolean sNotiSumEnabled = true;
    private static volatile boolean sGoodNudgeNotiEnabled = false;
    private static volatile boolean sRequireScreenOff = false;
    private static volatile int sCooldownSec = 0;
    private static volatile int sSingleMinTextLen = SINGLE_MIN_TEXT_LEN;
    private static volatile String sPromptTemplate = "";
    private static volatile String sModelMode = MODE_LOCAL;
    private static volatile int sHybridTimeoutSec = DEFAULT_HYBRID_TIMEOUT_SEC;
    private static volatile boolean sConfigSyncedOnce = false;
    private static volatile long sLastSyncAttemptMs = 0L;
    private static final AtomicBoolean CONFIG_SYNC_INITIALIZED = new AtomicBoolean(false);
    private static final AtomicBoolean SUMMARY_TASK_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean RESULT_CALLBACK_HOOKED = new AtomicBoolean(false);
    private static final AtomicBoolean RUNE_ENABLED_LOGGED = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_NOTI_NUDGE_ALLOWLIST = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_NOTI_NUDGE_SCA_BYPASS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_PER_APP_SUMMARY_ERROR = new AtomicBoolean(false);
    private static volatile java.lang.reflect.Method sSummaryInputFromMethod = null;
    private static volatile int sSummaryInputFromArity = 0;
    private static volatile boolean sSummaryStatusResolved = false;
    private static volatile Object sSummaryStatusSuccess = null;
    private static volatile Object sSummaryStatusFailed = null;
    private static final int LOW_BATTERY_THRESHOLD_PCT = 30;
    private static volatile Handler sConfigHandler = null;
    private static volatile Context sSystemContext = null;
    private static volatile Object sNmsRef = null;
    private static volatile Object sSummaryManagerRef = null;
    private static final long HISTORY_ELIG_CACHE_TTL_MS = 10 * 60_000L;
    private static final int HISTORY_ELIG_CACHE_MAX = 64;
    private static final ThreadLocal<Object> PENDING_ENQUEUE_RECORD = new ThreadLocal<>();
    private static final ThreadLocal<String> TRUSTED_ELIGIBLE_KEY = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> BYPASS_REMOTE_FALLBACK = new ThreadLocal<>();
    private static final ConcurrentHashMap<String, Long> CONFIRMED_HISTORY_ELIGIBLE =
            new ConcurrentHashMap<>();
    private static final Map<Object, String> CLOUD_CONVERSATION_BY_INPUT =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final ExecutorService REMOTE_SUMMARY_EXECUTOR =
            Executors.newFixedThreadPool(2);
    private static final Object REMOTE_IN_FLIGHT_LOCK = new Object();
    private static final ConcurrentHashMap<String, Long> IN_FLIGHT_REMOTE_SEQ =
            new ConcurrentHashMap<>();
    private static final java.util.HashMap<String, PendingRemoteRequest> PENDING_REMOTE_RESYNC =
            new java.util.HashMap<>();
    private static final AtomicLong REMOTE_REQ_SEQ = new AtomicLong(0L);

    private static final class PendingRemoteRequest {
        final Object summaryMgr;
        final String key;
        final String dedupKey;
        final String cloudConversation;
        final Object nmsCallback;
        final boolean allowLocalFallback;
        final Object origThis;
        final Object[] origArgs;
        long seq;

        PendingRemoteRequest(
                Object summaryMgr,
                String key,
                String dedupKey,
                String cloudConversation,
                Object nmsCallback,
                boolean allowLocalFallback,
                Object origThis,
                Object[] origArgs) {
            this.summaryMgr = summaryMgr;
            this.key = key;
            this.dedupKey = dedupKey;
            this.cloudConversation = cloudConversation;
            this.nmsCallback = nmsCallback;
            this.allowLocalFallback = allowLocalFallback;
            this.origThis = origThis;
            this.origArgs = origArgs;
        }
    }

    private static final String[] EXCLUDED_PKGS = new String[] {
            "android",
            "com.android.systemui",
            "com.android.phone",
            "com.samsung.android.incallui",
            "com.android.providers.downloads"
    };

    private static final String[] NOISE_CATEGORIES = new String[] {
            "transport",
            "call",
            "navigation",
            "alarm",
            "progress",
            "service",
            "status",
            "sys",
            "stopwatch",
            "workout",
            "location_sharing"
    };

    private static final String[] PLACEHOLDER_TEXTS = new String[] {
            "你收到了一条新消息",
            "您有一条新消息",
            "收到一条新消息",
            "发来一条消息",
            "new message"
    };

    private static final String[] OTP_KEYWORDS = new String[] {
            "验证码",
            "校验码",
            "动态码",
            "动态密码",
            "取件码",
            "提货码",
            "verification code",
            "security code",
            "one-time password"
    };

    private static volatile String[] sBlockKeywords = OTP_KEYWORDS;
    private static volatile Set<String> sHistoryPackages = createDefaultHistoryPackages();

    private SystemServerHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;

        // 1. Flip only NmRune.NM_SUPPORT_AI_NOTIFICATION_SUMMARY = true (keep NM_CHINA_FEATURE untouched)
        enableSummaryRune(cl);

        Class<?> nmsClass = XposedHelpers.findClassIfExists(
                "com.android.server.notification.NotificationManagerService", cl);
        Class<?> nsmClass = XposedHelpers.findClassIfExists(
                "com.android.server.notification.sec.summarize.NotiSummaryManager", cl);
        Class<?> inputClass = XposedHelpers.findClassIfExists(
                "com.android.server.notification.sec.summarize.NotiSummaryInput", cl);

        hookNmsLifecycle(cl, nmsClass);
        hookSettingsAndObserver(cl);
        hookScsResultConstructor(cl);
        hookSummaryManagerGates(cl, nsmClass);
        hookSummaryResultCallback(cl, "com.android.server.notification.NotificationManagerService$$ExternalSyntheticLambda10");
        hookSummaryDispatchLambda(cl, nsmClass, inputClass);
        hookSummarizabilityAndInput(cl, nmsClass, inputClass);
        hookEnqueueRunnable(cl);
        hookNotificationNudge(nmsClass);
    }

    private static void hookNmsLifecycle(ClassLoader cl, Class<?> nmsClass) {
        if (nmsClass == null) {
            HookEntry.logE("NotificationManagerService class not found", null);
            return;
        }
        try {
            XposedBridge.hookAllMethods(nmsClass, "init", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        enableSummaryRune(cl);
                    } catch (Throwable t) {
                        HookEntry.logE("NMS.init before failed", t);
                    }
                }
            });

            XposedHelpers.findAndHookMethod(nmsClass, "onStart", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        enableSummaryRune(cl);
                    } catch (Throwable t) {
                        HookEntry.logE("NMS.onStart before failed", t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object nms = param.thisObject;
                        Object summaryMgr = XposedHelpers.getObjectField(nms, "mNotiSummaryManager");
                        sNmsRef = nms;
                        sSummaryManagerRef = summaryMgr;
                        HookEntry.logI("NMS.onStart after: mNotiSummaryManager=" + (summaryMgr != null));
                        if (summaryMgr != null) {
                            hookSummaryTaskFromManager(summaryMgr, nmsClass);
                            applyAlarmDelaysForCooldown(summaryMgr, sCooldownSec);
                        }
                        ensureSummaryEnabledAndAccount(nms);
                        applyNotificationNudgeAllowlist(nms, sGoodNudgeNotiEnabled);
                        Context nmsCtx = (Context) XposedHelpers.callMethod(nms, "getContext");
                        initConfigSync(nmsCtx);
                    } catch (Throwable t) {
                        HookEntry.logE("NMS.onStart after failed", t);
                    }
                }
            });
        } catch (Throwable t) {
            HookEntry.logE("hookNmsLifecycle init failed", t);
        }
    }

    private static void hookSummaryTaskFromManager(Object summaryMgr, Class<?> nmsClass) {
        if (summaryMgr == null || SUMMARY_TASK_HOOKED.get()) {
            return;
        }
        try {
            Object task = XposedHelpers.getObjectField(summaryMgr, "mSummaryTask");
            if (task instanceof Runnable && SUMMARY_TASK_HOOKED.compareAndSet(false, true)) {
                final Class<?> taskCls = task.getClass();
                XposedHelpers.findAndHookMethod(taskCls, "run", new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            Object nms = findFieldValueByType(param.thisObject, nmsClass, "f$0");
                            if (nms != null) {
                                ensureSummaryEnabledAndAccount(nms);
                            }
                        } catch (Throwable t) {
                            HookEntry.logE("SummaryTask.run before failed", t);
                        }
                    }
                });
                HookEntry.logI("Hooked dynamic mSummaryTask class: " + taskCls.getName());
            }
        } catch (Throwable t) {
            HookEntry.logE("hookSummaryTaskFromManager failed", t);
        }
    }

    private static void hookSettingsAndObserver(ClassLoader cl) {
        // 2. Intercept Settings.Secure.getIntForUser for noti_intelligence_summarize_content -> 1
        try {
            XposedHelpers.findAndHookMethod(
                    Settings.Secure.class,
                    "getIntForUser",
                    ContentResolver.class,
                    String.class,
                    int.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (param.args != null && param.args.length >= 2
                                        && "noti_intelligence_summarize_content".equals(param.args[1])) {
                                    param.setResult(1);
                                }
                            } catch (Throwable t) {
                                HookEntry.logE("Settings.Secure.getIntForUser hook failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("Settings.Secure.getIntForUser init failed", t);
        }

        // Keep SettingsObserver summary flags & mWakeUpReceiver enabled in memory
        try {
            Class<?> obsCls = XposedHelpers.findClassIfExists(
                    "com.android.server.notification.NotificationManagerService$SettingsObserver", cl);
            if (obsCls != null) {
                XposedHelpers.findAndHookMethod(
                        obsCls,
                        "update",
                        Uri.class,
                        new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    Object nms = XposedHelpers.getObjectField(param.thisObject, "this$0");
                                    ensureSummaryEnabledAndAccount(nms);
                                } catch (Throwable t) {
                                    HookEntry.logE("SettingsObserver.update after failed", t);
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            HookEntry.logE("SettingsObserver hook init failed", t);
        }
    }

    private static void hookScsResultConstructor(ClassLoader cl) {
        // 3. Fix Hidden Trap #1: Result.safetyAttribute null -> JSONException in NotiSummarizer$1
        try {
            Class<?> resultCls = XposedHelpers.findClassIfExists(
                    "com.samsung.android.sdk.scs.ai.language.Result", cl);
            if (resultCls == null) {
                HookEntry.logE("SCS Result class not found", null);
                return;
            }
            XposedHelpers.findAndHookConstructor(
                    resultCls,
                    Bundle.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                String safety = (String) XposedHelpers.getObjectField(
                                        param.thisObject, "safetyAttribute");
                                if (safety == null || safety.trim().isEmpty()) {
                                    XposedHelpers.setObjectField(
                                            param.thisObject, "safetyAttribute", "{\"Blocked\":false}");
                                }
                                String content = (String) XposedHelpers.getObjectField(
                                        param.thisObject, "content");
                                if (content != null) {
                                    String trimmed = content.trim();
                                    if (!trimmed.equals(content)) {
                                        XposedHelpers.setObjectField(
                                                param.thisObject, "content", trimmed);
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE("Result.<init> after failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("hookScsResultConstructor init failed", t);
        }
    }

    private static void hookSummaryManagerGates(ClassLoader cl, Class<?> nsmClass) {
        if (nsmClass == null) {
            HookEntry.logE("NotiSummaryManager class not found", null);
            return;
        }
        try {
            // 4. Relax Phase 1 trigger gates in NotiSummaryManager & NotiSummarizer
            XposedHelpers.findAndHookMethod(nsmClass, "checkDeviceStateForSummary", String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (!sNotiSumEnabled) {
                                    param.setResult(Boolean.FALSE);
                                    return;
                                }
                                if (sRequireScreenOff && isScreenInteractive(param.thisObject)) {
                                    param.setResult(Boolean.FALSE);
                                    return;
                                }
                                if (!isDeviceHealthyForSummary(param.thisObject)) {
                                    param.setResult(Boolean.FALSE);
                                    return;
                                }
                                if (sCooldownSec > 0) {
                                    param.setResult(Boolean.TRUE);
                                    return;
                                }
                                Object alarmScheduler = XposedHelpers.getObjectField(
                                        param.thisObject, "mAlarmScheduler");
                                boolean isRequested = alarmScheduler != null
                                        && XposedHelpers.getBooleanField(alarmScheduler, "isRequested");
                                param.setResult(!isRequested);
                            } catch (Throwable t) {
                                HookEntry.logE("checkDeviceStateForSummary hook failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("checkDeviceStateForSummary hook init failed", t);
        }

        try {
            Class<?> screenRcv = XposedHelpers.findClassIfExists(
                    "com.android.server.notification.sec.summarize.NotiSummaryManager$ScreenStateReceiver",
                    cl);
            if (screenRcv != null) {
                XposedHelpers.findAndHookMethod(
                        screenRcv,
                        "onReceive",
                        Context.class,
                        Intent.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    Intent intent = param.args != null && param.args.length > 1
                                            ? (Intent) param.args[1]
                                            : null;
                                    String action = intent != null ? intent.getAction() : null;
                                    boolean isScreenOn = Intent.ACTION_SCREEN_ON.equals(action)
                                            || (action == null && isScreenInteractive(sSummaryManagerRef));
                                    if (!sNotiSumEnabled || (sRequireScreenOff && isScreenOn)) {
                                        if (sSummaryManagerRef != null) {
                                            cancelPendingSummaryAlarm(sSummaryManagerRef);
                                        }
                                        return;
                                    }
                                    // User explicitly disabled "Require Screen Off": keep pending alarm alive on screen on.
                                    param.setResult(null);
                                } catch (Throwable t) {
                                    HookEntry.logE("ScreenStateReceiver.onReceive hook failed", t);
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            HookEntry.logE("ScreenStateReceiver hook init failed", t);
        }

        try {
            Class<?> wakeRcv = XposedHelpers.findClassIfExists(
                    "com.android.server.notification.sec.summarize.NotiSummaryManager$WakeUpReceiver",
                    cl);
            if (wakeRcv != null) {
                XposedHelpers.findAndHookMethod(
                        wakeRcv,
                        "onReceive",
                        Context.class,
                        Intent.class,
                        new XC_MethodHook() {
                            @Override
                            protected void beforeHookedMethod(MethodHookParam param) {
                                try {
                                    if (!sConfigSyncedOnce && sSystemContext != null) {
                                        scheduleConfigSync(sSystemContext, false);
                                    }
                                    Object summaryMgr = sSummaryManagerRef;
                                    if (!sNotiSumEnabled
                                            || (sRequireScreenOff && isScreenInteractive(summaryMgr))
                                            || !isDeviceHealthyForSummary(summaryMgr)) {
                                        cancelPendingSummaryAlarm(summaryMgr);
                                        param.setResult(null);
                                        return;
                                    }
                                } catch (Throwable t) {
                                    HookEntry.logE("WakeUpReceiver.onReceive before failed", t);
                                }
                            }
                        });
            }
        } catch (Throwable t) {
            HookEntry.logE("WakeUpReceiver hook init failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(nsmClass, "requestAll", String.class, boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object summaryMgr = param.thisObject;
                                if (!sNotiSumEnabled) {
                                    cancelPendingSummaryAlarm(summaryMgr);
                                    param.setResult(null);
                                    return;
                                }
                                String key = param.args != null && param.args.length > 0
                                        ? (String) param.args[0]
                                        : null;
                                boolean isFirst = param.args != null && param.args.length > 1
                                        && Boolean.TRUE.equals(param.args[1]);
                                if (sRequireScreenOff && isScreenInteractive(summaryMgr)) {
                                    cancelPendingSummaryAlarm(summaryMgr);
                                    param.setResult(null);
                                    return;
                                }
                                if (!isDeviceHealthyForSummary(summaryMgr)) {
                                    cancelPendingSummaryAlarm(summaryMgr);
                                    param.setResult(null);
                                    return;
                                }
                                int cooldownSec = sCooldownSec;
                                Object nms = sNmsRef;
                                String trustedKey = TRUSTED_ELIGIBLE_KEY.get();
                                boolean alreadyVerified = key != null && key.equals(trustedKey);
                                if (nms != null && !alreadyVerified) {
                                    boolean eligible;
                                    if ("SCREEN_OFF".equals(key)) {
                                        eligible = hasPendingSummaryCandidate(nms);
                                    } else {
                                        Object nr = findRecordByKey(nms, key);
                                        eligible = nr == null || isEligibleCandidate(nms, nr);
                                    }
                                    if (!eligible) {
                                        param.setResult(null);
                                        return;
                                    }
                                }
                                if (cooldownSec <= 0) {
                                    if (!isAlarmRequested(summaryMgr)) {
                                        long delayMs = resolveNativeAlarmDelayMs(summaryMgr, isFirst);
                                        scheduleOrResetSummaryAlarm(summaryMgr, delayMs);
                                    }
                                    param.setResult(null);
                                    return;
                                }
                                scheduleOrResetSummaryAlarm(summaryMgr, cooldownSec * 1000L);
                                param.setResult(null);
                            } catch (Throwable t) {
                                HookEntry.logE("requestAll hook failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("requestAll hook init failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(nsmClass, "isFresh", Notification.class, long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                param.setResult(!sNotiSumEnabled);
                            } catch (Throwable t) {
                                HookEntry.logE("isFresh hook failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("isFresh hook init failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    "com.android.server.notification.sec.summarize.NotiSummarizer",
                    cl,
                    "detect",
                    String.class,
                    BiConsumer.class,
                    new XC_MethodHook() {
                        @Override
                        @SuppressWarnings("unchecked")
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                BiConsumer<Boolean, String> cb = (BiConsumer<Boolean, String>) param.args[1];
                                if (cb != null) {
                                    cb.accept(Boolean.TRUE, Locale.getDefault().getLanguage());
                                }
                                param.setResult(null);
                            } catch (Throwable t) {
                                HookEntry.logE("NotiSummarizer.detect hook failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NotiSummarizer.detect hook init failed", t);
        }
    }

    private static void hookSummaryResultCallback(ClassLoader cl, String candidateClassName) {
        if (RESULT_CALLBACK_HOOKED.get()) {
            return;
        }
        try {
            Class<?> cbCls = XposedHelpers.findClassIfExists(candidateClassName, cl);
            if (cbCls == null || !BiConsumer.class.isAssignableFrom(cbCls)) {
                return;
            }
            if (!RESULT_CALLBACK_HOOKED.compareAndSet(false, true)) {
                return;
            }
            XposedHelpers.findAndHookMethod(cbCls, "accept", Object.class, Object.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                Object success = param.args != null && param.args.length > 0
                                        ? param.args[0] : null;
                                Object text = param.args != null && param.args.length > 1
                                        ? param.args[1] : null;
                                if (!isSummaryCallbackSuccess(success)) {
                                    HookEntry.logI("Summary callback failed: status=" + success + ", reason=" + text);
                                }
                            } catch (Throwable t) {
                                HookEntry.logE("Summary result callback before failed", t);
                            }
                        }
                    });
            HookEntry.logI("Hooked summary result callback: " + cbCls.getName());
        } catch (Throwable t) {
            RESULT_CALLBACK_HOOKED.set(false);
            HookEntry.logE("hookSummaryResultCallback failed", t);
        }
    }

    private static boolean isSummaryCallbackSuccess(Object statusArg) {
        return Boolean.TRUE.equals(statusArg)
                || (statusArg != null && "SUCCESS".equals(statusArg.toString()));
    }

    private static Object resolveSummaryCallbackStatus(Object nmsCallback, boolean success) {
        if (!sSummaryStatusResolved && nmsCallback != null) {
            synchronized (SystemServerHook.class) {
                if (!sSummaryStatusResolved) {
                    try {
                        ClassLoader cbCl = nmsCallback.getClass().getClassLoader();
                        Class<?> statusCls = XposedHelpers.findClassIfExists(
                                "com.android.server.notification.sec.summarize.NotiSummaryStatus", cbCl);
                        if (statusCls != null && statusCls.isEnum()) {
                            Object okVal = null;
                            Object failVal = null;
                            Object firstErr = null;
                            Object[] constants = statusCls.getEnumConstants();
                            if (constants != null) {
                                for (Object c : constants) {
                                    if (!(c instanceof Enum<?>)) {
                                        continue;
                                    }
                                    String name = ((Enum<?>) c).name();
                                    if ("SUCCESS".equals(name)) {
                                        okVal = c;
                                    } else if ("ERROR_FAILED_OR_FILTERED".equals(name)) {
                                        failVal = c;
                                    } else if (firstErr == null && name.startsWith("ERROR_")) {
                                        firstErr = c;
                                    }
                                }
                            }
                            if (failVal == null) {
                                failVal = firstErr != null ? firstErr : okVal;
                            }
                            sSummaryStatusSuccess = okVal;
                            sSummaryStatusFailed = failVal;
                        }
                    } catch (Throwable t) {
                        HookEntry.logE("resolveSummaryCallbackStatus failed", t);
                    } finally {
                        sSummaryStatusResolved = true;
                    }
                }
            }
        }
        Object chosen = success ? sSummaryStatusSuccess : sSummaryStatusFailed;
        if (chosen != null) {
            return chosen;
        }
        return success ? Boolean.TRUE : Boolean.FALSE;
    }

    private static void invokeNmsSummaryCallback(
            Object nmsCallback, boolean success, String text) {
        if (nmsCallback == null) {
            return;
        }
        XposedHelpers.callMethod(
                nmsCallback, "accept", resolveSummaryCallbackStatus(nmsCallback, success), text);
    }

    private static boolean canHoldCompatibleFields(
            Class<?> cls, Class<?> nsmClass, Class<?> inputClass) {
        int nonPrimitive = 0;
        boolean canNsm = false;
        boolean canString = false;
        boolean canCallback = false;
        boolean canInput = inputClass == null;
        for (Field f : cls.getDeclaredFields()) {
            Class<?> ft = f.getType();
            if (ft.isPrimitive()) {
                continue;
            }
            nonPrimitive++;
            if (ft.isAssignableFrom(nsmClass)) {
                canNsm = true;
            }
            if (ft.isAssignableFrom(String.class)) {
                canString = true;
            }
            if (ft.isAssignableFrom(BiConsumer.class) || BiConsumer.class.isAssignableFrom(ft)) {
                canCallback = true;
            }
            if (inputClass != null && ft.isAssignableFrom(inputClass)) {
                canInput = true;
            }
        }
        return nonPrimitive >= 3 && canNsm && canString && canCallback && canInput;
    }

    private static java.util.List<Class<?>> resolveNotiSummaryDispatchLambdaClasses(
            ClassLoader cl, Class<?> nsmClass, Class<?> inputClass) {
        java.util.List<Class<?>> exact = new java.util.ArrayList<>();
        java.util.List<Class<?>> mergedCandidates = new java.util.ArrayList<>();
        if (nsmClass == null) {
            return exact;
        }
        String base = "com.android.server.notification.sec.summarize.NotiSummaryManager$$ExternalSyntheticLambda";
        for (int i = 0; i <= 24; i++) {
            Class<?> cls = XposedHelpers.findClassIfExists(base + i, cl);
            if (cls == null || !BiConsumer.class.isAssignableFrom(cls)) {
                continue;
            }
            boolean hasNsm = false;
            boolean hasString = false;
            boolean hasCallback = false;
            boolean hasInput = inputClass == null;
            for (Field f : cls.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (nsmClass.isAssignableFrom(ft)) {
                    hasNsm = true;
                } else if (ft == String.class) {
                    hasString = true;
                } else if (BiConsumer.class.isAssignableFrom(ft)) {
                    hasCallback = true;
                } else if (inputClass != null && inputClass.isAssignableFrom(ft)) {
                    hasInput = true;
                }
            }
            if (hasNsm && hasString && hasCallback && hasInput) {
                exact.add(cls);
            } else if (canHoldCompatibleFields(cls, nsmClass, inputClass)) {
                // R8 merges lambdas into a single class with widened Object fields ($r8$classId);
                // accept() safely narrows by runtime field values (NotiSummaryInput + nsm + BiConsumer).
                mergedCandidates.add(cls);
            }
        }
        if (!exact.isEmpty()) {
            return exact;
        }
        if (!mergedCandidates.isEmpty()) {
            return mergedCandidates;
        }
        Class<?> fallback = XposedHelpers.findClassIfExists(base + "0", cl);
        if (fallback != null) {
            exact.add(fallback);
        }
        return exact;
    }

    private static Object findFieldValueByType(Object instance, Class<?> expectedType, String fallbackField) {
        if (instance == null) {
            return null;
        }
        if (expectedType != null && expectedType != Object.class) {
            for (Field f : instance.getClass().getDeclaredFields()) {
                if (f.getType() != Object.class && expectedType.isAssignableFrom(f.getType())) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(instance);
                        if (val != null && val != instance) {
                            return val;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (fallbackField != null) {
            try {
                Object val = XposedHelpers.getObjectField(instance, fallbackField);
                if (val != null && val != instance
                        && (expectedType == null || expectedType.isInstance(val))) {
                    return val;
                }
            } catch (Throwable ignored) {
            }
        }
        if (expectedType != null) {
            for (Field f : instance.getClass().getDeclaredFields()) {
                if (!f.getType().isPrimitive() && f.getType().isAssignableFrom(expectedType)) {
                    try {
                        f.setAccessible(true);
                        Object val = f.get(instance);
                        if (val != null && val != instance && expectedType.isInstance(val)) {
                            return val;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        return null;
    }

    private static Object findSummaryInputFieldValue(Object instance, Class<?> inputClass) {
        Object val = findFieldValueByType(instance, inputClass, "f$2");
        if (val != null && val.getClass().getName().endsWith("NotiSummaryInput")) {
            return val;
        }
        if (instance != null) {
            for (Field f : instance.getClass().getDeclaredFields()) {
                if (f.getType().isPrimitive()) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object cand = f.get(instance);
                    if (cand != null && cand != instance
                            && cand.getClass().getName().endsWith("NotiSummaryInput")) {
                        return cand;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static void hookSummaryDispatchLambda(
            ClassLoader cl, Class<?> nsmClass, Class<?> inputClass) {
        try {
            // 4b. Route real notification summarization per sModelMode (Network & Hybrid)
            java.util.List<Class<?>> dispatchClasses =
                    resolveNotiSummaryDispatchLambdaClasses(cl, nsmClass, inputClass);
            if (dispatchClasses.isEmpty()) {
                HookEntry.logE("NotiSummaryManager dispatch lambda class not found", null);
                return;
            }
            for (Class<?> dispatchClass : dispatchClasses) {
                hookSingleDispatchLambda(cl, nsmClass, inputClass, dispatchClass);
            }
        } catch (Throwable t) {
            HookEntry.logE("hookSummaryDispatchLambda init failed", t);
        }
    }

    private static void hookSingleDispatchLambda(
            final ClassLoader cl,
            final Class<?> nsmClass,
            final Class<?> inputClass,
            final Class<?> dispatchClass) {
        try {
            HookEntry.logI("Hooked dispatch lambda candidate: " + dispatchClass.getName());
            XposedHelpers.findAndHookMethod(
                    dispatchClass,
                    "accept",
                    Object.class,
                    Object.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                if (Boolean.TRUE.equals(BYPASS_REMOTE_FALLBACK.get())) {
                                    return;
                                }
                                // 同一个 Lambda 类有多个分支；只有带 NotiSummaryInput 的分支才是“输入语种检测通过→发起摘要”
                                final Object summaryInput = findSummaryInputFieldValue(
                                        param.thisObject, inputClass);
                                if (summaryInput == null || !summaryInput.getClass().getName().endsWith("NotiSummaryInput")) {
                                    return;
                                }
                                Object okArg = param.args != null && param.args.length > 0
                                        ? param.args[0] : null;
                                if (!Boolean.TRUE.equals(okArg)) {
                                    return;
                                }
                                final Object nmsCallback = findFieldValueByType(
                                        param.thisObject, BiConsumer.class, "f$3");
                                if (nmsCallback != null && !RESULT_CALLBACK_HOOKED.get()) {
                                    hookSummaryResultCallback(cl, nmsCallback.getClass().getName());
                                }
                                if (!sNotiSumEnabled) {
                                    invokeNmsSummaryCallback(nmsCallback, false, "disabled");
                                    param.setResult(null);
                                    return;
                                }
                                final String mode = sModelMode;
                                if (!MODE_NETWORK.equals(mode) && !MODE_HYBRID.equals(mode)) {
                                    return;
                                }
                                final Object summaryMgr = findFieldValueByType(
                                        param.thisObject, nsmClass, "f$0");
                                final String key = (String) findFieldValueByType(
                                        param.thisObject, String.class, "f$1");
                                if (summaryMgr == null || nmsCallback == null) {
                                    return;
                                }
                                if (!isDeviceHealthyForSummary(summaryMgr, false)) {
                                    invokeNmsSummaryCallback(nmsCallback, false, "device state blocked");
                                    param.setResult(null);
                                    return;
                                }
                                final boolean allowLocalFallback = MODE_HYBRID.equals(mode);
                                final String cloudConv = resolveCloudConversation(summaryInput);
                                if (cloudConv == null || cloudConv.trim().isEmpty()) {
                                    if (allowLocalFallback) {
                                        return;
                                    }
                                    invokeNmsSummaryCallback(nmsCallback, false, "empty conversation");
                                    param.setResult(null);
                                    return;
                                }
                                final String dedupKey = resolveRemoteDedupKey(key);
                                final Object origThis = param.thisObject;
                                final Object[] origArgs = param.args != null
                                        ? param.args.clone() : new Object[0];
                                final long reqSeq;
                                if (!dedupKey.isEmpty()) {
                                    PendingRemoteRequest superseded = null;
                                    synchronized (REMOTE_IN_FLIGHT_LOCK) {
                                        if (IN_FLIGHT_REMOTE_SEQ.containsKey(dedupKey)) {
                                            superseded = PENDING_REMOTE_RESYNC.put(
                                                    dedupKey,
                                                    new PendingRemoteRequest(
                                                            summaryMgr,
                                                            key,
                                                            dedupKey,
                                                            cloudConv,
                                                            nmsCallback,
                                                            allowLocalFallback,
                                                            origThis,
                                                            origArgs));
                                            reqSeq = -1L;
                                        } else {
                                            reqSeq = REMOTE_REQ_SEQ.incrementAndGet();
                                            IN_FLIGHT_REMOTE_SEQ.put(dedupKey, reqSeq);
                                        }
                                    }
                                    if (reqSeq < 0L) {
                                        if (superseded != null) {
                                            try {
                                                invokeNmsSummaryCallback(
                                                        superseded.nmsCallback,
                                                        false,
                                                        "superseded_pending");
                                            } catch (Throwable ignored) {
                                            }
                                        }
                                        param.setResult(null);
                                        return;
                                    }
                                } else {
                                    reqSeq = REMOTE_REQ_SEQ.incrementAndGet();
                                }
                                param.setResult(null);
                                dispatchRemoteSummary(
                                        summaryMgr,
                                        key,
                                        dedupKey,
                                        reqSeq,
                                        cloudConv,
                                        nmsCallback,
                                        allowLocalFallback,
                                        origThis,
                                        origArgs);
                            } catch (Throwable t) {
                                HookEntry.logE("NotiSummaryManager dispatch lambda hook failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("hookSingleDispatchLambda failed for " + dispatchClass.getName(), t);
        }
    }

    private static void hookSummarizabilityAndInput(
            ClassLoader cl, Class<?> nmsClass, Class<?> inputClass) {
        // 5. Relax checkSummarizable with stacked-group aggregation & history
        try {
            Class<?> nrClass = XposedHelpers.findClassIfExists(
                    "com.android.server.notification.NotificationRecord", cl);
            if (nmsClass != null && nrClass != null && inputClass != null) {
                XposedHelpers.findAndHookMethod(nmsClass, "checkSummarizable", nrClass,
                        new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (!sNotiSumEnabled) {
                                param.setResult(null);
                                return;
                            }
                            if (sRequireScreenOff && isScreenInteractive(sSummaryManagerRef)) {
                                param.setResult(null);
                                return;
                            }
                            Object nr = param.args[0];
                            if (nr == null) {
                                return;
                            }
                            Object nms = param.thisObject;
                            CandidateEval eval = evaluateCandidate(nms, nr);
                            if (eval == null) {
                                param.setResult(null);
                                return;
                            }
                            if (eval.sbn != null && eval.sbn.getKey() != null) {
                                CONFIRMED_HISTORY_ELIGIBLE.remove(eval.sbn.getKey());
                            }

                            Context ctx = (Context) XposedHelpers.callMethod(nms, "getContext");
                            Object histMgr = XposedHelpers.getObjectField(nms, "mHistoryManager");
                            String pkg = eval.sbn.getPackageName();

                            if (eval.isGroup) {
                                String nrKey = eval.sbn.getKey();
                                for (Object sib : eval.siblings) {
                                    StatusBarNotification sibSbn = (StatusBarNotification)
                                            XposedHelpers.getObjectField(sib, "sbn");
                                    if (sibSbn != null && !nrKey.equals(sibSbn.getKey())) {
                                        XposedHelpers.setObjectField(sib, "mSummarization", null);
                                    }
                                }

                                Object input = createNotiSummaryInput(
                                        inputClass, ctx, histMgr, eval.sbn);
                                if (input != null) {
                                    XposedHelpers.setObjectField(input, "conversations", eval.lines);
                                    XposedHelpers.setObjectField(input, "type", "group");
                                    XposedHelpers.setIntField(input, "length", eval.totalLen);
                                    XposedHelpers.setIntField(input, "count", eval.lines.size());
                                    cacheCloudConversation(input, histMgr, eval);
                                }
                                param.setResult(input);
                                return;
                            }

                            Object input = createNotiSummaryInput(
                                    inputClass, ctx, histMgr, eval.sbn);
                            if (input != null) {
                                XposedHelpers.setObjectField(
                                        input, "conversations", new ArrayList<>(eval.lines));
                                XposedHelpers.setObjectField(
                                        input, "type", eval.lines.size() >= 2 ? "group" : "direct");
                                XposedHelpers.setIntField(input, "length", eval.totalLen);
                                XposedHelpers.setIntField(input, "count", eval.lines.size());
                                cacheCloudConversation(input, histMgr, eval);
                            }
                            param.setResult(input);
                        } catch (Throwable t) {
                            HookEntry.logE("checkSummarizable hook failed", t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            HookEntry.logE("checkSummarizable hook init failed", t);
        }

        // 5b. Attach synced custom prompt template & cloud context to NotiSummaryInput JSON
        try {
            if (inputClass != null) {
                XposedHelpers.findAndHookMethod(inputClass, "get", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object result = param.getResult();
                            if (!(result instanceof String)) {
                                return;
                            }
                            String prompt = sPromptTemplate;
                            String cloudConv = !MODE_LOCAL.equals(sModelMode)
                                    ? CLOUD_CONVERSATION_BY_INPUT.get(param.thisObject)
                                    : null;
                            boolean hasPrompt = prompt != null && !prompt.trim().isEmpty();
                            boolean hasCloudConv = cloudConv != null && !cloudConv.trim().isEmpty();
                            if (!hasPrompt && !hasCloudConv) {
                                return;
                            }
                            JSONObject obj = new JSONObject((String) result);
                            if (hasPrompt) {
                                obj.put("promptTemplate", prompt);
                            }
                            if (hasCloudConv) {
                                obj.put("cloudConversation", cloudConv);
                            }
                            param.setResult(obj.toString());
                        } catch (Throwable t) {
                            HookEntry.logE("NotiSummaryInput.get hook failed", t);
                        }
                    }
                });
            }
        } catch (Throwable t) {
            HookEntry.logE("NotiSummaryInput.get hook init failed", t);
        }
    }

    private static Object createNotiSummaryInput(
            Class<?> inputClass, Context ctx, Object histMgr, StatusBarNotification sbn)
            throws Exception {
        java.lang.reflect.Method method = sSummaryInputFromMethod;
        int arity = sSummaryInputFromArity;
        if (method == null) {
            java.lang.reflect.Method found = null;
            int foundArity = 0;
            try {
                found = inputClass.getDeclaredMethod("from", Context.class, StatusBarNotification.class);
                foundArity = 2;
            } catch (NoSuchMethodException ignored) {
            }
            if (found == null && histMgr != null) {
                try {
                    found = inputClass.getDeclaredMethod(
                            "from", Context.class, histMgr.getClass(), StatusBarNotification.class);
                    foundArity = 3;
                } catch (NoSuchMethodException ignored) {
                }
            }
            if (found == null) {
                for (java.lang.reflect.Method cand : inputClass.getDeclaredMethods()) {
                    if (!"from".equals(cand.getName())
                            || !java.lang.reflect.Modifier.isStatic(cand.getModifiers())) {
                        continue;
                    }
                    Class<?>[] params = cand.getParameterTypes();
                    if (params.length == 2
                            && params[0].isAssignableFrom(Context.class)
                            && params[1].isAssignableFrom(StatusBarNotification.class)) {
                        found = cand;
                        foundArity = 2;
                        break;
                    }
                    if (params.length == 3
                            && params[0].isAssignableFrom(Context.class)
                            && (histMgr == null || params[1].isAssignableFrom(histMgr.getClass()))
                            && params[2].isAssignableFrom(StatusBarNotification.class)) {
                        found = cand;
                        foundArity = 3;
                    }
                }
            }
            if (found != null) {
                found.setAccessible(true);
                method = found;
                arity = foundArity;
                sSummaryInputFromMethod = method;
                sSummaryInputFromArity = arity;
            }
        }
        if (method == null) {
            throw new NoSuchMethodError(inputClass.getName() + ".from(Context, [HistoryManager], StatusBarNotification)");
        }
        return arity == 2
                ? method.invoke(null, ctx, sbn)
                : method.invoke(null, ctx, histMgr, sbn);
    }

    private static void hookEnqueueRunnable(ClassLoader cl) {
        // 6. Schedule non-MessagingStyle / non-"msg" notifications (e.g., QQ BigTextStyle)
        try {
            Class<?> enqueueRunnableCls = XposedHelpers.findClassIfExists(
                    "com.android.server.notification.NotificationManagerService$EnqueueNotificationRunnable",
                    cl);
            if (enqueueRunnableCls == null) {
                HookEntry.logE("EnqueueNotificationRunnable class not found", null);
                return;
            }
            XposedBridge.hookAllConstructors(enqueueRunnableCls, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                try {
                    if (!sNotiSumEnabled) {
                        return;
                    }
                    Object nms = XposedHelpers.getObjectField(param.thisObject, "this$0");
                    Object nr = XposedHelpers.getObjectField(param.thisObject, "r");
                    if (nms == null || nr == null) {
                        return;
                    }
                    StatusBarNotification sbn =
                            (StatusBarNotification) XposedHelpers.getObjectField(nr, "sbn");
                    if (sbn == null || sbn.getNotification() == null) {
                        return;
                    }
                    Notification n = sbn.getNotification();
                    String enqueueKey = sbn.getKey();
                    if (enqueueKey != null && !hasActiveUnsummarizedRecordInNms(nms, enqueueKey)) {
                        CONFIRMED_HISTORY_ELIGIBLE.remove(enqueueKey);
                    }
                    String template = n.extras != null
                            ? n.extras.getString(Notification.EXTRA_TEMPLATE)
                            : null;
                    boolean nativeEligible = Notification.MessagingStyle.class.getName().equals(template)
                            || "msg".equals(n.category);
                    if (nativeEligible) {
                        return;
                    }
                    if (XposedHelpers.getObjectField(nr, "mSummarization") != null) {
                        return;
                    }
                    if (isNoiseNotification(sbn)) {
                        return;
                    }
                    ensureSummaryEnabledAndAccount(nms);
                    if (!sConfigSyncedOnce && sSystemContext != null) {
                        scheduleConfigSync(sSystemContext, false);
                    }
                    Object summaryMgr = XposedHelpers.getObjectField(nms, "mNotiSummaryManager");
                    if (summaryMgr == null) {
                        return;
                    }
                    String key = sbn.getKey();
                    if (sRequireScreenOff && isScreenInteractive(summaryMgr)) {
                        return;
                    }
                    boolean canSchedule = Boolean.TRUE.equals(XposedHelpers.callMethod(
                            summaryMgr, "checkDeviceStateForSummary", key));
                    if (canSchedule && isEligibleCandidate(nms, nr)) {
                        Object prevPending = PENDING_ENQUEUE_RECORD.get();
                        String prevTrusted = TRUSTED_ELIGIBLE_KEY.get();
                        PENDING_ENQUEUE_RECORD.set(nr);
                        TRUSTED_ELIGIBLE_KEY.set(key);
                        try {
                            XposedHelpers.callMethod(summaryMgr, "requestAll", key, false);
                        } finally {
                            if (prevPending != null) {
                                PENDING_ENQUEUE_RECORD.set(prevPending);
                            } else {
                                PENDING_ENQUEUE_RECORD.remove();
                            }
                            if (prevTrusted != null) {
                                TRUSTED_ELIGIBLE_KEY.set(prevTrusted);
                            } else {
                                TRUSTED_ELIGIBLE_KEY.remove();
                            }
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.logE("EnqueueNotificationRunnable hook failed", t);
                }
            }
        });
        } catch (Throwable t) {
            HookEntry.logE("hookEnqueueRunnable init failed", t);
        }
    }

    private static void enableSummaryRune(ClassLoader cl) {
        try {
            Class<?> nmRune = XposedHelpers.findClass("com.android.server.notification.NmRune", cl);
            XposedHelpers.setStaticBooleanField(nmRune, "NM_SUPPORT_AI_NOTIFICATION_SUMMARY", true);
            if (RUNE_ENABLED_LOGGED.compareAndSet(false, true)) {
                HookEntry.logI("Set NmRune.NM_SUPPORT_AI_NOTIFICATION_SUMMARY = true");
            }
        } catch (Throwable t) {
            HookEntry.logE("enableSummaryRune failed", t);
        }
    }

    private static void initConfigSync(Context ctx) {
        if (ctx == null) {
            return;
        }
        Context appCtx = ctx.getApplicationContext();
        final Context targetCtx = appCtx != null ? appCtx : ctx;
        sSystemContext = targetCtx;
        if (!CONFIG_SYNC_INITIALIZED.compareAndSet(false, true)) {
            return;
        }
        try {
            HandlerThread thread = new HandlerThread("UnlockAiConfigSync");
            thread.start();
            final Handler handler = new Handler(thread.getLooper());
            sConfigHandler = handler;

            ContentObserver observer = new ContentObserver(handler) {
                @Override
                public void onChange(boolean selfChange, Uri uri) {
                    try {
                        scheduleConfigSync(targetCtx, true);
                    } catch (Throwable t) {
                        HookEntry.logE("Config ContentObserver onChange failed", t);
                    }
                }
            };
            targetCtx.getContentResolver().registerContentObserver(CONFIG_URI, true, observer);
            targetCtx.getContentResolver().registerContentObserver(GOODNUDGE_CONFIG_URI, true, observer);

            IntentFilter receiverFilter = new IntentFilter();
            receiverFilter.addAction(Intent.ACTION_USER_UNLOCKED);
            receiverFilter.addAction(Intent.ACTION_SCREEN_ON);
            receiverFilter.addAction(Intent.ACTION_SCREEN_OFF);
            targetCtx.registerReceiver(new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    try {
                        String action = intent != null ? intent.getAction() : null;
                        if (Intent.ACTION_USER_UNLOCKED.equals(action)) {
                            scheduleConfigSync(targetCtx, true);
                        } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                            handleScreenStateChange(false);
                        } else if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                            handleScreenStateChange(true);
                        }
                    } catch (Throwable t) {
                        HookEntry.logE("Config/Screen BroadcastReceiver onReceive failed", t);
                    }
                }
            }, receiverFilter, null, handler);

            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    syncConfigOnBackground(targetCtx);
                }
            }, 5000L);
            HookEntry.logI("Initialized UnlockAI config sync observer");
        } catch (Throwable t) {
            CONFIG_SYNC_INITIALIZED.set(false);
            HookEntry.logE("initConfigSync failed", t);
        }
    }

    private static void scheduleConfigSync(final Context ctx, boolean force) {
        Handler handler = sConfigHandler;
        if (handler == null || ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!force && (now - sLastSyncAttemptMs) < CONFIG_SYNC_THROTTLE_MS) {
            return;
        }
        sLastSyncAttemptMs = now;
        handler.post(new Runnable() {
            @Override
            public void run() {
                syncConfigOnBackground(ctx);
            }
        });
    }

    private static void syncConfigOnBackground(Context ctx) {
        try {
            UserManager um = ctx.getSystemService(UserManager.class);
            if (um != null && !um.isUserUnlocked()) {
                return;
            }
            syncGoodNudgeConfigOnBackground(ctx);
            Bundle res = ctx.getContentResolver().call(CONFIG_URI, CONFIG_METHOD_GET, null, null);
            if (res == null) {
                return;
            }
            boolean enabled = res.getBoolean("enabled", true);
            boolean screenOff = res.getBoolean("require_screen_off", false);
            int cooldown = res.getInt("cooldown_sec", 0);
            int singleMinChars = res.getInt("single_min_chars", SINGLE_MIN_TEXT_LEN);
            if (singleMinChars < 10 || singleMinChars > 500) {
                singleMinChars = SINGLE_MIN_TEXT_LEN;
            }
            String[] blockKeywords = sBlockKeywords;
            if (res.containsKey("block_keywords")) {
                String blockRaw = res.getString("block_keywords", "");
                blockKeywords = parseBlockKeywords(blockRaw);
            }
            Set<String> historyPackages = sHistoryPackages;
            if (res.containsKey("history_packages")) {
                String historyRaw = res.getString("history_packages", "");
                historyPackages = parseHistoryPackages(historyRaw);
            }
            String prompt = res.getString("prompt_template", "");
            if (prompt == null) {
                prompt = "";
            }
            String rawMode = res.getString("model_mode", MODE_LOCAL);
            String modelMode = normalizeModelMode(rawMode);
            int timeoutSec = res.getInt("hybrid_timeout_sec", DEFAULT_HYBRID_TIMEOUT_SEC);
            if (timeoutSec < 5 || timeoutSec > 120) {
                timeoutSec = DEFAULT_HYBRID_TIMEOUT_SEC;
            }
            int prevCooldown = sCooldownSec;
            boolean filterChanged = (sSingleMinTextLen != singleMinChars)
                    || !Arrays.equals(sBlockKeywords, blockKeywords)
                    || !Objects.equals(sHistoryPackages, historyPackages);
            sNotiSumEnabled = enabled;
            sRequireScreenOff = screenOff;
            sCooldownSec = cooldown;
            sSingleMinTextLen = singleMinChars;
            sBlockKeywords = blockKeywords;
            sHistoryPackages = historyPackages;
            sPromptTemplate = prompt;
            sModelMode = modelMode;
            sHybridTimeoutSec = timeoutSec;
            sConfigSyncedOnce = true;
            if (!enabled || filterChanged) {
                CONFIRMED_HISTORY_ELIGIBLE.clear();
            }
            onConfigUpdated(enabled, screenOff, prevCooldown, cooldown);
            HookEntry.logI("Config synced: enabled=" + enabled
                    + ", requireScreenOff=" + screenOff
                    + ", cooldownSec=" + cooldown
                    + ", singleMinChars=" + singleMinChars
                    + ", blockKeywords=" + blockKeywords.length
                    + ", historyApps=" + historyPackages.size()
                    + ", promptLen=" + prompt.length()
                    + ", modelMode=" + modelMode
                    + ", hybridTimeoutSec=" + timeoutSec);
        } catch (Throwable t) {
            HookEntry.logE("Config sync failed", t);
        }
    }

    private static void applyAlarmDelaysForCooldown(Object summaryMgr, int cooldownSec) {
        if (summaryMgr == null) {
            return;
        }
        try {
            Object alarmScheduler = XposedHelpers.getObjectField(summaryMgr, "mAlarmScheduler");
            if (alarmScheduler == null) {
                return;
            }
            long firstDelay = cooldownSec > 0 ? cooldownSec * 1000L : DEFAULT_ALARM_FIRST_DELAY_MS;
            long interval = cooldownSec > 0 ? cooldownSec * 1000L : DEFAULT_ALARM_INTERVAL_MS;
            XposedHelpers.setLongField(alarmScheduler, "ALARM_FIRST_DELAY", firstDelay);
            XposedHelpers.setLongField(alarmScheduler, "ALARM_INTERVAL", interval);
        } catch (Throwable t) {
            HookEntry.logE("applyAlarmDelaysForCooldown failed", t);
        }
    }

    private static void scheduleOrResetSummaryAlarm(Object summaryMgr, long delayMs) {
        if (summaryMgr == null) {
            return;
        }
        try {
            Object alarmScheduler = XposedHelpers.getObjectField(summaryMgr, "mAlarmScheduler");
            if (alarmScheduler == null) {
                return;
            }
            AlarmManager am = (AlarmManager) XposedHelpers.getObjectField(
                    alarmScheduler, "mAlarmManager");
            Context ctx = (Context) XposedHelpers.getObjectField(alarmScheduler, "mContext");
            if (am == null || ctx == null) {
                return;
            }
            long triggerAt = System.currentTimeMillis() + Math.max(200L, delayMs);
            Intent intent = new Intent(ACTION_SUMMARY_ALARM).setPackage("android");
            PendingIntent pi = PendingIntent.getBroadcast(
                    ctx,
                    ALARM_REQ_CODE,
                    intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi);
            XposedHelpers.setBooleanField(alarmScheduler, "isRequested", true);
        } catch (Throwable t) {
            HookEntry.logE("scheduleOrResetSummaryAlarm failed", t);
        }
    }

    private static void onConfigUpdated(
            final boolean enabled, final boolean screenOff, final int prevCooldown, final int newCooldown) {
        final Object summaryMgr = sSummaryManagerRef;
        final Object nms = sNmsRef;
        if (summaryMgr == null) {
            return;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    applyAlarmDelaysForCooldown(summaryMgr, newCooldown);
                    if (!enabled) {
                        cancelPendingSummaryAlarm(summaryMgr);
                        return;
                    }
                    if (screenOff && isScreenInteractive(summaryMgr)) {
                        cancelPendingSummaryAlarm(summaryMgr);
                        return;
                    }
                    if (prevCooldown != newCooldown && isAlarmRequested(summaryMgr)) {
                        if (nms != null
                                && isDeviceHealthyForSummary(summaryMgr)
                                && hasPendingSummaryCandidate(nms)) {
                            long delayMs = newCooldown > 0
                                    ? newCooldown * 1000L
                                    : resolveNativeAlarmDelayMs(summaryMgr, true);
                            scheduleOrResetSummaryAlarm(summaryMgr, delayMs);
                        } else {
                            cancelPendingSummaryAlarm(summaryMgr);
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.logE("onConfigUpdated task failed", t);
                }
            }
        };
        postOnSummaryHandler(summaryMgr, task, 0L);
    }

    private static void postOnSummaryHandler(Object summaryMgr, Runnable task, long delayMs) {
        try {
            Object hObj = XposedHelpers.getObjectField(summaryMgr, "mHandler");
            if (hObj instanceof Handler) {
                Handler nsmHandler = (Handler) hObj;
                if (delayMs > 0L) {
                    nsmHandler.postDelayed(task, delayMs);
                } else {
                    nsmHandler.post(task);
                }
                return;
            }
        } catch (Throwable t) {
            HookEntry.logE("postOnSummaryHandler failed", t);
        }
        task.run();
    }

    private static boolean isScreenInteractive(Object summaryMgr) {
        try {
            PowerManager pm = null;
            if (summaryMgr != null) {
                Object pmObj = XposedHelpers.getObjectField(summaryMgr, "mPowerManager");
                if (pmObj instanceof PowerManager) {
                    pm = (PowerManager) pmObj;
                }
            }
            if (pm == null && sSystemContext != null) {
                pm = sSystemContext.getSystemService(PowerManager.class);
            }
            return pm != null && pm.isInteractive();
        } catch (Throwable t) {
            HookEntry.logE("isScreenInteractive check failed", t);
            return false;
        }
    }

    private static boolean isAlarmRequested(Object summaryMgr) {
        if (summaryMgr == null) {
            return false;
        }
        try {
            Object alarmScheduler = XposedHelpers.getObjectField(summaryMgr, "mAlarmScheduler");
            return alarmScheduler != null
                    && XposedHelpers.getBooleanField(alarmScheduler, "isRequested");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void cancelPendingSummaryAlarm(Object summaryMgr) {
        if (summaryMgr == null) {
            return;
        }
        try {
            Object hObj = getObjectFieldOrNull(summaryMgr, "mHandler");
            Object taskObj = getObjectFieldOrNull(summaryMgr, "mSummaryTask");
            if (hObj instanceof Handler && taskObj instanceof Runnable) {
                ((Handler) hObj).removeCallbacks((Runnable) taskObj);
            }
            Object alarmScheduler = getObjectFieldOrNull(summaryMgr, "mAlarmScheduler");
            if (alarmScheduler == null) {
                return;
            }
            tryInvokeZeroArgCancel(alarmScheduler);
            AlarmManager am = (AlarmManager) getObjectFieldOrNull(alarmScheduler, "mAlarmManager");
            Context ctx = (Context) getObjectFieldOrNull(alarmScheduler, "mContext");
            if (ctx == null) {
                ctx = sSystemContext;
            }
            if (am == null && ctx != null) {
                am = ctx.getSystemService(AlarmManager.class);
            }
            if (am != null && ctx != null) {
                Intent intent = new Intent(ACTION_SUMMARY_ALARM).setPackage("android");
                int[] flagsToCancel = new int[] {
                        PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE,
                        PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_MUTABLE
                };
                for (int flags : flagsToCancel) {
                    try {
                        PendingIntent pi = PendingIntent.getBroadcast(ctx, ALARM_REQ_CODE, intent, flags);
                        if (pi != null) {
                            am.cancel(pi);
                            pi.cancel();
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            XposedHelpers.setBooleanField(alarmScheduler, "isRequested", false);
        } catch (Throwable t) {
            HookEntry.logE("cancelPendingSummaryAlarm failed", t);
        }
    }

    private static void tryInvokeZeroArgCancel(Object alarmScheduler) {
        for (String name : new String[] { "cancel", "cancelAlarm", "reset" }) {
            try {
                java.lang.reflect.Method m = alarmScheduler.getClass().getDeclaredMethod(name);
                m.setAccessible(true);
                m.invoke(alarmScheduler);
                return;
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
            }
        }
    }

    private static long resolveNativeAlarmDelayMs(Object summaryMgr, boolean isFirst) {
        long fallback = isFirst ? DEFAULT_ALARM_FIRST_DELAY_MS : DEFAULT_ALARM_INTERVAL_MS;
        if (summaryMgr == null) {
            return fallback;
        }
        try {
            Object alarmScheduler = getObjectFieldOrNull(summaryMgr, "mAlarmScheduler");
            if (alarmScheduler != null) {
                Object val = getObjectFieldOrNull(
                        alarmScheduler, isFirst ? "ALARM_FIRST_DELAY" : "ALARM_INTERVAL");
                if (val instanceof Number) {
                    long delay = ((Number) val).longValue();
                    if (delay > 0L) {
                        return delay;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return fallback;
    }

    private static Context resolveSummaryContext(Object summaryMgr) {
        if (summaryMgr != null) {
            Object alarmScheduler = getObjectFieldOrNull(summaryMgr, "mAlarmScheduler");
            Object ctxObj = alarmScheduler != null ? getObjectFieldOrNull(alarmScheduler, "mContext") : null;
            if (ctxObj instanceof Context) {
                return (Context) ctxObj;
            }
        }
        if (sSystemContext != null) {
            return sSystemContext;
        }
        if (sNmsRef != null) {
            try {
                Object ctxObj = XposedHelpers.callMethod(sNmsRef, "getContext");
                if (ctxObj instanceof Context) {
                    return (Context) ctxObj;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static PowerManager resolvePowerManager(Object summaryMgr) {
        if (summaryMgr != null) {
            Object pmObj = getObjectFieldOrNull(summaryMgr, "mPowerManager");
            if (pmObj instanceof PowerManager) {
                return (PowerManager) pmObj;
            }
        }
        Context ctx = resolveSummaryContext(summaryMgr);
        return ctx != null ? ctx.getSystemService(PowerManager.class) : null;
    }

    private static Object getObjectFieldOrNull(Object target, String fieldName) {
        if (target == null) {
            return null;
        }
        try {
            return XposedHelpers.getObjectField(target, fieldName);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static boolean isNativeLimiterBlocked(Object summaryMgr) {
        if (summaryMgr == null) {
            return false;
        }
        try {
            Object limit = getObjectFieldOrNull(summaryMgr, "mLimit");
            if (limit != null) {
                return Boolean.TRUE.equals(XposedHelpers.callMethod(limit, "isLimited"));
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isDeviceHealthyForSummary(Object summaryMgr) {
        return isDeviceHealthyForSummary(summaryMgr, MODE_LOCAL.equals(sModelMode));
    }

    private static boolean isDeviceHealthyForSummary(
            Object summaryMgr, boolean checkNativeLimiter) {
        try {
            PowerManager pm = resolvePowerManager(summaryMgr);
            if (pm != null) {
                if (pm.isPowerSaveMode()) {
                    return false;
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                        && pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) {
                    return false;
                }
            }
            if (checkNativeLimiter && isNativeLimiterBlocked(summaryMgr)) {
                return false;
            }
            Context ctx = resolveSummaryContext(summaryMgr);
            if (ctx != null) {
                Intent batteryIntent = ctx.registerReceiver(
                        null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
                if (batteryIntent != null) {
                    int plugged = batteryIntent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                    int status = batteryIntent.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                    boolean isCharging = plugged != 0
                            || status == BatteryManager.BATTERY_STATUS_CHARGING
                            || status == BatteryManager.BATTERY_STATUS_FULL;
                    boolean systemLow = batteryIntent.getBooleanExtra(
                            BatteryManager.EXTRA_BATTERY_LOW, false);
                    int level = batteryIntent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                    int scale = batteryIntent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                    int pct = (level >= 0 && scale > 0) ? (level * 100 / scale) : -1;
                    if (!isCharging && (systemLow || (pct >= 0 && pct <= LOW_BATTERY_THRESHOLD_PCT))) {
                        return false;
                    }
                }
            }
            return true;
        } catch (Throwable t) {
            HookEntry.logE("isDeviceHealthyForSummary failed", t);
            return true;
        }
    }

    private static boolean hasPendingSummaryCandidate(Object nms) {
        if (nms == null) {
            return false;
        }
        List<Object> snapshot = snapshotNotificationList(nms);
        for (Object nr : snapshot) {
            if (isEligibleCandidate(nms, nr)) {
                return true;
            }
        }
        return false;
    }

    private static Object findRecordByKey(Object nms, String key) {
        if (nms == null || key == null) {
            return null;
        }
        try {
            Object pendingNr = PENDING_ENQUEUE_RECORD.get();
            if (pendingNr != null) {
                StatusBarNotification pendingSbn =
                        (StatusBarNotification) XposedHelpers.getObjectField(pendingNr, "sbn");
                if (pendingSbn != null && key.equals(pendingSbn.getKey())) {
                    return pendingNr;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object enqObj = XposedHelpers.getObjectField(nms, "mEnqueuedNotifications");
            if (enqObj instanceof List<?>) {
                List<?> enq = (List<?>) enqObj;
                for (int i = enq.size() - 1; i >= 0; i--) {
                    Object nr;
                    try {
                        nr = enq.get(i);
                    } catch (IndexOutOfBoundsException ignored) {
                        continue;
                    }
                    if (nr == null) {
                        continue;
                    }
                    StatusBarNotification sbn =
                            (StatusBarNotification) XposedHelpers.getObjectField(nr, "sbn");
                    if (sbn != null && key.equals(sbn.getKey())) {
                        return nr;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object mapObj = XposedHelpers.getObjectField(nms, "mNotificationsByKey");
            if (mapObj instanceof java.util.Map<?, ?>) {
                Object nr = ((java.util.Map<?, ?>) mapObj).get(key);
                if (nr != null) {
                    return nr;
                }
            }
        } catch (Throwable ignored) {
        }
        for (Object nr : snapshotNotificationList(nms)) {
            try {
                StatusBarNotification sbn =
                        (StatusBarNotification) XposedHelpers.getObjectField(nr, "sbn");
                if (sbn != null && key.equals(sbn.getKey())) {
                    return nr;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static boolean isEligibleCandidate(Object nms, Object nr) {
        return isRecordEligibleForSummary(nms, nr);
    }

    private static boolean hasActiveUnsummarizedRecordInNms(Object nms, String key) {
        if (nms == null || key == null) {
            return false;
        }
        try {
            Object mapObj = XposedHelpers.getObjectField(nms, "mNotificationsByKey");
            if (mapObj instanceof java.util.Map<?, ?>) {
                Object existing = ((java.util.Map<?, ?>) mapObj).get(key);
                return existing != null
                        && XposedHelpers.getObjectField(existing, "mSummarization") == null;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void markConfirmedHistoryEligible(String key) {
        if (key == null || key.isEmpty()) {
            return;
        }
        if (CONFIRMED_HISTORY_ELIGIBLE.size() >= HISTORY_ELIG_CACHE_MAX) {
            CONFIRMED_HISTORY_ELIGIBLE.clear();
        }
        CONFIRMED_HISTORY_ELIGIBLE.put(key, SystemClock.elapsedRealtime());
    }

    private static boolean canReuseConfirmedHistoryEligible(Object nms, Object nr, String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        Long ts = CONFIRMED_HISTORY_ELIGIBLE.get(key);
        if (ts == null) {
            return false;
        }
        if ((SystemClock.elapsedRealtime() - ts) > HISTORY_ELIG_CACHE_TTL_MS) {
            CONFIRMED_HISTORY_ELIGIBLE.remove(key, ts);
            return false;
        }
        if (PENDING_ENQUEUE_RECORD.get() == nr && !hasActiveUnsummarizedRecordInNms(nms, key)) {
            CONFIRMED_HISTORY_ELIGIBLE.remove(key, ts);
            return false;
        }
        return true;
    }

    private static boolean isRecordEligibleForSummary(Object nms, Object nr) {
        if (nms == null || nr == null) {
            return false;
        }
        try {
            if (XposedHelpers.getObjectField(nr, "mSummarization") != null) {
                return false;
            }
            StatusBarNotification sbn =
                    (StatusBarNotification) XposedHelpers.getObjectField(nr, "sbn");
            if (isNoiseNotification(sbn)) {
                return false;
            }
            if (!isSummaryAllowedBySystemSettings(nms, sbn)) {
                return false;
            }

            List<Object> siblings = collectGroupSiblings(nms, nr);
            if (siblings.size() >= 2) {
                if (!isTopRepresentative(nr, siblings)) {
                    return false;
                }
                sortRecordsChronologically(siblings);
                ArrayList<String> liveGroupLines = new ArrayList<>();
                boolean hasHistorySib = false;
                for (Object sib : siblings) {
                    StatusBarNotification sibSbn = (StatusBarNotification)
                            XposedHelpers.getObjectField(sib, "sbn");
                    if (sibSbn == null) {
                        continue;
                    }
                    if (isHistoryPackageEnabled(sibSbn.getPackageName())) {
                        hasHistorySib = true;
                    }
                    appendUniqueLines(liveGroupLines, extractLiveLinesWithoutHistory(sibSbn));
                }
                trimToRecent(liveGroupLines, MAX_GROUP_ITEMS);
                int liveGroupLen = computeLinesLength(liveGroupLines);
                if (liveGroupLen >= GROUP_MIN_TOTAL_LEN && !liveGroupLines.isEmpty()) {
                    return true;
                }
                return hasHistorySib && evaluateCandidate(nms, nr) != null;
            }

            List<String> liveLines = extractLiveLinesWithoutHistory(sbn);
            int liveLen = computeLinesLength(liveLines);
            String pkg = sbn.getPackageName();
            String key = sbn.getKey();
            boolean historyEnabled = isHistoryPackageEnabled(pkg);

            if (liveLines.size() >= 2 || (liveLen >= sSingleMinTextLen && !liveLines.isEmpty())) {
                if (historyEnabled) {
                    markConfirmedHistoryEligible(key);
                }
                return true;
            }
            if (!historyEnabled) {
                return false;
            }
            if (canReuseConfirmedHistoryEligible(nms, nr, key)) {
                return true;
            }

            Object histMgr = XposedHelpers.getObjectField(nms, "mHistoryManager");
            List<String> histLines = extractPackageHistoryLines(histMgr, sbn);
            int totalLen = computeLinesLength(histLines);
            boolean eligible = histLines.size() >= 2
                    || (totalLen >= sSingleMinTextLen && !histLines.isEmpty());
            if (eligible) {
                markConfirmedHistoryEligible(key);
            }
            return eligible;
        } catch (Throwable t) {
            HookEntry.logE("isRecordEligibleForSummary failed", t);
            return false;
        }
    }

    private static CandidateEval evaluateCandidate(Object nms, Object nr) {
        if (nms == null || nr == null) {
            return null;
        }
        try {
            if (XposedHelpers.getObjectField(nr, "mSummarization") != null) {
                return null;
            }
            StatusBarNotification sbn =
                    (StatusBarNotification) XposedHelpers.getObjectField(nr, "sbn");
            if (isNoiseNotification(sbn)) {
                return null;
            }
            if (!isSummaryAllowedBySystemSettings(nms, sbn)) {
                return null;
            }

            Object histMgr = XposedHelpers.getObjectField(nms, "mHistoryManager");
            List<Object> siblings = collectGroupSiblings(nms, nr);
            if (siblings.size() >= 2) {
                if (!isTopRepresentative(nr, siblings)) {
                    return null;
                }
                sortRecordsChronologically(siblings);
                ArrayList<String> allLines = new ArrayList<>();
                for (Object sib : siblings) {
                    StatusBarNotification sibSbn = (StatusBarNotification)
                            XposedHelpers.getObjectField(sib, "sbn");
                    if (sibSbn == null) {
                        continue;
                    }
                    appendUniqueLines(allLines, extractLinesForRecord(histMgr, sibSbn));
                }
                trimToRecent(allLines, MAX_GROUP_ITEMS);
                int totalLen = computeLinesLength(allLines);
                if (totalLen < GROUP_MIN_TOTAL_LEN || allLines.isEmpty()) {
                    return null;
                }
                return new CandidateEval(sbn, true, siblings, allLines, totalLen);
            }

            List<String> lines = extractLinesForRecord(histMgr, sbn);
            int totalLen = computeLinesLength(lines);
            boolean eligible = lines.size() >= 2
                    || (totalLen >= sSingleMinTextLen && !lines.isEmpty());
            if (!eligible) {
                return null;
            }
            return new CandidateEval(sbn, false, siblings, lines, totalLen);
        } catch (Throwable t) {
            HookEntry.logE("evaluateCandidate failed", t);
            return null;
        }
    }

    private static final class CandidateEval {
        final StatusBarNotification sbn;
        final boolean isGroup;
        final List<Object> siblings;
        final ArrayList<String> lines;
        final int totalLen;

        CandidateEval(
                StatusBarNotification sbn,
                boolean isGroup,
                List<Object> siblings,
                List<String> lines,
                int totalLen) {
            this.sbn = sbn;
            this.isGroup = isGroup;
            this.siblings = siblings;
            this.lines = lines instanceof ArrayList<?>
                    ? (ArrayList<String>) lines
                    : new ArrayList<>(lines);
            this.totalLen = totalLen;
        }
    }

    private static void handleScreenStateChange(final boolean screenOff) {
        if (screenOff && (!sNotiSumEnabled || !sRequireScreenOff)) {
            return;
        }
        if (!screenOff && sNotiSumEnabled && !sRequireScreenOff) {
            return;
        }
        final Object summaryMgr = sSummaryManagerRef;
        final Object nms = sNmsRef;
        if (summaryMgr == null) {
            return;
        }
        Runnable task = new Runnable() {
            @Override
            public void run() {
                try {
                    if (!screenOff) {
                        if (!sNotiSumEnabled || sRequireScreenOff) {
                            cancelPendingSummaryAlarm(summaryMgr);
                        }
                        return;
                    }
                    if (!sNotiSumEnabled || !sRequireScreenOff) {
                        return;
                    }
                    if (!isScreenInteractive(summaryMgr)
                            && nms != null
                            && !isAlarmRequested(summaryMgr)
                            && isDeviceHealthyForSummary(summaryMgr)
                            && hasPendingSummaryCandidate(nms)) {
                        String prevTrusted = TRUSTED_ELIGIBLE_KEY.get();
                        TRUSTED_ELIGIBLE_KEY.set("SCREEN_OFF");
                        try {
                            XposedHelpers.callMethod(summaryMgr, "requestAll", "SCREEN_OFF", true);
                        } finally {
                            if (prevTrusted != null) {
                                TRUSTED_ELIGIBLE_KEY.set(prevTrusted);
                            } else {
                                TRUSTED_ELIGIBLE_KEY.remove();
                            }
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.logE("handleScreenStateChange task failed", t);
                }
            }
        };
        postOnSummaryHandler(summaryMgr, task, screenOff ? 150L : 0L);
    }

    private static void ensureSummaryEnabledAndAccount(Object nms) {
        try {
            XposedHelpers.setBooleanField(nms, "mIsSummaryNotiEnabledForAnyUsers", true);
            Object map = XposedHelpers.getObjectField(nms, "mSummaryNotiEnalbledByUsers");
            if (map != null) {
                XposedHelpers.callMethod(map, "put", 0, Boolean.TRUE);
            }
            Object accountMonitor = XposedHelpers.getObjectField(nms, "mAccountMonitor");
            if (accountMonitor != null) {
                XposedHelpers.setBooleanField(accountMonitor, "mSamsungAccountLoggedIn", true);
            }
            Object summaryMgr = XposedHelpers.getObjectField(nms, "mNotiSummaryManager");
            sNmsRef = nms;
            if (summaryMgr != null) {
                sSummaryManagerRef = summaryMgr;
                Object wakeUpReceiver = XposedHelpers.getObjectField(summaryMgr, "mWakeUpReceiver");
                if (wakeUpReceiver != null
                        && !XposedHelpers.getBooleanField(wakeUpReceiver, "mReceiverRegistered")) {
                    XposedHelpers.callMethod(wakeUpReceiver, "start", 4);
                    HookEntry.logI("Started mWakeUpReceiver (ACTION_SUMMARY_ALARM)");
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("ensureSummaryEnabledAndAccount failed", t);
        }
    }

    private static boolean isSummaryAllowedBySystemSettings(
            Object nms, StatusBarNotification sbn) {
        if (nms == null || sbn == null) {
            return true;
        }
        try {
            Context ctx = sSystemContext;
            if (ctx == null) {
                Object c = XposedHelpers.callMethod(nms, "getContext");
                if (c instanceof Context) {
                    ctx = (Context) c;
                }
            }
            if (ctx != null) {
                String masterVal = Settings.Secure.getString(
                        ctx.getContentResolver(), "noti_intelligence_summarize_content");
                if ("0".equals(masterVal)) {
                    return false;
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            Object prefsHelper = XposedHelpers.getObjectField(nms, "mPreferencesHelper");
            if (prefsHelper != null) {
                Object stateObj = XposedHelpers.callMethod(
                        prefsHelper,
                        "getAINotificationSummaryAllowedState",
                        sbn.getUid(),
                        sbn.getPackageName());
                if (stateObj instanceof Integer) {
                    return ((Integer) stateObj) > 0;
                }
            }
        } catch (Throwable t) {
            if (LOGGED_PER_APP_SUMMARY_ERROR.compareAndSet(false, true)) {
                HookEntry.logE("isSummaryAllowedBySystemSettings failed, defaulting to allow", t);
            }
        }
        return true;
    }

    private static boolean isExcludedPkg(String pkg) {
        if (pkg == null) {
            return true;
        }
        for (String excluded : EXCLUDED_PKGS) {
            if (excluded.equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isNoiseNotification(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return true;
        }
        if (isExcludedPkg(sbn.getPackageName())) {
            return true;
        }
        Notification n = sbn.getNotification();
        if ((n.flags & (Notification.FLAG_ONGOING_EVENT
                | Notification.FLAG_FOREGROUND_SERVICE
                | Notification.FLAG_GROUP_SUMMARY)) != 0) {
            return true;
        }
        if (n.category != null) {
            for (String cat : NOISE_CATEGORIES) {
                if (cat.equals(n.category)) {
                    return true;
                }
            }
        }
        Bundle extras = n.extras;
        if (extras != null) {
            if (extras.getInt(Notification.EXTRA_PROGRESS_MAX, 0) > 0
                    || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE, false)) {
                return true;
            }
            if (extras.containsKey(Notification.EXTRA_MEDIA_SESSION)) {
                return true;
            }
        }
        String body = extractSingleNotificationBody(n);
        if (body == null || body.trim().isEmpty()) {
            return true;
        }
        String lower = body.trim().toLowerCase(Locale.ROOT);
        for (String placeholder : PLACEHOLDER_TEXTS) {
            if (lower.equals(placeholder) || lower.endsWith(placeholder)) {
                return true;
            }
        }
        CharSequence titleCs = extras != null ? extras.getCharSequence(Notification.EXTRA_TITLE) : null;
        String fullLower = titleCs != null
                ? (titleCs.toString().toLowerCase(Locale.ROOT) + " " + lower)
                : lower;
        if (containsBlockKeyword(fullLower)) {
            return true;
        }
        if (extras != null) {
            CharSequence convTitleCs = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
            if (convTitleCs != null && containsBlockKeyword(convTitleCs.toString())) {
                return true;
            }
            Parcelable[] msgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
            if (msgs != null && msgs.length > 0) {
                for (Parcelable p : msgs) {
                    if (!(p instanceof Bundle)) {
                        continue;
                    }
                    Bundle mb = (Bundle) p;
                    CharSequence mText = mb.getCharSequence("text");
                    if (mText == null || mText.length() == 0) {
                        continue;
                    }
                    String sender = extractMessageBundleSender(mb, "");
                    String checkText = !sender.isEmpty()
                            ? (sender + " " + mText.toString())
                            : mText.toString();
                    if (containsBlockKeyword(checkText)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static Set<String> createDefaultHistoryPackages() {
        HashSet<String> set = new HashSet<>();
        set.add(PKG_WECHAT);
        return Collections.unmodifiableSet(set);
    }

    private static Set<String> parseHistoryPackages(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return Collections.emptySet();
        }
        String[] parts = raw.split("\\r?\\n");
        HashSet<String> set = new HashSet<>();
        for (String part : parts) {
            if (part == null) {
                continue;
            }
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                set.add(trimmed);
            }
        }
        return Collections.unmodifiableSet(set);
    }

    private static boolean isHistoryPackageEnabled(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        Set<String> pkgs = sHistoryPackages;
        return pkgs != null && pkgs.contains(pkg);
    }

    private static String[] parseBlockKeywords(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return new String[0];
        }
        String[] parts = raw.split("\\r?\\n");
        ArrayList<String> list = new ArrayList<>();
        for (String part : parts) {
            if (part == null) {
                continue;
            }
            String norm = part.trim().toLowerCase(Locale.ROOT);
            if (!norm.isEmpty() && !list.contains(norm)) {
                list.add(norm);
            }
        }
        return list.toArray(new String[0]);
    }

    private static boolean containsBlockKeyword(String text) {
        if (text == null || text.isEmpty()) {
            return false;
        }
        String[] keywords = sBlockKeywords;
        if (keywords == null || keywords.length == 0) {
            return false;
        }
        String lower = text.toLowerCase(Locale.ROOT);
        for (String kw : keywords) {
            if (kw != null && !kw.isEmpty() && lower.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static List<Object> snapshotNotificationList(Object nms) {
        ArrayList<Object> result = new ArrayList<>();
        Object listObj = XposedHelpers.getObjectField(nms, "mNotificationList");
        if (!(listObj instanceof List<?>)) {
            return result;
        }
        List<?> list = (List<?>) listObj;
        int size = list.size();
        for (int i = 0; i < size; i++) {
            try {
                Object item = list.get(i);
                if (item != null) {
                    result.add(item);
                }
            } catch (IndexOutOfBoundsException ignored) {
                break;
            }
        }
        return result;
    }

    private static List<Object> collectGroupSiblings(Object nms, Object targetNr) {
        ArrayList<Object> siblings = new ArrayList<>();
        StatusBarNotification targetSbn =
                (StatusBarNotification) XposedHelpers.getObjectField(targetNr, "sbn");
        if (targetSbn == null) {
            return siblings;
        }
        String targetPkg = targetSbn.getPackageName();
        String targetKey = targetSbn.getKey();
        String targetGroupKey = targetSbn.getGroupKey();
        boolean targetGrouped = targetSbn.isGroup();
        boolean seenTarget = false;

        List<Object> snapshot = snapshotNotificationList(nms);
        for (Object rec : snapshot) {
            StatusBarNotification otherSbn =
                    (StatusBarNotification) XposedHelpers.getObjectField(rec, "sbn");
            if (otherSbn == null) {
                continue;
            }
            if (targetKey.equals(otherSbn.getKey())) {
                siblings.add(targetNr);
                seenTarget = true;
                continue;
            }
            if (!Objects.equals(otherSbn.getUser(), targetSbn.getUser())) {
                continue;
            }
            if (!Objects.equals(otherSbn.getPackageName(), targetPkg)) {
                continue;
            }
            if (isNoiseNotification(otherSbn)) {
                continue;
            }
            boolean match;
            if (targetGrouped) {
                match = Objects.equals(targetGroupKey, otherSbn.getGroupKey())
                        || !otherSbn.isGroup();
            } else {
                match = !otherSbn.isGroup() || otherSbn.getOverrideGroupKey() != null;
            }
            if (match) {
                siblings.add(rec);
            }
        }
        if (!seenTarget) {
            siblings.add(targetNr);
        }
        return siblings;
    }

    private static long getEffectiveTime(Object nr) {
        StatusBarNotification sbn =
                (StatusBarNotification) XposedHelpers.getObjectField(nr, "sbn");
        if (sbn == null || sbn.getNotification() == null) {
            return 0L;
        }
        return Math.max(sbn.getNotification().when, sbn.getPostTime());
    }

    private static boolean isTopRepresentative(Object targetNr, List<Object> siblings) {
        Object best = null;
        long bestEff = Long.MIN_VALUE;
        long bestPost = Long.MIN_VALUE;
        String bestKey = "";
        for (Object rec : siblings) {
            StatusBarNotification sbn =
                    (StatusBarNotification) XposedHelpers.getObjectField(rec, "sbn");
            if (sbn == null || sbn.getNotification() == null) {
                continue;
            }
            long eff = Math.max(sbn.getNotification().when, sbn.getPostTime());
            long post = sbn.getPostTime();
            String key = sbn.getKey() != null ? sbn.getKey() : "";
            if (best == null
                    || eff > bestEff
                    || (eff == bestEff && post > bestPost)
                    || (eff == bestEff && post == bestPost && key.compareTo(bestKey) > 0)) {
                best = rec;
                bestEff = eff;
                bestPost = post;
                bestKey = key;
            }
        }
        StatusBarNotification targetSbn =
                (StatusBarNotification) XposedHelpers.getObjectField(targetNr, "sbn");
        return best != null && targetSbn != null && bestKey.equals(targetSbn.getKey());
    }

    private static void sortRecordsChronologically(List<Object> records) {
        Collections.sort(records, new Comparator<Object>() {
            @Override
            public int compare(Object a, Object b) {
                long ta = getEffectiveTime(a);
                long tb = getEffectiveTime(b);
                if (ta != tb) {
                    return Long.compare(ta, tb);
                }
                StatusBarNotification sa = (StatusBarNotification) XposedHelpers.getObjectField(a, "sbn");
                StatusBarNotification sb = (StatusBarNotification) XposedHelpers.getObjectField(b, "sbn");
                long pa = sa != null ? sa.getPostTime() : 0L;
                long pb = sb != null ? sb.getPostTime() : 0L;
                return Long.compare(pa, pb);
            }
        });
    }

    private static List<String> extractLinesForRecord(Object histMgr, StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return Collections.emptyList();
        }
        if (isHistoryPackageEnabled(sbn.getPackageName())) {
            return extractPackageHistoryLines(histMgr, sbn);
        }
        return extractLiveLinesWithoutHistory(sbn);
    }

    private static List<String> extractLiveLinesWithoutHistory(StatusBarNotification sbn) {
        if (sbn == null || sbn.getNotification() == null) {
            return Collections.emptyList();
        }
        Notification n = sbn.getNotification();
        Bundle extras = n.extras;
        if (extras != null) {
            String template = extras.getString(Notification.EXTRA_TEMPLATE);
            if (Notification.MessagingStyle.class.getName().equals(template)) {
                Parcelable[] msgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
                if (msgs != null && msgs.length > 0) {
                    ArrayList<String> msgLines = new ArrayList<>();
                    CharSequence title = extras.getCharSequence(Notification.EXTRA_TITLE);
                    for (Parcelable p : msgs) {
                        if (p instanceof Bundle) {
                            Bundle mb = (Bundle) p;
                            CharSequence mText = mb.getCharSequence("text");
                            CharSequence sender = mb.getCharSequence("sender");
                            if (mText != null && mText.length() > 0) {
                                String s = sender != null && sender.length() > 0
                                        ? sender.toString()
                                        : (title != null ? title.toString() : "");
                                String t = mText.toString().trim();
                                if (t.isEmpty()
                                        || containsBlockKeyword((!s.isEmpty() ? s + " " : "") + t)) {
                                    continue;
                                }
                                String line = (!s.isEmpty() && !t.startsWith(s)) ? (s + ": " + t) : t;
                                msgLines.add(line);
                            }
                        }
                    }
                    if (!msgLines.isEmpty()) {
                        trimToRecent(msgLines, MAX_GROUP_ITEMS);
                    }
                    return msgLines;
                }
            }
        }
        String single = formatSingleNotificationLine(n);
        if (single != null && !single.isEmpty()) {
            return Collections.singletonList(single);
        }
        return Collections.emptyList();
    }

    private static List<String> extractPackageHistoryLines(Object histMgr, StatusBarNotification sbn) {
        ArrayList<String> lines = new ArrayList<>();
        String pkg = sbn.getPackageName();
        if (histMgr != null && pkg != null && !pkg.isEmpty()) {
            try {
                int userId = (Integer) XposedHelpers.callMethod(sbn.getUser(), "getIdentifier");
                Object hist = XposedHelpers.callMethod(
                        histMgr,
                        "readFilteredNotificationHistoryForPackage",
                        userId,
                        MAX_WECHAT_HISTORY,
                        pkg,
                        sbn.getKey());
                if (hist != null) {
                    Object itemsObj = XposedHelpers.callMethod(hist, "getNotificationsToWrite");
                    if (itemsObj instanceof List<?>) {
                        for (Object hn : (List<?>) itemsObj) {
                            if (hn == null) {
                                continue;
                            }
                            if (Boolean.TRUE.equals(XposedHelpers.callMethod(hn, "getChecked"))
                                    || Boolean.TRUE.equals(XposedHelpers.callMethod(hn, "getIsPromotion"))) {
                                continue;
                            }
                            String hTitle = (String) XposedHelpers.callMethod(hn, "getTitle");
                            String hText = (String) XposedHelpers.callMethod(hn, "getText");
                            if (hText == null || hText.trim().isEmpty()) {
                                continue;
                            }
                            if (containsBlockKeyword((hTitle != null ? hTitle + " " : "") + hText)) {
                                continue;
                            }
                            String t = hText.trim();
                            String formatted = (hTitle != null && !hTitle.trim().isEmpty()
                                    && !t.startsWith(hTitle.trim()))
                                    ? (hTitle.trim() + ": " + t)
                                    : t;
                            if (lines.isEmpty() || !formatted.equals(lines.get(0))) {
                                lines.add(0, formatted);
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                HookEntry.logE("Package native history read failed: pkg=" + pkg, t);
            }
        }
        String liveLine = formatSingleNotificationLine(sbn.getNotification());
        if (liveLine != null && !liveLine.isEmpty()
                && (lines.isEmpty() || !liveLine.equals(lines.get(lines.size() - 1)))) {
            lines.add(liveLine);
        }
        trimToRecent(lines, MAX_GROUP_ITEMS);
        return lines;
    }

    private static String extractSingleNotificationBody(Notification n) {
        if (n == null || n.extras == null) {
            return null;
        }
        Bundle extras = n.extras;
        CharSequence origText = extras.getCharSequence(Notification.EXTRA_TEXT);
        CharSequence bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
        CharSequence[] textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);

        if (bigText != null && (origText == null || bigText.length() > origText.length())) {
            return bigText.toString().trim();
        }
        if (textLines != null && textLines.length > 0) {
            StringBuilder sb = new StringBuilder();
            for (CharSequence line : textLines) {
                if (line != null && line.length() > 0) {
                    if (sb.length() > 0) {
                        sb.append('\n');
                    }
                    sb.append(line);
                }
            }
            if (sb.length() > 0) {
                return sb.toString().trim();
            }
        }
        if (origText != null && origText.length() > 0) {
            return origText.toString().trim();
        }
        Parcelable[] msgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
        if (msgs != null && msgs.length > 0) {
            StringBuilder sb = new StringBuilder();
            for (Parcelable p : msgs) {
                if (p instanceof Bundle) {
                    CharSequence mText = ((Bundle) p).getCharSequence("text");
                    if (mText != null && mText.length() > 0) {
                        if (sb.length() > 0) {
                            sb.append('\n');
                        }
                        sb.append(mText);
                    }
                }
            }
            if (sb.length() > 0) {
                return sb.toString().trim();
            }
        }
        return null;
    }

    private static String formatSingleNotificationLine(Notification n) {
        String body = extractSingleNotificationBody(n);
        if (body == null || body.isEmpty()) {
            return null;
        }
        Bundle extras = n.extras;
        CharSequence titleCs = extras != null ? extras.getCharSequence(Notification.EXTRA_TITLE) : null;
        if (titleCs != null && titleCs.length() > 0) {
            String title = titleCs.toString().trim();
            if (!title.isEmpty() && !body.startsWith(title)) {
                return title + ": " + body;
            }
        }
        return body;
    }

    private static void trimToRecent(List<String> lines, int maxItems) {
        while (lines.size() > maxItems) {
            lines.remove(0);
        }
    }

    private static int computeLinesLength(List<String> lines) {
        int total = 0;
        for (String line : lines) {
            if (line != null) {
                total += line.length();
            }
        }
        return total;
    }

    private static String normalizeModelMode(String rawMode) {
        if (MODE_NETWORK.equals(rawMode)) {
            return MODE_NETWORK;
        }
        if (MODE_HYBRID.equals(rawMode)) {
            return MODE_HYBRID;
        }
        return MODE_LOCAL;
    }

    private static void cacheCloudConversation(Object input, Object histMgr, CandidateEval eval) {
        if (input == null || eval == null) {
            return;
        }
        try {
            String payload = buildCloudConversationPayload(histMgr, eval);
            if (payload != null && !payload.isEmpty()) {
                CLOUD_CONVERSATION_BY_INPUT.put(input, payload);
            }
        } catch (Throwable t) {
            HookEntry.logE("cacheCloudConversation failed", t);
        }
    }

    private static String buildCloudConversationPayload(Object histMgr, CandidateEval eval) {
        ArrayList<String> lines = new ArrayList<>();
        if (eval.isGroup && eval.siblings != null && !eval.siblings.isEmpty()) {
            for (Object sib : eval.siblings) {
                StatusBarNotification sibSbn = (StatusBarNotification)
                        XposedHelpers.getObjectField(sib, "sbn");
                if (sibSbn == null) {
                    continue;
                }
                List<String> sibLines = extractCloudLinesForRecord(histMgr, sibSbn, true);
                appendUniqueLines(lines, sibLines);
            }
        } else {
            appendUniqueLines(lines, extractCloudLinesForRecord(histMgr, eval.sbn, eval.isGroup));
        }
        if (lines.isEmpty()) {
            return null;
        }
        trimToRecent(lines, CLOUD_MAX_GROUP_ITEMS);
        List<String> selected = new ArrayList<>();
        int totalChars = 0;
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = lines.get(i);
            if (line == null || line.isEmpty()) {
                continue;
            }
            int needed = selected.isEmpty() ? line.length() : line.length() + 1;
            if (totalChars + needed > CLOUD_MAX_TOTAL_CHARS) {
                if (selected.isEmpty()) {
                    selected.add(line.substring(line.length() - CLOUD_MAX_TOTAL_CHARS));
                }
                break;
            }
            selected.add(line);
            totalChars += needed;
        }
        StringBuilder sb = new StringBuilder(totalChars);
        for (int i = selected.size() - 1; i >= 0; i--) {
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append(selected.get(i));
        }
        return sb.toString();
    }

    private static void appendUniqueLines(List<String> target, List<String> incoming) {
        if (incoming == null) {
            return;
        }
        for (String line : incoming) {
            if (line != null && !line.isEmpty()
                    && (target.isEmpty() || !line.equals(target.get(target.size() - 1)))) {
                target.add(line);
            }
        }
    }

    private static List<String> extractCloudLinesForRecord(
            Object histMgr, StatusBarNotification sbn, boolean groupHint) {
        if (sbn == null || sbn.getNotification() == null) {
            return Collections.emptyList();
        }
        if (isHistoryPackageEnabled(sbn.getPackageName())) {
            return extractPackageCloudHistoryLines(histMgr, sbn, groupHint);
        }
        Notification n = sbn.getNotification();
        Bundle extras = n.extras;
        if (extras != null) {
            String template = extras.getString(Notification.EXTRA_TEMPLATE);
            if (Notification.MessagingStyle.class.getName().equals(template)) {
                Parcelable[] msgs = extras.getParcelableArray(Notification.EXTRA_MESSAGES);
                if (msgs != null && msgs.length > 0) {
                    ArrayList<String> msgLines = new ArrayList<>();
                    CharSequence convTitleCs = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE);
                    CharSequence titleCs = extras.getCharSequence(Notification.EXTRA_TITLE);
                    String convTitle = convTitleCs != null && convTitleCs.length() > 0
                            ? convTitleCs.toString().trim()
                            : (titleCs != null ? titleCs.toString().trim() : "");
                    boolean isGroupConv = groupHint
                            || extras.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false)
                            || (convTitleCs != null && convTitleCs.length() > 0);
                    String prefix = isGroupConv ? "群聊：" : "私聊：";
                    for (Parcelable p : msgs) {
                        if (!(p instanceof Bundle)) {
                            continue;
                        }
                        Bundle mb = (Bundle) p;
                        CharSequence mText = mb.getCharSequence("text");
                        if (mText == null || mText.length() == 0) {
                            continue;
                        }
                        String sender = extractMessageBundleSender(mb, convTitle);
                        String body = mText.toString().trim();
                        if (body.isEmpty()) {
                            continue;
                        }
                        String checkText = (!convTitle.isEmpty() ? convTitle + " " : "")
                                + (!sender.isEmpty() ? sender + " " : "")
                                + body;
                        if (containsBlockKeyword(checkText)) {
                            continue;
                        }
                        String headerTitle = !convTitle.isEmpty() ? convTitle : sender;
                        if (!headerTitle.isEmpty() && !sender.isEmpty()) {
                            msgLines.add(prefix + headerTitle + " | " + sender + "：" + body);
                        } else if (!headerTitle.isEmpty()) {
                            msgLines.add(prefix + headerTitle + " | " + body);
                        } else {
                            msgLines.add(body);
                        }
                    }
                    if (!msgLines.isEmpty()) {
                        trimToRecent(msgLines, CLOUD_MAX_GROUP_ITEMS);
                    }
                    return msgLines;
                }
            }
        }

        String single = formatCloudSingleNotificationLine(n, groupHint);
        if (single != null && !single.isEmpty()) {
            return Collections.singletonList(single);
        }
        return Collections.emptyList();
    }

    private static String extractMessageBundleSender(Bundle mb, String fallback) {
        CharSequence senderCs = mb.getCharSequence("sender");
        if (senderCs != null && senderCs.length() > 0) {
            return senderCs.toString().trim();
        }
        Person person = mb.getParcelable("sender_person", Person.class);
        if (person != null && person.getName() != null && person.getName().length() > 0) {
            return person.getName().toString().trim();
        }
        return fallback != null ? fallback : "";
    }

    private static List<String> extractPackageCloudHistoryLines(
            Object histMgr, StatusBarNotification sbn, boolean groupHint) {
        ArrayList<String> lines = new ArrayList<>();
        String pkg = sbn.getPackageName();
        if (histMgr != null && pkg != null && !pkg.isEmpty()) {
            try {
                int userId = (Integer) XposedHelpers.callMethod(sbn.getUser(), "getIdentifier");
                Object hist = XposedHelpers.callMethod(
                        histMgr,
                        "readFilteredNotificationHistoryForPackage",
                        userId,
                        MAX_WECHAT_HISTORY,
                        pkg,
                        sbn.getKey());
                if (hist != null) {
                    Object itemsObj = XposedHelpers.callMethod(hist, "getNotificationsToWrite");
                    if (itemsObj instanceof List<?>) {
                        for (Object hn : (List<?>) itemsObj) {
                            if (hn == null) {
                                continue;
                            }
                            if (Boolean.TRUE.equals(XposedHelpers.callMethod(hn, "getChecked"))
                                    || Boolean.TRUE.equals(XposedHelpers.callMethod(hn, "getIsPromotion"))) {
                                continue;
                            }
                            String hTitle = (String) XposedHelpers.callMethod(hn, "getTitle");
                            String hText = (String) XposedHelpers.callMethod(hn, "getText");
                            if (hText == null || hText.trim().isEmpty()) {
                                continue;
                            }
                            if (containsBlockKeyword((hTitle != null ? hTitle + " " : "") + hText)) {
                                continue;
                            }
                            String title = hTitle != null ? hTitle.trim() : "";
                            String body = hText.trim();
                            String formatted = formatCloudTitledLine(title, null, body, groupHint);
                            if (lines.isEmpty() || !formatted.equals(lines.get(0))) {
                                lines.add(0, formatted);
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                HookEntry.logE("Package cloud history read failed: pkg=" + pkg, t);
            }
        }
        String liveLine = formatCloudSingleNotificationLine(sbn.getNotification(), groupHint);
        if (liveLine != null && !liveLine.isEmpty()
                && (lines.isEmpty() || !liveLine.equals(lines.get(lines.size() - 1)))) {
            lines.add(liveLine);
        }
        trimToRecent(lines, CLOUD_MAX_GROUP_ITEMS);
        return lines;
    }

    private static String formatCloudSingleNotificationLine(Notification n, boolean groupHint) {
        String body = extractSingleNotificationBody(n);
        if (body == null || body.isEmpty()) {
            return null;
        }
        Bundle extras = n.extras;
        CharSequence convTitleCs = extras != null ? extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) : null;
        CharSequence titleCs = extras != null ? extras.getCharSequence(Notification.EXTRA_TITLE) : null;
        CharSequence subCs = extras != null ? extras.getCharSequence(Notification.EXTRA_SUB_TEXT) : null;
        String convTitle = convTitleCs != null ? convTitleCs.toString().trim() : "";
        String title = titleCs != null ? titleCs.toString().trim() : "";
        String subText = subCs != null ? subCs.toString().trim() : "";
        String effectiveTitle = !convTitle.isEmpty()
                ? (!title.isEmpty() && !title.equals(convTitle) ? convTitle + " · " + title : convTitle)
                : title;
        return formatCloudTitledLine(effectiveTitle, subText, body, groupHint);
    }

    private static String formatCloudTitledLine(
            String title, String subText, String body, boolean groupHint) {
        String cleanTitle = title != null ? title.trim() : "";
        String cleanSub = subText != null ? subText.trim() : "";
        StringBuilder header = new StringBuilder();
        if (!cleanTitle.isEmpty()) {
            header.append(groupHint ? "群聊/会话：" : "标题：").append(cleanTitle);
            if (!cleanSub.isEmpty() && !cleanSub.equals(cleanTitle)) {
                header.append("（").append(cleanSub).append("）");
            }
        } else if (!cleanSub.isEmpty()) {
            header.append("来源：").append(cleanSub);
        }
        if (header.length() > 0) {
            return header.append(" | ").append(body).toString();
        }
        return body;
    }

    private static String resolveCloudConversation(Object summaryInput) {
        String cached = CLOUD_CONVERSATION_BY_INPUT.get(summaryInput);
        if (cached != null && !cached.trim().isEmpty()) {
            return cached;
        }
        try {
            Object raw = XposedHelpers.callMethod(summaryInput, "get");
            if (raw instanceof String) {
                JSONObject obj = new JSONObject((String) raw);
                String cloud = obj.optString("cloudConversation", "");
                if (!cloud.trim().isEmpty()) {
                    return cloud.trim();
                }
                String conv = obj.optString("conversation", "");
                if (!conv.trim().isEmpty()) {
                    return conv.trim();
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("resolveCloudConversation fallback failed", t);
        }
        return null;
    }

    private static String resolveRemoteDedupKey(String key) {
        if (sNmsRef != null && key != null) {
            try {
                Object nr = findRecordByKey(sNmsRef, key);
                if (nr != null) {
                    StatusBarNotification sbn = (StatusBarNotification)
                            XposedHelpers.getObjectField(nr, "sbn");
                    if (sbn != null) {
                        String groupKey = sbn.getGroupKey();
                        if (groupKey != null && !groupKey.isEmpty()) {
                            return groupKey;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return key != null ? key : "";
    }

    private static boolean isNotificationStillActive(String key) {
        if (key == null || sNmsRef == null) {
            return true;
        }
        try {
            return findRecordByKey(sNmsRef, key) != null;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static void releaseInFlightRemote(String dedupKey, long reqSeq) {
        if (dedupKey != null && !dedupKey.isEmpty()) {
            synchronized (REMOTE_IN_FLIGHT_LOCK) {
                Long current = IN_FLIGHT_REMOTE_SEQ.get(dedupKey);
                if (current != null && current == reqSeq) {
                    IN_FLIGHT_REMOTE_SEQ.remove(dedupKey);
                }
            }
        }
    }

    private static PendingRemoteRequest takeNextPendingOrRelease(String dedupKey, long reqSeq) {
        if (dedupKey == null || dedupKey.isEmpty()) {
            return null;
        }
        synchronized (REMOTE_IN_FLIGHT_LOCK) {
            Long current = IN_FLIGHT_REMOTE_SEQ.get(dedupKey);
            if (current == null || current != reqSeq) {
                return null;
            }
            PendingRemoteRequest next = PENDING_REMOTE_RESYNC.remove(dedupKey);
            if (next != null) {
                next.seq = REMOTE_REQ_SEQ.incrementAndGet();
                IN_FLIGHT_REMOTE_SEQ.put(dedupKey, next.seq);
                return next;
            }
            IN_FLIGHT_REMOTE_SEQ.remove(dedupKey);
            return null;
        }
    }

    private static void dispatchRemoteSummary(
            final Object summaryMgr,
            final String key,
            final String dedupKey,
            final long reqSeq,
            final String cloudConversation,
            final Object nmsCallback,
            final boolean allowLocalFallback,
            final Object origThis,
            final Object[] origArgs) {
        final Context ctx = resolveSystemContext(summaryMgr);
        if (ctx == null) {
            releaseInFlightRemote(dedupKey, reqSeq);
            if (allowLocalFallback) {
                triggerLocalFallback(summaryMgr, key, origThis, origArgs, "no_system_context");
            } else {
                try {
                    invokeNmsSummaryCallback(nmsCallback, false, "no_system_context");
                } catch (Throwable ignored) {
                }
            }
            return;
        }
        final int idleTimeoutMs = Math.max(5, sHybridTimeoutSec) * 1000;
        final long wakeLockMs = Math.min(REMOTE_WAKELOCK_CAP_MS, Math.max(idleTimeoutMs + 60_000L, 120_000L));
        final PowerManager.WakeLock wakeLock = acquireRemoteWakeLock(summaryMgr, wakeLockMs);
        try {
            REMOTE_SUMMARY_EXECUTOR.execute(new Runnable() {
                @Override
                public void run() {
                    boolean ok = false;
                    String cleanSummary = "";
                    String error = "provider_returned_null";
                    long latencyMs = 0L;
                    PendingRemoteRequest nextPending = null;
                    try {
                        Bundle res = requestRemoteSummary(ctx, cloudConversation, idleTimeoutMs);
                        ok = res != null && res.getBoolean("success", false);
                        String rawSummary = res != null ? res.getString("summary", "") : "";
                        error = res != null ? res.getString("error", "provider_returned_null")
                                : "provider_returned_null";
                        latencyMs = res != null ? res.getLong("latency_ms", 0L) : 0L;
                        if (ok && rawSummary != null && !rawSummary.trim().isEmpty()) {
                            cleanSummary = rawSummary.trim();
                            if (cleanSummary.length() > MAX_NOTIFICATION_SUMMARY_CHARS) {
                                cleanSummary = cleanSummary.substring(0, MAX_NOTIFICATION_SUMMARY_CHARS).trim();
                            }
                        } else {
                            ok = false;
                        }
                    } catch (Throwable t) {
                        HookEntry.logE("dispatchRemoteSummary failed", t);
                        ok = false;
                        error = "remote_exception";
                    } finally {
                        nextPending = takeNextPendingOrRelease(dedupKey, reqSeq);
                        releaseWakeLockQuietly(wakeLock);
                    }

                    if (nextPending != null) {
                        try {
                            invokeNmsSummaryCallback(nmsCallback, false, "superseded_by_newer");
                        } catch (Throwable ignored) {
                        }
                        if (sNotiSumEnabled && isNotificationStillActive(nextPending.key)) {
                            dispatchRemoteSummary(
                                    nextPending.summaryMgr,
                                    nextPending.key,
                                    nextPending.dedupKey,
                                    nextPending.seq,
                                    nextPending.cloudConversation,
                                    nextPending.nmsCallback,
                                    nextPending.allowLocalFallback,
                                    nextPending.origThis,
                                    nextPending.origArgs);
                        } else {
                            releaseInFlightRemote(nextPending.dedupKey, nextPending.seq);
                            try {
                                invokeNmsSummaryCallback(
                                        nextPending.nmsCallback, false, "stale_or_disabled");
                            } catch (Throwable ignored) {
                            }
                        }
                        return;
                    }

                    if (!sNotiSumEnabled) {
                        return;
                    }

                    if (ok && !cleanSummary.isEmpty()) {
                        if (!isNotificationStillActive(key)) {
                            return;
                        }
                        try {
                            invokeNmsSummaryCallback(nmsCallback, true, cleanSummary);
                        } catch (Throwable t) {
                            HookEntry.logE("deliver remote summary failed", t);
                        }
                    } else if (allowLocalFallback) {
                        HookEntry.logI("Remote summary (hybrid) failed/timed out -> fallback to local 1B: key="
                                + key + ", latencyMs=" + latencyMs + ", err=" + error);
                        triggerLocalFallback(summaryMgr, key, origThis, origArgs, error);
                    } else {
                        HookEntry.logI("Remote summary (network) failed: key=" + key
                                + ", latencyMs=" + latencyMs
                                + ", err=" + error);
                        try {
                            invokeNmsSummaryCallback(nmsCallback, false, "remote_failed:" + error);
                        } catch (Throwable ignored) {
                        }
                    }
                }
            });
        } catch (Throwable t) {
            releaseInFlightRemote(dedupKey, reqSeq);
            releaseWakeLockQuietly(wakeLock);
            HookEntry.logE("submit remote summary failed: key=" + key, t);
            if (allowLocalFallback) {
                triggerLocalFallback(summaryMgr, key, origThis, origArgs, "executor_submit_failed");
            } else {
                try {
                    invokeNmsSummaryCallback(nmsCallback, false, "remote_submit_failed");
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void triggerLocalFallback(
            final Object summaryMgr,
            final String key,
            final Object origThis,
            final Object[] origArgs,
            final String reason) {
        Runnable fallbackTask = new Runnable() {
            @Override
            public void run() {
                try {
                    if (!sNotiSumEnabled) {
                        return;
                    }
                    if (sRequireScreenOff && isScreenInteractive(summaryMgr)) {
                        return;
                    }
                    if (!isDeviceHealthyForSummary(summaryMgr, true)) {
                        return;
                    }
                    if (!isNotificationStillActive(key)) {
                        return;
                    }
                    BYPASS_REMOTE_FALLBACK.set(Boolean.TRUE);
                    try {
                        if (origThis != null && origArgs != null && origArgs.length >= 2) {
                            XposedHelpers.callMethod(origThis, "accept", origArgs[0], origArgs[1]);
                        }
                    } finally {
                        BYPASS_REMOTE_FALLBACK.remove();
                    }
                } catch (Throwable t) {
                    HookEntry.logE("triggerLocalFallback failed: key=" + key
                            + ", reason=" + reason, t);
                }
            }
        };
        postOnSummaryHandler(summaryMgr, fallbackTask, 0L);
    }

    private static Context resolveSystemContext(Object summaryMgr) {
        if (sSystemContext != null) {
            return sSystemContext;
        }
        if (sNmsRef != null) {
            try {
                Context ctx = (Context) XposedHelpers.callMethod(sNmsRef, "getContext");
                if (ctx != null) {
                    return ctx;
                }
            } catch (Throwable ignored) {
            }
        }
        if (summaryMgr != null) {
            try {
                Object alarmScheduler = XposedHelpers.getObjectField(summaryMgr, "mAlarmScheduler");
                if (alarmScheduler != null) {
                    return (Context) XposedHelpers.getObjectField(alarmScheduler, "mContext");
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static PowerManager.WakeLock acquireRemoteWakeLock(Object summaryMgr, long timeoutMs) {
        try {
            PowerManager pm = (PowerManager) XposedHelpers.getObjectField(summaryMgr, "mPowerManager");
            if (pm == null) {
                return null;
            }
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "UnlockAI:RemoteSummary");
            wl.setReferenceCounted(false);
            wl.acquire(timeoutMs);
            return wl;
        } catch (Throwable t) {
            HookEntry.logE("acquireRemoteWakeLock failed", t);
            return null;
        }
    }

    private static void releaseWakeLockQuietly(PowerManager.WakeLock wl) {
        if (wl == null) {
            return;
        }
        try {
            if (wl.isHeld()) {
                wl.release();
            }
        } catch (Throwable ignored) {
        }
    }

    private static void syncGoodNudgeConfigOnBackground(Context ctx) {
        try {
            Bundle res = ctx.getContentResolver().call(
                    GOODNUDGE_CONFIG_URI, GOODNUDGE_CONFIG_METHOD_GET, null, null);
            if (res == null) {
                return;
            }
            boolean next = res.getBoolean("enabled", false)
                    && res.getBoolean("goodnudge_unlock_notification_nudge", true);
            if (next != sGoodNudgeNotiEnabled) {
                HookEntry.logI("GoodNudge Notification Nudge synced: enabled=" + next);
            }
            sGoodNudgeNotiEnabled = next;
            applyNotificationNudgeAllowlist(sNmsRef, next);
        } catch (Throwable t) {
            HookEntry.logE("syncGoodNudgeConfigOnBackground failed", t);
        }
    }

    private static void hookNotificationNudge(Class<?> nmsClass) {
        if (nmsClass == null) {
            return;
        }
        try {
            XposedHelpers.findAndHookMethod(
                    nmsClass,
                    "isNotificationNudgeEnabled",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                if (Boolean.TRUE.equals(param.getResult()) || !sGoodNudgeNotiEnabled) {
                                    return;
                                }
                                Context ctx = (Context) XposedHelpers.callMethod(
                                        param.thisObject, "getContext");
                                if (ctx == null) {
                                    return;
                                }
                                ContentResolver cr = ctx.getContentResolver();
                                int enabled = Settings.Global.getInt(cr, "now_nudge_enabled", -1);
                                int setting = Settings.Global.getInt(cr, "now_nudge_setting", -1);
                                if (enabled == 1 && (setting == 1 || setting == -1)) {
                                    param.setResult(Boolean.TRUE);
                                    if (LOGGED_NOTI_NUDGE_SCA_BYPASS.compareAndSet(false, true)) {
                                        HookEntry.logI(
                                                "GoodNudge: bypassed mIsNudgeEnabledBySCA in isNotificationNudgeEnabled() -> true");
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE("isNotificationNudgeEnabled hook failed", t);
                            }
                        }
                    });
            HookEntry.logI("GoodNudge: hooked NMS.isNotificationNudgeEnabled()");
        } catch (Throwable t) {
            HookEntry.logE("hookNotificationNudge init failed", t);
        }
    }

    private static void applyNotificationNudgeAllowlist(Object nms, boolean enabled) {
        if (nms == null) {
            return;
        }
        try {
            Object raw = XposedHelpers.getObjectField(nms, "mNotificationNudgeAllowedPackageList");
            if (!(raw instanceof List)) {
                return;
            }
            List<?> current = (List<?>) raw;
            ArrayList<String> updated = new ArrayList<>();
            for (Object item : current) {
                if (item instanceof String) {
                    updated.add((String) item);
                }
            }
            boolean changed = false;
            if (enabled) {
                if (!updated.contains(PKG_WECHAT)) {
                    updated.add(PKG_WECHAT);
                    changed = true;
                }
                if (!updated.contains(PKG_QQ)) {
                    updated.add(PKG_QQ);
                    changed = true;
                }
                if (changed) {
                    XposedHelpers.setObjectField(
                            nms, "mNotificationNudgeAllowedPackageList", updated);
                    if (LOGGED_NOTI_NUDGE_ALLOWLIST.compareAndSet(false, true)) {
                        HookEntry.logI(
                                "GoodNudge: added WeChat/QQ to mNotificationNudgeAllowedPackageList (size="
                                        + updated.size()
                                        + ")");
                    }
                }
            } else {
                changed = updated.remove(PKG_WECHAT) | updated.remove(PKG_QQ);
                if (changed) {
                    XposedHelpers.setObjectField(
                            nms, "mNotificationNudgeAllowedPackageList", updated);
                    HookEntry.logI(
                            "GoodNudge: removed WeChat/QQ from mNotificationNudgeAllowedPackageList");
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("applyNotificationNudgeAllowlist failed", t);
        }
    }

    private static Bundle requestRemoteSummary(Context ctx, String cloudConversation, int timeoutMs) {
        if (ctx == null || cloudConversation == null || cloudConversation.trim().isEmpty()) {
            return null;
        }
        try {
            Bundle extras = new Bundle();
            extras.putString("conversation", cloudConversation);
            if (timeoutMs > 0) {
                extras.putInt("timeout_ms", timeoutMs);
            }
            return ctx.getContentResolver().call(
                    CONFIG_URI, CONFIG_METHOD_SUMMARIZE_REMOTE, null, extras);
        } catch (Throwable t) {
            HookEntry.logE("requestRemoteSummary failed", t);
            return null;
        }
    }
}
