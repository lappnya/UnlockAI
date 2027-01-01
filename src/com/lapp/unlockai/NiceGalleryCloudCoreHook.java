package com.lapp.unlockai;

import android.content.ContentProvider;
import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Points Visual Cloud Core at the region chosen in NiceGallery at the source (request & config
 * server fetch), without hooking ContextImpl.getSharedPreferences or spoofing endpoint save
 * timestamps. Clearing app data or starting cold hits the selected cluster on the very first
 * request.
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
    private static final String KEY_GLOBAL_STYLES = "nicegallery_global_styles";
    private static final String KEY_REMOVE_VISIBLE_WATERMARK =
            "nicegallery_remove_visible_watermark";

    private static final String CLASS_SEM_SYS_PROPS = "android.os.SemSystemProperties";
    private static final String PROP_COUNTRY_ISO = "ro.csc.countryiso_code";
    private static final String GLOBAL_CONFIG_SERVER = "scs-config-use2.bixbyllm.com";

    private static final String ENDPOINT_PREFS = "lvm_pref";
    private static final String PREF_ENDPOINT = "LVM_SCS_ENDPOINT_ADDRESS_KEY";
    /** Region the cached endpoint belongs to. Absent while the app runs stock. */
    private static final String PREF_REGION = "unlockai_style_region";
    private static final String STOCK_REGION = "";
    private static final String DEFAULT_REGION = "KR";

    private static final String STATE_PREFS = "unlockai_nicegallery";
    private static final String STATE_GLOBAL_STYLES = "global_styles";
    private static final String STATE_SKETCHBOOK_GLOBAL_STYLES = "sketchbook_global_styles";
    private static final String PKG_SKETCHBOOK = "com.samsung.android.app.sketchbook";

    private static final long SYNC_TIMEOUT_MS = 2_000L;
    private static final long SYNC_TTL_MS = 5_000L;

    private static final ExecutorService SYNC_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object RECONCILE_LOCK = new Object();

    private static volatile String sChosenRegion = null;
    private static volatile Boolean sGlobalStyles = null;
    private static volatile Boolean sSketchbookGlobalStyles = null;
    private static volatile Boolean sConfigGlobalStyles = null;
    private static volatile boolean sRemoveVisibleWatermark = false;
    private static volatile String sRegion = STOCK_REGION;
    private static volatile long sSyncedAtMs = 0L;
    private static volatile Context sContext = null;
    private static volatile String sLastEndpoint = null;
    private static volatile Field sConfigServerField = null;
    private static volatile String sCallerMetaClassName = "";
    private static volatile String sCallerPkgFieldName = "";
    private static volatile Field sCallerMetaField = null;
    private static volatile Field sCallerPkgField = null;
    private static volatile String sStockConfigServer = null;
    private static volatile String sLoggedEndpoint = null;
    private static volatile String sLoggedConfigRewrite = null;
    private static volatile String sLoggedCallerRoute = null;

    private NiceGalleryCloudCoreHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null
                || lpparam.classLoader == null
                || !TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }
        try {
            NiceGalleryDexResolver.CloudCoreAnchors anchors =
                    NiceGalleryDexResolver.resolveCloudCoreAnchors(lpparam);
            HookEntry.logI("NiceGalleryCloudCoreHook: DEX anchors " + anchors.summary());
            if (!anchors.hasEndpointHooks()) {
                HookEntry.logI(
                        "NiceGalleryCloudCoreHook: endpoint anchors missing, keeping stock styles");
                return;
            }
            ClassLoader cl = lpparam.classLoader;
            sCallerMetaClassName = anchors.callerMetaClass;
            sCallerPkgFieldName = anchors.callerPkgField;
            Class<?> props = XposedHelpers.findClass(CLASS_SEM_SYS_PROPS, cl);
            Class<?> provider = XposedHelpers.findClass(NiceGalleryLink.CLOUD_CORE_PROVIDER, cl);

            hookRequester(cl, anchors.requesterMethod);
            hookFetchEndpoint(cl, anchors.fetchEndpointMethod);
            hookDeviceUtils(cl, anchors.setMccMethod, anchors.setCountryCodeMethod);
            hookCountryCode(props);
            hookStyleLink(provider);
            NiceGalleryConnection.watchCloudCore(
                    lpparam,
                    anchors.replyParser,
                    () -> sContext,
                    () -> sLastEndpoint,
                    SYNC_EXECUTOR);
            HookEntry.logI("NiceGalleryCloudCoreHook: installed (source-level)");
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryCloudCoreHook: install failed", t);
        }
    }

    private static void hookRequester(ClassLoader cl, String spec)
            throws ReflectiveOperationException {
        Method target = findMethodBySpecAndParams(cl, spec, 3, Context.class);
        XposedBridge.hookMethod(
                target,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.args == null
                                || param.args.length < 1
                                || !(param.args[0] instanceof Context)) {
                            return;
                        }
                        try {
                            Context ctx = (Context) param.args[0];
                            sContext = ctx;
                            String callerPkg = resolveCallerPackage(param.thisObject);
                            boolean globalStyles;
                            if (PKG_SKETCHBOOK.equals(callerPkg)) {
                                syncIfStale(ctx);
                                globalStyles =
                                        sConfigGlobalStyles != null
                                                ? sConfigGlobalStyles
                                                : usesSketchbookGlobalStyles(ctx);
                                rememberSketchbookStyles(ctx, globalStyles);
                            } else {
                                globalStyles = usesGlobalStyles(ctx);
                                if (globalStyles) {
                                    syncIfStale(ctx);
                                }
                            }
                            String routeKey = (callerPkg.isEmpty() ? "<unknown>" : callerPkg)
                                    + ":" + (globalStyles ? "global" : "stock");
                            if (!routeKey.equals(sLoggedCallerRoute)) {
                                sLoggedCallerRoute = routeKey;
                                HookEntry.logI("NiceGalleryCloudCoreHook: route " + routeKey);
                            }
                            prepareEndpointCache(ctx, globalStyles);
                        } catch (Throwable t) {
                            HookEntry.logE("NiceGalleryCloudCoreHook: prepare cache failed", t);
                        }
                    }
                });
    }

    private static void hookFetchEndpoint(ClassLoader cl, String spec)
            throws ReflectiveOperationException {
        Method target = findMethodBySpecAndParams(cl, spec, 2, Context.class);
        XposedBridge.hookMethod(
                target,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (param.thisObject == null) {
                            return;
                        }
                        try {
                            Field field = resolveConfigServerField(param.thisObject);
                            if (field == null) {
                                return;
                            }
                            Object raw = field.get(param.thisObject);
                            String current = raw instanceof String ? ((String) raw).trim() : "";
                            if (!current.isEmpty() && NiceGalleryHook.isChinaEndpoint(current)) {
                                sStockConfigServer = current;
                            }
                            String region = sRegion;
                            if (!region.isEmpty()) {
                                if (current.isEmpty()
                                        || NiceGalleryHook.isChinaEndpoint(current)) {
                                    field.set(param.thisObject, GLOBAL_CONFIG_SERVER);
                                    String key = current + "->" + GLOBAL_CONFIG_SERVER;
                                    if (!key.equals(sLoggedConfigRewrite)) {
                                        sLoggedConfigRewrite = key;
                                        HookEntry.logI(
                                                "NiceGalleryCloudCoreHook: config server "
                                                        + current
                                                        + " -> "
                                                        + GLOBAL_CONFIG_SERVER);
                                    }
                                }
                            } else if (GLOBAL_CONFIG_SERVER.equals(current)
                                    && sStockConfigServer != null) {
                                field.set(param.thisObject, sStockConfigServer);
                                sLoggedConfigRewrite = null;
                                HookEntry.logI(
                                        "NiceGalleryCloudCoreHook: config server restored to "
                                                + sStockConfigServer);
                            }
                        } catch (Throwable t) {
                            HookEntry.logE(
                                    "NiceGalleryCloudCoreHook: rewrite config server failed", t);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        if (param.getThrowable() != null || param.getResult() == null) {
                            return;
                        }
                        try {
                            Object result = param.getResult();
                            Field endpointField = findSingleObjectField(result.getClass());
                            if (endpointField == null) {
                                return;
                            }
                            Object val = endpointField.get(result);
                            if (!(val instanceof String)) {
                                return;
                            }
                            String orig = ((String) val).trim();
                            if (orig.isEmpty()) {
                                return;
                            }
                            String region = sRegion;
                            if (!region.isEmpty()) {
                                String rewritten =
                                        NiceGalleryHook.rewriteEndpointCluster(orig, region);
                                if (!rewritten.equals(orig)) {
                                    endpointField.set(result, rewritten);
                                }
                                sLastEndpoint = rewritten;
                                Context ctx = sContext;
                                if (ctx != null) {
                                    ctx.getSharedPreferences(ENDPOINT_PREFS, Context.MODE_PRIVATE)
                                            .edit()
                                            .putString(PREF_REGION, region)
                                            .apply();
                                }
                                if (!rewritten.equals(sLoggedEndpoint)) {
                                    sLoggedEndpoint = rewritten;
                                    HookEntry.logI(
                                            "NiceGalleryCloudCoreHook: fetched endpoint locked "
                                                    + rewritten
                                                    + " (orig="
                                                    + orig
                                                    + ", region="
                                                    + region
                                                    + ")");
                                }
                            } else {
                                sLastEndpoint = orig;
                            }
                        } catch (Throwable t) {
                            HookEntry.logE(
                                    "NiceGalleryCloudCoreHook: rewrite fetched endpoint failed", t);
                        }
                    }
                });
    }

    private static void hookDeviceUtils(
            ClassLoader cl, String setMccSpec, String setCountrySpec) {
        if (setMccSpec != null && !setMccSpec.isEmpty()) {
            try {
                Method setMcc = findMethodExact(cl, setMccSpec, Context.class, Map.class);
                XposedBridge.hookMethod(
                        setMcc,
                        new XC_MethodHook() {
                            @Override
                            @SuppressWarnings("unchecked")
                            protected void afterHookedMethod(MethodHookParam param) {
                                String region = sRegion;
                                if (!region.isEmpty() && param.getResult() instanceof Map) {
                                    ((Map<String, Object>) param.getResult())
                                            .put("mcc", NiceGalleryHook.mccForCountry(region));
                                }
                            }
                        });
            } catch (Throwable t) {
                HookEntry.logE("NiceGalleryCloudCoreHook: hook setMcc failed", t);
            }
        }
        if (setCountrySpec != null && !setCountrySpec.isEmpty()) {
            try {
                Method setCountry = findMethodExact(cl, setCountrySpec, Context.class, Map.class);
                XposedBridge.hookMethod(
                        setCountry,
                        new XC_MethodHook() {
                            @Override
                            @SuppressWarnings("unchecked")
                            protected void afterHookedMethod(MethodHookParam param) {
                                String region = sRegion;
                                if (!region.isEmpty() && param.getResult() instanceof Map) {
                                    ((Map<String, Object>) param.getResult())
                                            .put(
                                                    "network-country-code",
                                                    region.toLowerCase(Locale.US));
                                }
                            }
                        });
            } catch (Throwable t) {
                HookEntry.logE("NiceGalleryCloudCoreHook: hook setCountryCode failed", t);
            }
        }
    }

    private static void prepareEndpointCache(Context ctx, boolean globalStyles) {
        synchronized (RECONCILE_LOCK) {
            SharedPreferences prefs =
                    ctx.getSharedPreferences(ENDPOINT_PREFS, Context.MODE_PRIVATE);
            String cached = prefs.getString(PREF_ENDPOINT, "").trim();
            String cachedRegion = prefs.getString(PREF_REGION, STOCK_REGION);

            String region = STOCK_REGION;
            if (globalStyles) {
                region = sChosenRegion;
                if (region == null) {
                    region = cachedRegion.isEmpty() ? DEFAULT_REGION : cachedRegion;
                }
            }
            sRegion = region;

            if (region.isEmpty()) {
                if (!cachedRegion.isEmpty()
                        || (!cached.isEmpty() && !NiceGalleryHook.isChinaEndpoint(cached))) {
                    prefs.edit().remove(PREF_ENDPOINT).remove(PREF_REGION).apply();
                    sLastEndpoint = null;
                    sLoggedEndpoint = null;
                    HookEntry.logI(
                            "NiceGalleryCloudCoreHook: dropped endpoint "
                                    + cached
                                    + ", back to stock");
                } else {
                    sLastEndpoint = cached.isEmpty() ? null : cached;
                }
                return;
            }

            String desiredCluster = NiceGalleryHook.clusterForCountry(region);
            boolean mismatch =
                    NiceGalleryHook.isChinaEndpoint(cached)
                            || !cached.toLowerCase(Locale.US).contains("-" + desiredCluster + ".")
                            || (!cachedRegion.isEmpty() && !region.equals(cachedRegion));
            if (!cached.isEmpty() && mismatch) {
                prefs.edit().remove(PREF_ENDPOINT).putString(PREF_REGION, region).apply();
                sLastEndpoint = null;
                sLoggedEndpoint = null;
                HookEntry.logI(
                        "NiceGalleryCloudCoreHook: cleared mismatched endpoint "
                                + cached
                                + " for region "
                                + region);
            } else if (!cached.isEmpty()) {
                if (!region.equals(cachedRegion)) {
                    prefs.edit().putString(PREF_REGION, region).apply();
                }
                sLastEndpoint = cached;
            } else {
                sLastEndpoint = null;
            }
        }
    }

    private static String resolveCallerPackage(Object requester) {
        if (requester == null
                || sCallerMetaClassName.isEmpty()
                || sCallerPkgFieldName.isEmpty()) {
            return "";
        }
        try {
            Field metaField = sCallerMetaField;
            if (metaField == null || metaField.getDeclaringClass() != requester.getClass()) {
                for (Field f : requester.getClass().getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive()) {
                        continue;
                    }
                    f.setAccessible(true);
                    Object candidate = f.get(requester);
                    if (candidate != null
                            && sCallerMetaClassName.equals(candidate.getClass().getName())) {
                        metaField = f;
                        sCallerMetaField = f;
                        break;
                    }
                }
            }
            if (metaField == null) {
                return "";
            }
            Object meta = metaField.get(requester);
            if (meta == null || !sCallerMetaClassName.equals(meta.getClass().getName())) {
                return "";
            }
            Field pkgField = sCallerPkgField;
            if (pkgField == null || pkgField.getDeclaringClass() != meta.getClass()) {
                pkgField = meta.getClass().getDeclaredField(sCallerPkgFieldName);
                pkgField.setAccessible(true);
                sCallerPkgField = pkgField;
            }
            Object raw = pkgField.get(meta);
            return raw instanceof String ? ((String) raw).trim() : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static Field resolveConfigServerField(Object target) {
        Field cached = sConfigServerField;
        if (cached != null) {
            return cached;
        }
        for (Field f : target.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Class<?> type = f.getType();
            if (type != Object.class && type != String.class) {
                continue;
            }
            try {
                f.setAccessible(true);
                Object val = f.get(target);
                if (val instanceof String) {
                    String s = ((String) val).toLowerCase(Locale.US);
                    if (s.contains("bixbyllm") || s.contains("scs-config")) {
                        sConfigServerField = f;
                        return f;
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static Field findSingleObjectField(Class<?> cls) {
        Field match = null;
        for (Field f : cls.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers())) {
                continue;
            }
            Class<?> type = f.getType();
            if (type == Object.class || type == String.class) {
                if (match != null) {
                    return null;
                }
                match = f;
            }
        }
        if (match != null) {
            match.setAccessible(true);
        }
        return match;
    }

    private static Method findMethodBySpecAndParams(
            ClassLoader cl, String spec, int paramCount, Class<?> firstParam)
            throws ReflectiveOperationException {
        int hash = spec.indexOf('#');
        Class<?> cls = Class.forName(spec.substring(0, hash), false, cl);
        String name = spec.substring(hash + 1);
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getName().equals(name)
                    && m.getParameterCount() == paramCount
                    && m.getParameterTypes()[0] == firstParam) {
                return m;
            }
        }
        throw new NoSuchMethodException(spec);
    }

    private static Method findMethodExact(ClassLoader cl, String spec, Class<?>... params)
            throws ReflectiveOperationException {
        int hash = spec.indexOf('#');
        Class<?> cls = Class.forName(spec.substring(0, hash), false, cl);
        String name = spec.substring(hash + 1);
        return cls.getDeclaredMethod(name, params);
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
                        if (NiceGalleryLink.PATH_SKETCHBOOK_QUERY.equals(message)) {
                            if (ctx == null) {
                                HookEntry.logI(
                                        "NiceGalleryCloudCoreHook: provider context null for "
                                                + message);
                                return;
                            }
                            syncFreshBlocking(ctx);
                            boolean globalStyles =
                                    sConfigGlobalStyles != null
                                            ? sConfigGlobalStyles
                                            : usesSketchbookGlobalStyles(ctx);
                            rememberSketchbookStyles(ctx, globalStyles);
                            param.setResult(
                                    NiceGalleryLink.encodeSketchbookState(
                                            globalStyles, sRemoveVisibleWatermark));
                            return;
                        }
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

    /** Kept separately from Photo Editor so live SketchBook toggles never override a latched editor. */
    private static void rememberSketchbookStyles(Context ctx, boolean globalStyles) {
        if (usesSketchbookGlobalStyles(ctx) == globalStyles) {
            return;
        }
        sSketchbookGlobalStyles = globalStyles;
        ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(STATE_SKETCHBOOK_GLOBAL_STYLES, globalStyles)
                .commit();
        HookEntry.logI(
                "NiceGalleryCloudCoreHook: sketchbook uses "
                        + (globalStyles ? "global" : "stock")
                        + " styles");
    }

    private static boolean usesSketchbookGlobalStyles(Context ctx) {
        Boolean globalStyles = sSketchbookGlobalStyles;
        if (globalStyles == null) {
            globalStyles = ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                    .getBoolean(STATE_SKETCHBOOK_GLOBAL_STYLES, false);
            sSketchbookGlobalStyles = globalStyles;
        }
        return globalStyles;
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

    /** Waits for the chosen region, except on the main thread. */
    private static void syncIfStale(Context ctx) {
        if (!isStale()) {
            return;
        }
        Future<?> sync = SYNC_EXECUTOR.submit(() -> syncBlocking(ctx, false));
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

    /** Forces a fresh config read from UnlockAI (used by the SketchBook bridge query). */
    private static void syncFreshBlocking(Context ctx) {
        Future<?> sync = SYNC_EXECUTOR.submit(() -> syncBlocking(ctx, true));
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

    private static void syncBlocking(Context ctx, boolean force) {
        if (!force && !isStale()) {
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
            if (config.containsKey(KEY_GLOBAL_STYLES)) {
                sConfigGlobalStyles = config.getBoolean(KEY_GLOBAL_STYLES, false);
            }
            sRemoveVisibleWatermark = config.getBoolean(KEY_REMOVE_VISIBLE_WATERMARK, false);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryCloudCoreHook: config sync failed", t);
        } finally {
            if (sChosenRegion != null) {
                sSyncedAtMs = Math.max(1L, SystemClock.elapsedRealtime());
            }
        }
    }
}
