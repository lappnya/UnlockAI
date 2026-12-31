package com.lapp.unlockai;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * GoodNudge hook for Samsung Smart Suggestions (Now Nudge).
 * Reads the non-sensitive GoodNudge settings via LSPosed native XSharedPreferences
 * (goodnudge_prefs) to bypass Android's allow-association restriction on SmartSuggestions.
 * - Unlocks Rune.getSUPPORT_AUTOFILL_NUDGE() in the main process when enabled.
 * - Lazily initializes AutofillNudgeManager.assistDataCollector on demand if enabled later.
 * - Restores visibility of recall_personal_data in NudgeRecallSettingsFragment.
 * - Enables domestic IM chat capture (QQ) across the 3-layer ContentCapture/Parser/Reply funnel.
 * - Optionally skips on-device reply LLM via SmartReplyResolver.execute(isSmartReplyOn=false).
 * - Fixes PdeUtil.isSupportedLanguage() false negative on China ROM (missing .chn package name).
 * Does not alter Rune.isChineseModel().
 */
public final class GoodNudgeHook {
    private static final String TARGET_PACKAGE = "com.samsung.android.smartsuggestions";
    private static final String MONETA_PROCESS = "com.samsung.android.smartsuggestions:moneta";
    private static final String RUNE_CLASS =
            "com.samsung.android.smartsuggestions.featureconfig.rune.Rune";
    private static final String AUTOFILL_NUDGE_MANAGER_CLASS =
            "com.samsung.android.smartsuggestions.service.autofill.AutofillNudgeManager";
    private static final String RECALL_SETTINGS_FRAGMENT_CLASS =
            "com.samsung.android.smartsuggestions.nudgesettings.recall.NudgeRecallSettingsFragment";
    private static final String KEY_RECALL_PERSONAL_DATA = "recall_personal_data";

    private static final String PKG_QQ = GoodNudgeChatParser.PKG_QQ;
    private static final String CCS_BASE_CLASS =
            "android.service.contentcapture.ContentCaptureService";
    private static final String POLICYLIST_CLASS =
            "com.samsung.android.smartsuggestions.service.policy.Policylist";
    private static final String SCREEN_CONTENT_MANAGER_CLASS =
            "com.samsung.android.smartsuggestions.service.deepscreencapture.screenunderstanding.ScreenContentManager";
    private static final String LIVE_TRANSLATION_PARSER_CLASS =
            "com.samsung.android.smartsuggestions.service.deepscreencapture.screenunderstanding.LiveTranslationParser";
    private static final String SMART_REPLY_RESOLVER_CLASS =
            "com.samsung.android.smartsuggestions.service.smartreply.SmartReplyResolver";
    private static final String PDE_UTIL_CLASS =
            "com.samsung.android.app.deepsky.baseutil.pde.PdeUtil";

    private static final String MODULE_PACKAGE = "com.lapp.unlockai";
    private static final String PUBLIC_PREFS_NAME = "goodnudge_prefs";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_UNLOCK_AUTOFILL = "goodnudge_unlock_autofill";
    private static final String KEY_RESTORE_PERSONAL_DATA = "goodnudge_restore_personal_data";
    private static final String KEY_UNLOCK_CHAT_RECOMMEND = "goodnudge_unlock_chat_recommend";
    private static final String KEY_CHAT_APPS = "goodnudge_chat_apps";
    private static final String KEY_CHAT_SMART_REPLY = "goodnudge_chat_smart_reply";
    private static final long RELOAD_MIN_INTERVAL_MS = 1_000L;

