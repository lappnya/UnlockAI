package com.lapp.unlockai;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Minimal Step 1.1 hook for Samsung Smart Suggestions (Now Nudge).
 * Only unlocks Rune.getSUPPORT_AUTOFILL_NUDGE() in the main process when
 * SUPPORT_NOW_NUDGE is already enabled. Does not alter Rune.isChineseModel().
 */
public final class GoodNudgeHook {
    private static final String TARGET_PACKAGE = "com.samsung.android.smartsuggestions";
    private static final String MONETA_PROCESS = "com.samsung.android.smartsuggestions:moneta";
    private static final String RUNE_CLASS = "com.samsung.android.smartsuggestions.featureconfig.rune.Rune";

    private static final AtomicBoolean LOGGED_AUTOFILL_UNLOCK = new AtomicBoolean(false);

    private GoodNudgeHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        if (TARGET_PACKAGE.equals(lpparam.processName)) {
            hookAutofillNudge(lpparam);
        } else if (MONETA_PROCESS.equals(lpparam.processName)) {
            // Reserved for Step 1.2 (:moneta personal data management subprocess).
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
                            if (param.thisObject == null) {
                                return;
                            }
                            try {
                                Object supportNowNudge = XposedHelpers.callMethod(
                                        param.thisObject, "getSUPPORT_NOW_NUDGE");
                                if (Boolean.TRUE.equals(supportNowNudge)) {
                                    param.setResult(Boolean.TRUE);
                                    if (LOGGED_AUTOFILL_UNLOCK.compareAndSet(false, true)) {
                                        HookEntry.logI("GoodNudgeHook: unlocked Rune.getSUPPORT_AUTOFILL_NUDGE() -> true");
                                    }
                                }
                            } catch (Throwable t) {
                                HookEntry.logE("GoodNudgeHook: check getSUPPORT_NOW_NUDGE failed", t);
                            }
                        }
                    });
            HookEntry.logI("GoodNudgeHook: hooked Rune.getSUPPORT_AUTOFILL_NUDGE()");
        } catch (Throwable t) {
            HookEntry.logE("GoodNudgeHook: hook Rune.getSUPPORT_AUTOFILL_NUDGE() failed", t);
        }
    }
}
