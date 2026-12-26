package com.lapp.unlockai;

import android.content.ContentProvider;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Points Visual Cloud Core at the region chosen in NiceGallery. The Photo Editor hands its
 * portrait, photo and pet style requests to this system app, which picks its own server.
 *
 * For any country but China its config server goes by the country of the mobile network, so the
 * reported country code alone does not decide the region. The endpoint is cached in shared
 * preferences and read again for every request, so the hook rewrites it there, as
 * {@link NiceGalleryHook} does inside the editor.
 *
 * The editor decides whether that happens, see {@link NiceGalleryLink}. It keeps its style
 * edition until it restarts, so the switch itself can already differ from the IDs it sends.
 */
public final class NiceGalleryCloudCoreHook {
    private static final String TARGET_PACKAGE = "com.samsung.android.visual.cloudcore";
    private static final Uri CONFIG_URI =
            Uri.parse("content://com.lapp.unlockai.config/nicegallery");
    private static final String CONFIG_METHOD_GET = "get_nicegallery_config";
    private static final String KEY_COUNTRY_ISO = "nicegallery_country_iso";

    private static final String CLASS_CONTEXT_IMPL = "android.app.ContextImpl";
    private static final String CLASS_SEM_SYS_PROPS = "android.os.SemSystemProperties";
    private static final String PROP_COUNTRY_ISO = "ro.csc.countryiso_code";

    private static final String ENDPOINT_PREFS = "lvm_pref";
    private static final String PREF_ENDPOINT = "LVM_SCS_ENDPOINT_ADDRESS_KEY";
    private static final String PREF_SAVED_AT = "LVM_SCS_ENDPOINT_LAST_SAVE_TIME_KEY";
    private static final String PREF_LIFETIME = "LVM_SCS_ENDPOINT_NEXT_CALLABLE_TIME_OFFSET_KEY";
    /** Region the cached endpoint was rewritten for. Absent while the app runs stock. */
    private static final String PREF_REGION = "unlockai_style_region";
    private static final String STOCK_REGION = "";
    private static final String DEFAULT_REGION = "KR";

    /** Own file, so that reading it does not go through the endpoint hook. */
    private static final String STATE_PREFS = "unlockai_nicegallery";
    private static final String STATE_GLOBAL_STYLES = "global_styles";

    private static final long SYNC_TIMEOUT_MS = 2_000L;
    /**
     * Shorter than one request, so every request reads the current switches. The system freezes this
     * app while it is idle, so a content observer would only hear of a change after the next request.
     */
    private static final long SYNC_TTL_MS = 5_000L;

    private static final ExecutorService SYNC_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object RECONCILE_LOCK = new Object();

    /** Region chosen in UnlockAI, or null until UnlockAI answered once. */
    private static volatile String sChosenRegion = null;
    /** Whether the editor sends global style IDs, or null until read from the state file. */
    private static volatile Boolean sGlobalStyles = null;
    /** Country code to report, or STOCK_REGION to leave the real one. */
    private static volatile String sRegion = STOCK_REGION;
    private static volatile long sSyncedAtMs = 0L;
    private static String sLoggedEndpoint = null;
    private static volatile Context sContext = null;
    private static volatile SharedPreferences sEndpointPrefs = null;

    private NiceGalleryCloudCoreHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null
                || lpparam.classLoader == null
                || !TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }
        try {
            // All hooks or none: without the last one the editor would stay on stock styles
            // while this app already used another region. So look all classes up first.
            Class<?> props = XposedHelpers.findClass(CLASS_SEM_SYS_PROPS, lpparam.classLoader);
            Class<?> contextImpl =
                    XposedHelpers.findClass(CLASS_CONTEXT_IMPL, lpparam.classLoader);
            Class<?> provider = XposedHelpers.findClass(
                    NiceGalleryLink.CLOUD_CORE_PROVIDER, lpparam.classLoader);
            hookEndpointPrefs(contextImpl);
            hookCountryCode(props);
            hookStyleLink(provider);
            NiceGalleryConnection.watchCloudCore(
                    lpparam, () -> sContext, NiceGalleryCloudCoreHook::endpointInUse, SYNC_EXECUTOR);
            HookEntry.logI("NiceGalleryCloudCoreHook: installed");
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryCloudCoreHook: install failed", t);
        }
    }

    private static void hookStyleLink(Class<?> provider) {
        XposedHelpers.findAndHookMethod(
                provider,
                "getType",
                Uri.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        String message = NiceGalleryLink.messageOf(param.args[0]);
                        if (message == null) {
                            return;
                        }
                        Context ctx = ((ContentProvider) param.thisObject).getContext();
                        if (NiceGalleryLink.PATH_GLOBAL.equals(message)
                                || NiceGalleryLink.PATH_STOCK.equals(message)) {
                            if (ctx == null) {
                                HookEntry.logI(
                                        "NiceGalleryCloudCoreHook: provider context null for "
                                                + message);
                                return;
                            }
                            rememberStyles(ctx, NiceGalleryLink.PATH_GLOBAL.equals(message));
                        }
                        param.setResult(NiceGalleryLink.ANSWER);
                    }
                });
    }

    /** Kept on disk, because the system can restart this app while the editor stays open. */
    private static void rememberStyles(Context ctx, boolean globalStyles) {
        if (usesGlobalStyles(ctx) == globalStyles) {
            return;
        }
        sGlobalStyles = globalStyles;
        ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(STATE_GLOBAL_STYLES, globalStyles)
                .commit();
        HookEntry.logI(
                "NiceGalleryCloudCoreHook: editor uses "
                        + (globalStyles ? "global" : "stock")
                        + " styles");
    }

    private static boolean usesGlobalStyles(Context ctx) {
        Boolean globalStyles = sGlobalStyles;
        if (globalStyles == null) {
            globalStyles = ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                    .getBoolean(STATE_GLOBAL_STYLES, false);
            sGlobalStyles = globalStyles;
        }
        return globalStyles;
    }

    private static void hookEndpointPrefs(Class<?> contextImpl) {
        XposedHelpers.findAndHookMethod(
                contextImpl,
                "getSharedPreferences",
                String.class,
                int.class,
                new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (ENDPOINT_PREFS.equals(param.args[0])
                                && param.getResult() instanceof SharedPreferences) {
                            try {
                                Context ctx = (Context) param.thisObject;
                                sContext = ctx;
                                sEndpointPrefs = (SharedPreferences) param.getResult();
                                boolean globalStyles = usesGlobalStyles(ctx);
                                if (globalStyles) {
                                    syncIfStale(ctx);
                                }
                                reconcile(sEndpointPrefs, globalStyles);
                            } catch (Throwable t) {
                                HookEntry.logE("NiceGalleryCloudCoreHook: reconcile failed", t);
                            }
                        }
                    }
                });
    }

    private static void hookCountryCode(Class<?> props) {
        XC_MethodHook country = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                boolean isCountry = param.args == null
                        || param.args.length == 0
                        || PROP_COUNTRY_ISO.equals(param.args[0]);
                String region = sRegion;
                if (isCountry && !region.isEmpty()) {
                    param.setResult(region);
                }
            }
        };
        XposedHelpers.findAndHookMethod(props, "getCountryIso", country);
        XposedHelpers.findAndHookMethod(props, "get", String.class, country);
        XposedHelpers.findAndHookMethod(props, "get", String.class, String.class, country);
    }

    /** Reads past the hook, which would rewrite the endpoint that the last request used. */
    private static String endpointInUse() {
        SharedPreferences prefs = sEndpointPrefs;
        return prefs == null ? null : prefs.getString(PREF_ENDPOINT, "");
    }

    /** Moves the cached endpoint to the chosen region, or lets the app fetch its own again. */
    private static void reconcile(SharedPreferences prefs, boolean globalStyles) {
        synchronized (RECONCILE_LOCK) {
            String cachedRegion = prefs.getString(PREF_REGION, STOCK_REGION);
            String region = STOCK_REGION;
            if (globalStyles) {
                region = sChosenRegion;
                if (region == null) {
                    // UnlockAI did not answer yet. Stay with the region of the cached endpoint.
                    region = cachedRegion.isEmpty() ? DEFAULT_REGION : cachedRegion;
                }
            }
            sRegion = region;
            String endpoint = prefs.getString(PREF_ENDPOINT, "");
            if (region.isEmpty()) {
                if (!cachedRegion.isEmpty()) {
                    prefs.edit().remove(PREF_ENDPOINT).remove(PREF_REGION).apply();
                    HookEntry.logI(
                            "NiceGalleryCloudCoreHook: dropped endpoint "
                                    + endpoint
                                    + ", back to stock");
                }
                return;
            }

            // An empty endpoint stays empty. The app then fetches one, which may belong to
            // another region for that single request, and the next read rewrites it.
            String target = NiceGalleryHook.rewriteEndpointCluster(endpoint, region);
            SharedPreferences.Editor editor = prefs.edit();
            boolean edited = false;
            if (!target.equals(endpoint)) {
                editor.putString(PREF_ENDPOINT, target);
                edited = true;
            }
            if (!region.equals(cachedRegion)) {
                editor.putString(PREF_REGION, region);
                edited = true;
            }
            // An expired endpoint would be replaced by whatever region the config server picks.
            long now = System.currentTimeMillis();
            long lifetime = prefs.getLong(PREF_LIFETIME, 0L);
            if (!target.isEmpty()
                    && lifetime > 0L
                    && now - prefs.getLong(PREF_SAVED_AT, 0L) > lifetime / 2L) {
                editor.putLong(PREF_SAVED_AT, now);
                edited = true;
            }
            if (edited) {
                editor.apply();
            }
            if (!target.isEmpty() && !target.equals(sLoggedEndpoint)) {
                sLoggedEndpoint = target;
                HookEntry.logI(
                        "NiceGalleryCloudCoreHook: endpoint "
                                + target
                                + " (was "
                                + endpoint
                                + "), region "
                                + region);
            }
        }
    }

    /** Waits for the chosen region, except on the main thread. */
    private static void syncIfStale(Context ctx) {
        if (!isStale()) {
            return;
        }
        Future<?> sync = SYNC_EXECUTOR.submit(() -> syncBlocking(ctx));
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return;
        }
        try {
            sync.get(SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            HookEntry.logI("NiceGalleryCloudCoreHook: UnlockAI did not answer in time");
        }
    }

    private static boolean isStale() {
        long syncedAt = sSyncedAtMs;
        return syncedAt == 0L || SystemClock.elapsedRealtime() - syncedAt >= SYNC_TTL_MS;
    }

    private static void syncBlocking(Context ctx) {
        if (!isStale()) {
            return;
        }
        try {
            Bundle config =
                    ctx.getContentResolver().call(CONFIG_URI, CONFIG_METHOD_GET, null, null);
            if (config == null) {
                return;
            }
            String iso = config.getString(KEY_COUNTRY_ISO);
            String region = iso == null || iso.trim().isEmpty()
                    ? DEFAULT_REGION
                    : iso.trim().toUpperCase(Locale.US);
            if (!region.equals(sChosenRegion)) {
                HookEntry.logI("NiceGalleryCloudCoreHook: chosen region " + region);
            }
            sChosenRegion = region;
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryCloudCoreHook: config sync failed", t);
        } finally {
            if (sChosenRegion != null) {
                sSyncedAtMs = Math.max(1L, SystemClock.elapsedRealtime());
            }
        }
    }
}