    private static final Object CONFIG_LOCK = new Object();
    private static final AtomicBoolean LOGGED_AUTOFILL_UNLOCK = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_RECALL_DATA_VISIBLE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_LAZY_INIT = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_QQ_CCS_ALLOW = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_QQ_SPEC_ALLOW = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_QQ_REPLY_ALLOW = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CHAT_REPLY_SKIPPED = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_PDE_LANG_FIX = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_MISSING = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);

    private static volatile XSharedPreferences sXPrefs;
    private static volatile boolean sGoodNudgeEnabled = false;
    private static volatile boolean sUnlockAutofill = true;
    private static volatile boolean sRestorePersonalData = true;
    private static volatile boolean sUnlockChatRecommend = true;
    private static volatile boolean sChatSmartReply = true;
    private static volatile Set<String> sEnabledChatPackages = Collections.singleton(PKG_QQ);
    private static volatile boolean sConfigLoaded = false;
    private static volatile long sLastReloadCheckMs = 0L;

    private GoodNudgeHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        if (TARGET_PACKAGE.equals(lpparam.processName)) {
            refreshConfigIfNeeded(true);
            hookAutofillNudge(lpparam);
            hookAutofillLazyInit(lpparam);
            hookRecallPersonalDataEntry(lpparam);
            hookDomesticChatContentCaptureAllowlist(lpparam);
            hookDomesticChatSessionSupport(lpparam);
            hookDomesticChatParser(lpparam);
            hookDomesticChatReplyAllowlist(lpparam);
            hookDomesticChatSmartReplyGate(lpparam);
            hookPdeSupportedLanguage(lpparam);
        } else if (MONETA_PROCESS.equals(lpparam.processName)) {
            // Reserved for optional :moneta personal data management experiments.
        }
    }

    private static void hookAutofillNudge(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    RUNE_CLASS,
                    lpparam.classLoader,
                    "getSUPPORT_AUTOFILL_NUDGE",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(param.getResult())) {
                                return;
                            }
                            if (!shouldUnlockAutofill()) {
                                return;
                            }
                            if (param.thisObject == null) {
                                return;
                            }
                            try {
                                Object supportNowNudge = XposedHelpers.callMethod(
                                        param.thisObject, "getSUPPORT_NOW_NUDGE");
                                if (Boolean.TRUE.equals(supportNowNudge)) {
                                    param.setResult(Boolean.TRUE);
                                    if (LOGGED_AUTOFILL_UNLOCK.compareAndSet(false, true)) {
                                        HookEntry.logI(
                                                "GoodNudgeHook: unlocked Rune.getSUPPORT_AUTOFILL_NUDGE() -> true");
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "GoodNudgeHook: check getSUPPORT_NOW_NUDGE failed", t);
                            }
                        }
                    });
            HookEntry.logI("GoodNudgeHook: hooked Rune.getSUPPORT_AUTOFILL_NUDGE()");
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook Rune.getSUPPORT_AUTOFILL_NUDGE() failed", t);
        }
    }

    private static void hookAutofillLazyInit(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> mgrCls = XposedHelpers.findClassIfExists(
                    AUTOFILL_NUDGE_MANAGER_CLASS, lpparam.classLoader);
            if (mgrCls == null) {
                HookEntry.logE("GoodNudgeHook: AutofillNudgeManager class not found", null);
                return;
            }
            XposedBridge.hookAllMethods(
                    mgrCls,
                    "onFillRequest",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.thisObject == null || !shouldUnlockAutofill()) {
                                return;
                            }
                            try {
                                Object collector = XposedHelpers.getObjectField(
                                        param.thisObject, "assistDataCollector");
                                if (collector == null) {
                                    XposedHelpers.callMethod(param.thisObject, "onConnected");
                                    if (LOGGED_LAZY_INIT.compareAndSet(false, true)) {
                                        HookEntry.logI(
                                                "GoodNudgeHook: lazily initialized AutofillNudgeManager");
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "GoodNudgeHook: lazy init AutofillNudgeManager failed", t);
                            }
                        }
                    });
            HookEntry.logI("GoodNudgeHook: hooked AutofillNudgeManager.onFillRequest()");
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook AutofillNudgeManager.onFillRequest() failed", t);
        }
    }

    private static void hookRecallPersonalDataEntry(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    RECALL_SETTINGS_FRAGMENT_CLASS,
                    lpparam.classLoader,
                    "onCreatePreferences",
                    Bundle.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject == null || !shouldRestorePersonalData()) {
                                return;
                            }
                            try {
                                Object pref = XposedHelpers.callMethod(
                                        param.thisObject,
                                        "findPreference",
                                        KEY_RECALL_PERSONAL_DATA);
                                if (pref != null) {
                                    XposedHelpers.callMethod(pref, "setVisible", true);
                                    if (LOGGED_RECALL_DATA_VISIBLE.compareAndSet(false, true)) {
                                        HookEntry.logI(
                                                "GoodNudgeHook: restored recall_personal_data preference visibility");
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "GoodNudgeHook: restore recall_personal_data failed", t);
                            }
                        }
                    });
            HookEntry.logI(
                    "GoodNudgeHook: hooked NudgeRecallSettingsFragment.onCreatePreferences()");
        } catch (Throwable t) {
            HookEntry.logE(
                    "GoodNudgeHook: hook NudgeRecallSettingsFragment.onCreatePreferences() failed",
                    t);
        }
    }

    private static void hookDomesticChatContentCaptureAllowlist(
            XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    CCS_BASE_CLASS,
                    lpparam.classLoader,
                    "setContentCaptureWhitelist",
                    Set.class,
                    Set.class,
                    new XC_MethodHook() {
                        @Override
                        @SuppressWarnings("unchecked")
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldEnableDomesticChat(PKG_QQ)) {
                                return;
                            }
                            try {
                                Set<String> orig = (param.args != null && param.args.length > 0
                                        && param.args[0] instanceof Set)
                                        ? (Set<String>) param.args[0]
                                        : null;
                                Set<String> merged = orig != null
                                        ? new HashSet<>(orig)
                                        : new HashSet<>();
                                if (merged.add(PKG_QQ)) {
                                    param.args[0] = merged;
                                    if (LOGGED_QQ_CCS_ALLOW.compareAndSet(false, true)) {
                                        HookEntry.logI(
                                                "GoodNudgeHook: added QQ to ContentCapture whitelist (size="
                                                        + merged.size()
                                                        + ")");
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "GoodNudgeHook: inject ContentCapture whitelist failed", t);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook setContentCaptureWhitelist failed", t);
        }
    }

    private static void hookDomesticChatSessionSupport(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> scmCls = XposedHelpers.findClassIfExists(
                    SCREEN_CONTENT_MANAGER_CLASS, lpparam.classLoader);
            if (scmCls == null) {
                HookEntry.logE("GoodNudgeHook: ScreenContentManager class not found", null);
                return;
            }
            XposedBridge.hookAllMethods(
                    scmCls,
                    "loadJsonAndInitAppViewIDEntry",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null
                                    || param.args.length < 2
                                    || !(param.args[1] instanceof ComponentName)) {
                                return;
                            }
                            ComponentName cn = (ComponentName) param.args[1];
                            if (PKG_QQ.equals(cn.getPackageName())
                                    && shouldEnableDomesticChat(PKG_QQ)) {
                                param.setResult(Boolean.TRUE);
                                if (LOGGED_QQ_SPEC_ALLOW.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "GoodNudgeHook: enabled QQ chat session parsing");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook loadJsonAndInitAppViewIDEntry failed", t);
        }
    }

    private static void hookDomesticChatParser(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> parserCls = XposedHelpers.findClassIfExists(
                    LIVE_TRANSLATION_PARSER_CLASS, lpparam.classLoader);
            if (parserCls == null) {
                HookEntry.logE("GoodNudgeHook: LiveTranslationParser class not found", null);
                return;
            }
            XposedBridge.hookAllMethods(
                    parserCls,
                    "parseConversation",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null
                                    || param.args.length < 3
                                    || !PKG_QQ.equals(param.args[2])
                                    || !(param.args[0] instanceof List)) {
                                return;
                            }
                            if (!shouldEnableDomesticChat(PKG_QQ)) {
                                return;
                            }
                            Object parsed = GoodNudgeChatParser.parseQqConversation(
                                    param.thisObject,
                                    (List<?>) param.args[0],
                                    lpparam.classLoader);
                            if (parsed != null) {
                                param.setResult(parsed);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook parseConversation failed", t);
        }
    }

    private static void hookDomesticChatReplyAllowlist(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    POLICYLIST_CLASS,
                    lpparam.classLoader,
                    "getSuggestedReplyPackageAllowlist",
                    new XC_MethodHook() {
                        @Override
                        @SuppressWarnings("unchecked")
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!shouldEnableDomesticChat(PKG_QQ)) {
                                return;
                            }
                            Object res = param.getResult();
                            if (!(res instanceof List)) {
                                return;
                            }
                            List<String> list = (List<String>) res;
                            if (list.contains(PKG_QQ)) {
                                return;
                            }
                            try {
                                list.add(PKG_QQ);
                            } catch (UnsupportedOperationException e) {
                                List<String> copy = new ArrayList<>(list);
                                copy.add(PKG_QQ);
                                param.setResult(copy);
                            }
                            if (LOGGED_QQ_REPLY_ALLOW.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "GoodNudgeHook: added QQ to SuggestedReply allowlist");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE(
                    "GoodNudgeHook: hook getSuggestedReplyPackageAllowlist failed", t);
        }
    }

    private static void hookDomesticChatSmartReplyGate(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Class<?> resolverCls = XposedHelpers.findClassIfExists(
                    SMART_REPLY_RESOLVER_CLASS, lpparam.classLoader);
            if (resolverCls == null) {
                HookEntry.logE("GoodNudgeHook: SmartReplyResolver class not found", null);
                return;
            }
            XposedBridge.hookAllMethods(
                    resolverCls,
                    "execute",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args == null
                                    || param.args.length < 6
                                    || !(param.args[1] instanceof String)) {
                                return;
                            }
                            String pkg = (String) param.args[1];
                            if (!PKG_QQ.equals(pkg) && !sEnabledChatPackages.contains(pkg)) {
                                return;
                            }
                            if (!shouldGenerateChatReplies()
                                    && Boolean.TRUE.equals(param.args[4])) {
                                param.args[4] = Boolean.FALSE;
                                if (LOGGED_CHAT_REPLY_SKIPPED.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "GoodNudgeHook: skipped reply LLM (isSmartReplyOn=false) for "
                                                    + pkg);
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook SmartReplyResolver.execute failed", t);
        }
    }

    private static void hookPdeSupportedLanguage(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod(
                    PDE_UTIL_CLASS,
                    lpparam.classLoader,
                    "isSupportedLanguage",
                    Context.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (Boolean.TRUE.equals(param.getResult())) {
                                return;
                            }
                            if (!shouldFixPdeRecallLanguage()) {
                                return;
                            }
                            if (param.args == null || param.args.length < 2 || param.args[0] == null) {
                                return;
                            }
                            String lang = (param.args[1] instanceof String)
                                    ? (String) param.args[1]
                                    : null;
                            if (lang == null || lang.isEmpty()) {
                                lang = Locale.getDefault().getLanguage();
                            }
                            if (lang == null || lang.isEmpty()) {
                                return;
                            }
                            String norm = lang.toLowerCase(Locale.ROOT);
                            if ("zh".equals(norm)
                                    || norm.startsWith("zh-")
                                    || norm.startsWith("zh_")
                                    || "en".equals(norm)
                                    || norm.startsWith("en-")
                                    || norm.startsWith("en_")) {
                                param.setResult(Boolean.TRUE);
                                if (LOGGED_PDE_LANG_FIX.compareAndSet(false, true)) {
                                    HookEntry.logI(
                                            "GoodNudgeHook: bypassed PdeUtil.isSupportedLanguage("
                                                    + norm
                                                    + ") -> true");
                                }
                            }
                        }
                    });
            HookEntry.logI("GoodNudgeHook: hooked PdeUtil.isSupportedLanguage()");
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook PdeUtil.isSupportedLanguage() failed", t);
        }
    }

    private static boolean shouldFixPdeRecallLanguage() {
        refreshConfigIfNeeded(false);
        return sConfigLoaded && sGoodNudgeEnabled;
    }

    private static boolean shouldEnableDomesticChat(String pkg) {
        refreshConfigIfNeeded(false);
        return sConfigLoaded
                && sGoodNudgeEnabled
                && sUnlockChatRecommend
                && sEnabledChatPackages.contains(pkg);
    }

    private static boolean shouldGenerateChatReplies() {
        refreshConfigIfNeeded(false);
        return !sConfigLoaded || sChatSmartReply;
    }

    private static boolean shouldUnlockAutofill() {
        refreshConfigIfNeeded(false);
        return sConfigLoaded && sGoodNudgeEnabled && sUnlockAutofill;
    }

    private static boolean shouldRestorePersonalData() {
        refreshConfigIfNeeded(false);
        return sConfigLoaded && sGoodNudgeEnabled && sRestorePersonalData;
    }

    private static void refreshConfigIfNeeded(boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && sConfigLoaded && (now - sLastReloadCheckMs) < RELOAD_MIN_INTERVAL_MS) {
            return;
        }
        synchronized (CONFIG_LOCK) {
            now = SystemClock.elapsedRealtime();
            if (!force && sConfigLoaded && (now - sLastReloadCheckMs) < RELOAD_MIN_INTERVAL_MS) {
                return;
            }
            sLastReloadCheckMs = now;
            try {
                XSharedPreferences prefs = sXPrefs;
                if (prefs == null) {
                    prefs = new XSharedPreferences(MODULE_PACKAGE, PUBLIC_PREFS_NAME);
                    sXPrefs = prefs;
                }
                if (!sConfigLoaded || prefs.hasFileChanged()) {
                    prefs.reload();
                }
                if (prefs.contains(KEY_ENABLED)) {
                    boolean nextEnabled = prefs.getBoolean(KEY_ENABLED, false);
                    boolean nextAutofill = prefs.getBoolean(KEY_UNLOCK_AUTOFILL, true);
                    boolean nextRestore = prefs.getBoolean(KEY_RESTORE_PERSONAL_DATA, true);
                    boolean nextChatRecommend =
                            prefs.getBoolean(KEY_UNLOCK_CHAT_RECOMMEND, true);
                    boolean nextChatSmartReply =
                            prefs.getBoolean(KEY_CHAT_SMART_REPLY, true);
                    Set<String> nextChatApps;
                    if (prefs.contains(KEY_CHAT_APPS)) {
                        String rawApps = prefs.getString(KEY_CHAT_APPS, "");
                        Set<String> parsed = new HashSet<>();
                        if (rawApps != null && !rawApps.isEmpty()) {
                            for (String token : rawApps.split(",")) {
                                String trimmed = token.trim();
                                if (!trimmed.isEmpty()) {
                                    parsed.add(trimmed);
                                }
                            }
                        }
                        nextChatApps = Collections.unmodifiableSet(parsed);
                    } else {
                        nextChatApps = Collections.singleton(PKG_QQ);
                    }
                    boolean changed = !sConfigLoaded
                            || nextEnabled != sGoodNudgeEnabled
                            || nextAutofill != sUnlockAutofill
                            || nextRestore != sRestorePersonalData
                            || nextChatRecommend != sUnlockChatRecommend
                            || nextChatSmartReply != sChatSmartReply
                            || !nextChatApps.equals(sEnabledChatPackages);
                    sGoodNudgeEnabled = nextEnabled;
                    sUnlockAutofill = nextAutofill;
                    sRestorePersonalData = nextRestore;
                    sUnlockChatRecommend = nextChatRecommend;
                    sChatSmartReply = nextChatSmartReply;
                    sEnabledChatPackages = nextChatApps;
                    sConfigLoaded = true;
                    LOGGED_CONFIG_MISSING.set(false);
                    LOGGED_CONFIG_ERROR.set(false);
                    if (changed) {
                        HookEntry.logI(
                                "GoodNudgeHook: config loaded via XSharedPreferences (enabled="
                                        + nextEnabled
                                        + ", autofill="
                                        + nextAutofill
                                        + ", restoreData="
                                        + nextRestore
                                        + ", chatRecommend="
                                        + nextChatRecommend
                                        + ", chatApps="
                                        + nextChatApps
                                        + ", chatSmartReply="
                                        + nextChatSmartReply
                                        + ")");
                    }
                } else if (LOGGED_CONFIG_MISSING.compareAndSet(false, true)) {
                    HookEntry.logI(
                            "GoodNudgeHook: goodnudge_prefs not ready yet (open UnlockAI once to sync)");
                }
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE("GoodNudgeHook: XSharedPreferences read failed", t);
                }
            }
        }
    }
}
