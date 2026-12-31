package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import android.database.ContentObserver;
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
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * GoodNudge hook for Samsung Smart Suggestions (Now Nudge).
 * Syncs master switch and sub-switches from UnlockAI's isolated ContentProvider
 * endpoint (content://com.lapp.unlockai.config/goodnudge).
 * - Unlocks Rune.getSUPPORT_AUTOFILL_NUDGE() in the main process when enabled.
 * - Lazily initializes AutofillNudgeManager.assistDataCollector on demand if the
 *   switch is turned on after service startup.
 * - Restores visibility of recall_personal_data in NudgeRecallSettingsFragment.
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

    private static final Uri CONFIG_URI =
            Uri.parse("content://com.lapp.unlockai.config/goodnudge");
    private static final String CONFIG_METHOD_GET = "get_goodnudge_config";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_UNLOCK_AUTOFILL = "goodnudge_unlock_autofill";
    private static final String KEY_RESTORE_PERSONAL_DATA = "goodnudge_restore_personal_data";

    private static final String CONFIG_CACHE_FILE = "unlockai_goodnudge_config.properties";
    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();
    private static final Object CACHE_IO_LOCK = new Object();
    private static final AtomicBoolean LOGGED_AUTOFILL_UNLOCK = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_RECALL_DATA_VISIBLE = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_LAZY_INIT = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);

    private static volatile Context sAppContext;
    private static volatile boolean sGoodNudgeEnabled = false;
    private static volatile boolean sUnlockAutofill = true;
    private static volatile boolean sRestorePersonalData = true;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    private GoodNudgeHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        if (TARGET_PACKAGE.equals(lpparam.processName)) {
            hookApplicationLifecycle();
            hookAutofillNudge(lpparam);
            hookAutofillLazyInit(lpparam);
            hookRecallPersonalDataEntry(lpparam);
        } else if (MONETA_PROCESS.equals(lpparam.processName)) {
            // Reserved for optional :moneta personal data management experiments.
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
            HookEntry.logE("GoodNudgeHook: hook Application.onCreate failed", t);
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
                            if (!shouldUnlockAutofill(null)) {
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
                            if (param.thisObject == null || !shouldUnlockAutofill(null)) {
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
                            if (param.thisObject == null || !shouldRestorePersonalData(null)) {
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

    private static void ensureInitialized(Context ctx) {
        Context appCtx = ctx.getApplicationContext();
        if (appCtx == null) {
            appCtx = ctx;
        }
        sAppContext = appCtx;
        boolean loadedFromCache = loadLocalCache(appCtx);
        registerConfigObserverOnce(appCtx);
        final Context refreshCtx = appCtx;
        Future<?> initFuture = CONFIG_EXECUTOR.submit(() -> refreshConfigSync(refreshCtx, true));
        if (!loadedFromCache && !sConfigLoaded) {
            try {
                initFuture.get(INIT_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
            }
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
                HookEntry.logE("GoodNudgeHook: registerConfigObserver failed", t);
            }
        }
    }

    private static boolean shouldUnlockAutofill(Context hintCtx) {
        ensureConfigFresh(hintCtx);
        return sConfigLoaded && sGoodNudgeEnabled && sUnlockAutofill;
    }

    private static boolean shouldRestorePersonalData(Context hintCtx) {
        ensureConfigFresh(hintCtx);
        return sConfigLoaded && sGoodNudgeEnabled && sRestorePersonalData;
    }

    private static void ensureConfigFresh(Context hintCtx) {
        Context ctx = resolveAppContext(hintCtx);
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!sConfigLoaded) {
            boolean retryReady = sLastAttemptElapsedMs == 0L
                    || now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS;
            if (retryReady) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    final Context refreshCtx = ctx;
                    try {
                        CONFIG_EXECUTOR.submit(() -> refreshConfigSync(refreshCtx, false))
                                .get(INIT_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    } catch (Throwable ignored) {
                    }
                } else {
                    refreshConfigSync(ctx, false);
                }
            }
            return;
        }
        boolean ttlExpired = sLastRefreshElapsedMs == 0L
                || now - sLastRefreshElapsedMs >= CONFIG_TTL_MS;
        boolean retryReady = sLastAttemptElapsedMs == 0L
                || now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS;
        if (ttlExpired && retryReady) {
            sLastAttemptElapsedMs = now;
            final Context refreshCtx = ctx;
            CONFIG_EXECUTOR.execute(() -> refreshConfigSync(refreshCtx, false));
        }
    }

    private static Context resolveAppContext(Context hintCtx) {
        Context cached = sAppContext;
        if (cached != null) {
            return cached;
        }
        if (hintCtx != null) {
            ensureInitialized(hintCtx);
            return sAppContext;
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
            if (sConfigLoaded
                    && sLastRefreshElapsedMs != 0L
                    && now - sLastRefreshElapsedMs < CONFIG_TTL_MS) {
                return;
            }
            if (!sConfigLoaded
                    && sLastAttemptElapsedMs != 0L
                    && now - sLastAttemptElapsedMs < CONFIG_RETRY_BACKOFF_MS) {
                return;
            }
        }
        boolean shouldSaveCache = false;
        synchronized (REFRESH_LOCK) {
            now = SystemClock.elapsedRealtime();
            if (!force) {
                if (sConfigLoaded
                        && sLastRefreshElapsedMs != 0L
                        && now - sLastRefreshElapsedMs < CONFIG_TTL_MS) {
                    return;
                }
                if (!sConfigLoaded
                        && sLastAttemptElapsedMs != 0L
                        && now - sLastAttemptElapsedMs < CONFIG_RETRY_BACKOFF_MS) {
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
                boolean nextEnabled = res.getBoolean(KEY_ENABLED, false);
                boolean nextAutofill = res.getBoolean(KEY_UNLOCK_AUTOFILL, true);
                boolean nextRestoreData = res.getBoolean(KEY_RESTORE_PERSONAL_DATA, true);
                shouldSaveCache = !sConfigLoaded
                        || sGoodNudgeEnabled != nextEnabled
                        || sUnlockAutofill != nextAutofill
                        || sRestorePersonalData != nextRestoreData;
                sGoodNudgeEnabled = nextEnabled;
                sUnlockAutofill = nextAutofill;
                sRestorePersonalData = nextRestoreData;
                sConfigLoaded = true;
                sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
                LOGGED_CONFIG_ERROR.set(false);
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE("GoodNudgeHook: refreshConfigSync failed", t);
                }
            }
        }
        if (shouldSaveCache) {
            saveLocalCache(ctx);
        }
    }

    private static boolean loadLocalCache(Context ctx) {
        if (ctx == null) {
            return false;
        }
        synchronized (CACHE_IO_LOCK) {
            File cacheFile = new File(ctx.getCacheDir(), CONFIG_CACHE_FILE);
            if (!cacheFile.isFile()) {
                return false;
            }
            Properties props = new Properties();
            try (FileInputStream fis = new FileInputStream(cacheFile)) {
                props.load(fis);
                String enabledVal = props.getProperty(KEY_ENABLED);
                if (enabledVal == null) {
                    return false;
                }
                sGoodNudgeEnabled = Boolean.parseBoolean(enabledVal);
                String autofillVal = props.getProperty(KEY_UNLOCK_AUTOFILL);
                sUnlockAutofill = autofillVal == null || Boolean.parseBoolean(autofillVal);
                String restoreVal = props.getProperty(KEY_RESTORE_PERSONAL_DATA);
                sRestorePersonalData = restoreVal == null || Boolean.parseBoolean(restoreVal);
                sConfigLoaded = true;
                return true;
            } catch (Throwable t) {
                HookEntry.logE("GoodNudgeHook: loadLocalCache failed", t);
                return false;
            }
        }
    }

    private static void saveLocalCache(Context ctx) {
        if (ctx == null) {
            return;
        }
        synchronized (CACHE_IO_LOCK) {
            File cacheDir = ctx.getCacheDir();
            if (cacheDir == null) {
                return;
            }
            File cacheFile = new File(cacheDir, CONFIG_CACHE_FILE);
            File tmp = new File(cacheDir, CONFIG_CACHE_FILE + ".tmp." + Process.myPid());
            Properties props = new Properties();
            props.setProperty(KEY_ENABLED, String.valueOf(sGoodNudgeEnabled));
            props.setProperty(KEY_UNLOCK_AUTOFILL, String.valueOf(sUnlockAutofill));
            props.setProperty(KEY_RESTORE_PERSONAL_DATA, String.valueOf(sRestorePersonalData));
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                props.store(fos, "UnlockAI GoodNudge config cache");
            } catch (Throwable t) {
                tmp.delete();
                HookEntry.logE("GoodNudgeHook: saveLocalCache failed", t);
                return;
            }
            if (!tmp.renameTo(cacheFile)) {
                tmp.delete();
            }
        }
    }
}
