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
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Samsung Internet (com.sec.android.app.sbrowser) hooks for the US edition and Ask AI.
 * Syncs main switch and US edition state from UnlockAI's
 * isolated ContentProvider endpoint (content://com.lapp.unlockai.config/askai).
 */
public final class SBrowserHook {
    private static final String TARGET_PACKAGE = "com.sec.android.app.sbrowser";
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/askai");
    private static final String CONFIG_METHOD_GET = "get_askai_config";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_BYPASS_COUNTRY = "askai_bypass_country";

    private static final int UNLOCK_AI_VERSION = 1;
    private static final String CONFIG_CACHE_FILE = "unlockai_sbrowser_config.properties";
    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    /** Shorter, because the saved settings are at hand when UnlockAI does not answer in time. */
    private static final long CACHED_SYNC_TIMEOUT_MS = 120L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object REFRESH_LOCK = new Object();
    private static final Object CACHE_IO_LOCK = new Object();
    private static final AtomicBoolean LOGGED_VERSION_BYPASS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_COUNTRY_BYPASS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);

    private static volatile Context sAppContext;
    private static volatile boolean sAskAiEnabled = false;
    private static volatile boolean sBypassCountry = true;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;
    private static volatile SBrowserDexResolver.Anchors sFallbackAnchors;

    private SBrowserHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        // Skip Chromium/Terrace sandboxed renderer and helper subprocesses.
        if (!TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }

        hookApplicationLifecycle();
        hookWebAgentAiVersion(lpparam);
        if (SBrowserUsEdition.hook(lpparam.classLoader)) {
            hookEarlyStart();
        } else {
            // Browser versions without these names keep the single check that was unlocked before.
            hookCountryExclusion(lpparam);
        }
    }

    private static SBrowserDexResolver.Anchors getFallbackAnchors(
            XC_LoadPackage.LoadPackageParam lpparam) {
        SBrowserDexResolver.Anchors cached = sFallbackAnchors;
        if (cached != null) {
            return cached;
        }
        synchronized (REFRESH_LOCK) {
            if (sFallbackAnchors == null) {
                sFallbackAnchors = SBrowserDexResolver.resolve(lpparam);
                HookEntry.logI("SBrowserHook: fallback DEX anchors resolved: "
                        + sFallbackAnchors.summary());
            }
            return sFallbackAnchors;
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
                                SBrowserUsEdition.decide(wantsUsEdition());
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SBrowserHook: hook Application.onCreate failed", t);
        }
    }

    /** The browser asks for its country before onCreate, so the settings are needed here. */
    private static void hookEarlyStart() {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "attach",
                    Context.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!SBrowserUsEdition.isDecided()
                                    && param.args[0] instanceof Context) {
                                decideEarly((Context) param.args[0]);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("SBrowserHook: hook Application.attach failed", t);
        }
    }

    private static void decideEarly(Context base) {
        try {
            // A switch changed while the browser was closed is only known to UnlockAI.
            boolean cached = loadLocalCache(base);
            Future<?> sync = CONFIG_EXECUTOR.submit(() -> refreshConfigSync(base, true));
            try {
                sync.get(
                        cached ? CACHED_SYNC_TIMEOUT_MS : INIT_SYNC_TIMEOUT_MS,
                        TimeUnit.MILLISECONDS);
            } catch (TimeoutException ignored) {
            }
            if (sConfigLoaded) {
                SBrowserUsEdition.decide(wantsUsEdition());
            }
        } catch (Throwable t) {
            HookEntry.logE("SBrowserHook: early settings failed", t);
        }
    }

    private static boolean wantsUsEdition() {
        return sConfigLoaded && sAskAiEnabled && sBypassCountry;
    }

    private static void hookWebAgentAiVersion(XC_LoadPackage.LoadPackageParam lpparam) {
        XC_MethodHook versionHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                Context argCtx =
                        (param.args != null && param.args.length > 0 && param.args[0] instanceof Context)
                                ? (Context) param.args[0]
                                : null;
                if (!shouldUnlockAskAi(argCtx)) {
                    return;
                }
                Object result = param.getResult();
                if (result instanceof Integer) {
                    int orig = (Integer) result;
                    if (orig > UNLOCK_AI_VERSION || orig <= 0) {
                        param.setResult(UNLOCK_AI_VERSION);
                        if (LOGGED_VERSION_BYPASS.compareAndSet(false, true)) {
                            HookEntry.logI(
                                    "SBrowserHook: getWebAgentAiVersion overridden ("
                                            + orig
                                            + " -> "
                                            + UNLOCK_AI_VERSION
                                            + ")");
                        }
                    }
                }
            }
        };
        try {
            Class<?> fixedCls = XposedHelpers.findClassIfExists(
                    "com.sec.android.app.sbrowser.common.artificial_intelligence.WebAgentFeatureUtils",
                    lpparam.classLoader);
            if (fixedCls != null) {
                fixedCls.getDeclaredMethod("getWebAgentAiVersion", Context.class);
                XposedHelpers.findAndHookMethod(
                        fixedCls,
                        "getWebAgentAiVersion",
                        Context.class,
                        versionHook);
                return;
            }
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            HookEntry.logE("SBrowserHook: hookWebAgentAiVersion failed", t);
            return;
        }
        try {
            SBrowserDexResolver.Anchors anchors = getFallbackAnchors(lpparam);
            if (!anchors.hasWebAgentVersion()) {
                HookEntry.logE("SBrowserHook: webAgentAiVersion fallback anchor not found", null);
                return;
            }
            XposedHelpers.findAndHookMethod(
                    anchors.webAgentVersionClass,
                    lpparam.classLoader,
                    anchors.webAgentVersionMethod,
                    Context.class,
                    versionHook);
        } catch (Throwable t) {
            HookEntry.logE("SBrowserHook: hookWebAgentAiVersion fallback failed", t);
        }
    }

    private static void hookCountryExclusion(XC_LoadPackage.LoadPackageParam lpparam) {
        XC_MethodHook countryHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!shouldBypassCountryExclusion()) {
                    return;
                }
                Object result = param.getResult();
                if (Boolean.TRUE.equals(result)) {
                    param.setResult(Boolean.FALSE);
                    if (LOGGED_COUNTRY_BYPASS.compareAndSet(false, true)) {
                        HookEntry.logI(
                                "SBrowserHook: shouldExcludeAIEngine overridden (true -> false)");
                    }
                }
            }
        };
        try {
            Class<?> fixedCls = XposedHelpers.findClassIfExists(
                    "com.sec.android.app.sbrowser.common.device.CountryUtil",
                    lpparam.classLoader);
            if (fixedCls != null) {
                fixedCls.getDeclaredMethod("shouldExcludeAIEngine");
                XposedHelpers.findAndHookMethod(
                        fixedCls,
                        "shouldExcludeAIEngine",
                        countryHook);
                return;
            }
        } catch (NoSuchMethodException ignored) {
        } catch (Throwable t) {
            HookEntry.logE("SBrowserHook: hookCountryExclusion failed", t);
            return;
        }
        try {
            SBrowserDexResolver.Anchors anchors = getFallbackAnchors(lpparam);
            if (!anchors.hasCountryExclude()) {
                HookEntry.logE("SBrowserHook: countryExclude fallback anchor not found", null);
                return;
            }
            XposedHelpers.findAndHookMethod(
                    anchors.countryExcludeClass,
                    lpparam.classLoader,
                    anchors.countryExcludeMethod,
                    countryHook);
        } catch (Throwable t) {
            HookEntry.logE("SBrowserHook: hookCountryExclusion fallback failed", t);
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
                HookEntry.logE("SBrowserHook: registerConfigObserver failed", t);
            }
        }
    }

    private static boolean shouldUnlockAskAi(Context hintCtx) {
        ensureConfigFresh(hintCtx);
        return sConfigLoaded && sAskAiEnabled;
    }

    private static boolean shouldBypassCountryExclusion() {
        ensureConfigFresh(null);
        return wantsUsEdition();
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
                boolean nextBypass = res.getBoolean(KEY_BYPASS_COUNTRY, true);
                shouldSaveCache = !sConfigLoaded
                        || sAskAiEnabled != nextEnabled
                        || sBypassCountry != nextBypass;
                sAskAiEnabled = nextEnabled;
                sBypassCountry = nextBypass;
                sConfigLoaded = true;
                sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
                LOGGED_CONFIG_ERROR.set(false);
                if (SBrowserUsEdition.isDecided()
                        && SBrowserUsEdition.isActive() != wantsUsEdition()) {
                    HookEntry.logI("SBrowserHook: edition choice changed, waits for a restart");
                }
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE("SBrowserHook: refreshConfigSync failed", t);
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
                sAskAiEnabled = Boolean.parseBoolean(enabledVal);
                String bypassVal = props.getProperty(KEY_BYPASS_COUNTRY);
                sBypassCountry = bypassVal == null || Boolean.parseBoolean(bypassVal);
                sConfigLoaded = true;
                return true;
            } catch (Throwable t) {
                HookEntry.logE("SBrowserHook: loadLocalCache failed", t);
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
            props.setProperty(KEY_ENABLED, String.valueOf(sAskAiEnabled));
            props.setProperty(KEY_BYPASS_COUNTRY, String.valueOf(sBypassCountry));
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                props.store(fos, "UnlockAI AskAI config cache");
            } catch (Throwable t) {
                tmp.delete();
                HookEntry.logE("SBrowserHook: saveLocalCache failed", t);
                return;
            }
            if (!tmp.renameTo(cacheFile)) {
                tmp.delete();
            }
        }
    }
}
