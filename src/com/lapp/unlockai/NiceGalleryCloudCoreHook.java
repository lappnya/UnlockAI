package com.lapp.unlockai;

import android.content.ContentProvider;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Points Visual Cloud Core at the region chosen in NiceGallery at the source (request & config
 * server fetch), without hooking ContextImpl.getSharedPreferences or spoofing endpoint save
 * timestamps. Clearing app data or starting cold hits the selected cluster on the very first
 * request.
 *
 * Several apps share this service. Only the requests of the Photo Editor and of Creative Studio are
 * redirected, each with its own switch, because only their styles are changed too. A request reads
 * the saved endpoint, fetches a new one if needed, and builds its header in one go on one thread.
 * So all changes apply to that thread and for that time only, and the endpoint abroad is kept in a
 * file of its own.
 *
 * Styles that only exist in China can stay on the server there. Both apps put a mark before the
 * name of such a style, which is removed here before the service reads it.
 *
 * The editor decides whether that happens, see {@link NiceGalleryLink}. It keeps its style
 * edition until it restarts, so the switch itself can already differ from the IDs it sends.
 */
public final class NiceGalleryCloudCoreHook {
    private static final String TARGET_PACKAGE = "com.samsung.android.visual.cloudcore";
    private static final String EDITOR_PACKAGE = "com.sec.android.mimage.photoretouching";
    private static final String STUDIO_PACKAGE = "com.samsung.android.app.sketchbook";
    private static final Uri CONFIG_URI =
            Uri.parse("content://com.lapp.unlockai.config/nicegallery");
    private static final String CONFIG_METHOD_GET = "get_nicegallery_config";
    private static final String KEY_COUNTRY_ISO = "nicegallery_country_iso";
    private static final String KEY_GLOBAL_STUDIO = "nicegallery_global_studio";
    private static final String KEY_STUDIO_HIDE_MARK = "nicegallery_studio_hide_mark";
    private static final String KEY_KEEP_CHINA_ONLY = "keep_china_only";

    /** Where Samsung's client puts the name of the style. */
    private static final String REQUEST_PORTRAIT_STYLE = "portraitStyle";
    private static final String REQUEST_VERSION = "serviceVersion";
    private static final String REQUEST_DESIGN = "mmDesignImage";
    private static final String REQUEST_DESIGN_STYLE = "designImageStyle";
    private static final int MAX_CHINA_REQUESTS = 64;

    private static final String CLASS_SEM_SYS_PROPS = "android.os.SemSystemProperties";
    private static final String PROP_COUNTRY_ISO = "ro.csc.countryiso_code";
    private static final String GLOBAL_CONFIG_SERVER = "scs-config-use2.bixbyllm.com";

    private static final String ENDPOINT_PREFS = "lvm_pref";
    private static final String OWN_ENDPOINT_PREFS = "unlockai_lvm_pref";
    private static final String PREF_ENDPOINT = "LVM_SCS_ENDPOINT_ADDRESS_KEY";
    /** Region the cached endpoint belongs to. Absent while the app runs stock. */
    private static final String PREF_REGION = "unlockai_style_region";
    private static final String STOCK_REGION = "";
    private static final String DEFAULT_REGION = "KR";

    private static final String STATE_PREFS = "unlockai_nicegallery";
    private static final String STATE_GLOBAL_STYLES = "global_styles";
    private static final String STATE_STUDIO = "studio_switches";

    private static final long SYNC_TIMEOUT_MS = 2_000L;
    private static final long SYNC_TTL_MS = 5_000L;
    private static final long START_TIMEOUT_MS = 15_000L;

    private static final ExecutorService SYNC_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Object RECONCILE_LOCK = new Object();
    /** The service keeps the endpoint of the current request in one shared field. */
    private static final ReentrantLock START_LOCK = new ReentrantLock();
    private static final ThreadLocal<Start> STARTING = new ThreadLocal<>();
    private static final int MAX_TRACKED_REQUESTS = 64;
    private static final List<TrackedRequest> TRACKED_REQUESTS = new ArrayList<>();

    private static final class TrackedRequest {
        final WeakReference<Object> request;
        final String kind;
        volatile String endpoint;

        TrackedRequest(Object request, String kind) {
            this.request = new WeakReference<>(request);
            this.kind = kind;
        }
    }
    /** The numbers of the latest requests for a style from China. */
    private static final Set<Long> CHINA_REQUESTS = new LinkedHashSet<>();
    private static final ThreadLocal<Boolean> CHINA_ARRIVING = new ThreadLocal<>();

    private static volatile String sChosenRegion = null;
    private static volatile Boolean sGlobalStyles = null;
    /** Whether this version of the service can leave marked requests in China. */
    private static volatile boolean sCanKeepChina = false;
    /** What Creative Studio was told last. It runs with that until it restarts. */
    private static volatile Integer sStudioSwitches = null;
    private static volatile int sChosenStudioSwitches = NiceGalleryLink.STUDIO_UNKNOWN;
    private static volatile long sSyncedAtMs = 0L;
    private static volatile Context sContext = null;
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
            try {
                hookEnvelope(cl, anchors.envelopeClass);
                sCanKeepChina = true;
            } catch (ReflectiveOperationException e) {
                HookEntry.logE("NiceGalleryCloudCoreHook: styles from China not available", e);
            }
            hookStyleLink(provider);
            NiceGalleryConnection.watchCloudCore(
                    lpparam,
                    anchors.replyParser,
                    () -> sContext,
                    NiceGalleryCloudCoreHook::resolveReplyTarget,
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
                        // The method runs again without a context when the reply arrives.
                        if (param.args == null
                                || param.args.length < 1
                                || !(param.args[0] instanceof Context)) {
                            return;
                        }
                        Start start = new Start();
                        STARTING.set(start);
                        try {
                            Context ctx = (Context) param.args[0];
                            sContext = ctx;
                            boolean globalStyles = usesGlobalStyles(ctx);
                            boolean globalStudio = usesGlobalStudio(ctx);
                            String caller = resolveCallerPackage(param.thisObject);
                            if (caller.isEmpty()) {
                                caller = callerOf(ctx, param.thisObject);
                            }
                            start.editor = EDITOR_PACKAGE.equals(caller);
                            start.studio = !start.editor && STUDIO_PACKAGE.equals(caller);
                            boolean redirect = start.editor
                                    ? globalStyles
                                    : globalStudio && start.studio;
                            if (redirect && param.args.length > 1
                                    && isChinaRequest(param.args[1])) {
                                redirect = false;
                                HookEntry.logI("NiceGalleryCloudCoreHook: a style from China, "
                                        + "this request stays there");
                            }
                            if (redirect) {
                                syncIfStale(ctx);
                            }
                            String routeKey = (caller == null || caller.isEmpty()
                                            ? "<other>" : caller)
                                    + ":" + (redirect ? "global" : "stock");
                            if (!routeKey.equals(sLoggedCallerRoute)) {
                                sLoggedCallerRoute = routeKey;
                                HookEntry.logI("NiceGalleryCloudCoreHook: route " + routeKey);
                            }
                            if (globalStyles || globalStudio) {
                                start.locked = START_LOCK.tryLock(
                                        START_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                            }
                            if (redirect) {
                                ctx = new OwnEndpointContext(ctx);
                                param.args[0] = ctx;
                                start.region = chosenRegion(ctx);
                            }
                            if ((start.editor || start.studio)
                                    && param.args.length > 1
                                    && param.args[1] != null) {
                                start.tracked = rememberTrackedRequest(
                                        param.args[1],
                                        start.editor
                                                ? NiceGalleryConnection.KIND_STYLES
                                                : NiceGalleryConnection.KIND_STUDIO);
                            }
                            prepareEndpointCache(ctx, start);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } catch (Throwable t) {
                            HookEntry.logE("NiceGalleryCloudCoreHook: prepare cache failed", t);
                        }
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        Start start = STARTING.get();
                        if (start == null || param.args == null || param.args.length < 1
                                || param.args[0] == null) {
                            return;
                        }
                        STARTING.remove();
                        if (start.locked) {
                            START_LOCK.unlock();
                        }
                    }
                });
    }

    /**
     * Every request arrives in one bundle and gets a number, which it keeps until it is sent. So
     * the mark is noted down with that number, and the service only sees the real style name.
     */
    private static void hookEnvelope(ClassLoader cl, String className)
            throws ReflectiveOperationException {
        Class<?> envelope = Class.forName(className, false, cl);
        Field number = null;
        for (Field field : envelope.getDeclaredFields()) {
            if (field.getType() == long.class && !Modifier.isStatic(field.getModifiers())) {
                if (number != null) {
                    throw new NoSuchFieldException("more than one number in " + className);
                }
                number = field;
            }
        }
        if (number == null) {
            throw new NoSuchFieldException("no number in " + className);
        }
        number.setAccessible(true);
        Field requestNumber = number;
        XposedBridge.hookMethod(
                envelope.getDeclaredConstructor(Bundle.class),
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        CHINA_ARRIVING.set(takeMark((Bundle) param.args[0]));
                    }

                    @Override
                    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                        boolean china = Boolean.TRUE.equals(CHINA_ARRIVING.get());
                        CHINA_ARRIVING.remove();
                        if (!china || param.getThrowable() != null) {
                            return;
                        }
                        synchronized (CHINA_REQUESTS) {
                            CHINA_REQUESTS.add(requestNumber.getLong(param.thisObject));
                            if (CHINA_REQUESTS.size() > MAX_CHINA_REQUESTS) {
                                CHINA_REQUESTS.remove(CHINA_REQUESTS.iterator().next());
                            }
                        }
                    }
                });
    }

    private static boolean takeMark(Bundle request) {
        if (request == null) {
            return false;
        }
        boolean portrait = takeMark(request, REQUEST_PORTRAIT_STYLE);
        if (portrait) {
            // The editor only sets it outside China, and the server there answers with error 8523.
            request.remove(REQUEST_VERSION);
        }
        Bundle design = request.getBundle(REQUEST_DESIGN);
        if (design == null || !takeMark(design, REQUEST_DESIGN_STYLE)) {
            return portrait;
        }
        request.putBundle(REQUEST_DESIGN, design);
        return true;
    }

    private static boolean takeMark(Bundle holder, String key) {
        String style = holder.getString(key);
        if (style == null || !style.startsWith(NiceGalleryLink.CHINA_MARK)) {
            return false;
        }
        holder.putString(key, style.substring(NiceGalleryLink.CHINA_MARK.length()));
        return true;
    }

    private static boolean isChinaRequest(Object request) throws IllegalAccessException {
        for (Class<?> type = request.getClass(); type != null; type = type.getSuperclass()) {
            for (Field field : type.getDeclaredFields()) {
                if (field.getType() != long.class || Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                synchronized (CHINA_REQUESTS) {
                    if (CHINA_REQUESTS.contains(field.getLong(request))) {
                        return true;
                    }
                }
            }
        }
        return false;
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
                            String region = startingRegion();
                            if (!region.isEmpty()) {
                                if (current.isEmpty()
                                        || NiceGalleryHook.isChinaEndpoint(current)) {
                                    STARTING.get().configServer = current;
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
                        restoreConfigServer(param.thisObject);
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
                            String region = startingRegion();
                            if (!region.isEmpty()) {
                                String rewritten =
                                        NiceGalleryHook.rewriteEndpointCluster(orig, region);
                                if (!rewritten.equals(orig)) {
                                    endpointField.set(result, rewritten);
                                }
                                Start start = STARTING.get();
                                if (start != null && start.tracked != null) {
                                    start.tracked.endpoint = rewritten;
                                }
                                Context ctx = sContext;
                                if (ctx != null) {
                                    ctx.getSharedPreferences(
                                                    OWN_ENDPOINT_PREFS, Context.MODE_PRIVATE)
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
                                Start start = STARTING.get();
                                if (start != null && start.tracked != null) {
                                    start.tracked.endpoint = orig;
                                }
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
                                String region = startingRegion();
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
                                String region = startingRegion();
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

    private static String chosenRegion(Context ownCtx) {
        String region = sChosenRegion;
        if (region != null) {
            return region;
        }
        String cached = ownCtx.getSharedPreferences(ENDPOINT_PREFS, Context.MODE_PRIVATE)
                .getString(PREF_REGION, STOCK_REGION);
        return cached.isEmpty() ? DEFAULT_REGION : cached;
    }

    /** Works on our own file for a redirected request, see {@link OwnEndpointContext}. */
    private static void prepareEndpointCache(Context ctx, Start start) {
        synchronized (RECONCILE_LOCK) {
            SharedPreferences prefs =
                    ctx.getSharedPreferences(ENDPOINT_PREFS, Context.MODE_PRIVATE);
            String cached = prefs.getString(PREF_ENDPOINT, "").trim();
            String cachedRegion = prefs.getString(PREF_REGION, STOCK_REGION);
            String region = start.region;

            if (region.isEmpty()) {
                String stock = cached;
                // Earlier versions kept the endpoint abroad in this file.
                if (!cachedRegion.isEmpty()
                        || (!cached.isEmpty() && !NiceGalleryHook.isChinaEndpoint(cached))) {
                    prefs.edit().remove(PREF_ENDPOINT).remove(PREF_REGION).apply();
                    stock = "";
                    sLoggedEndpoint = null;
                    HookEntry.logI(
                            "NiceGalleryCloudCoreHook: dropped endpoint "
                                    + cached
                                    + ", back to stock");
                }
                if (start.tracked != null) {
                    start.tracked.endpoint = stock.isEmpty() ? null : stock;
                }
                return;
            }

            String desiredCluster = NiceGalleryHook.clusterForCountry(region);
            boolean mismatch =
                    NiceGalleryHook.isChinaEndpoint(cached)
                            || !cached.toLowerCase(Locale.US).contains("-" + desiredCluster + ".")
                            || (!cachedRegion.isEmpty() && !region.equals(cachedRegion));
            if (!cached.isEmpty() && mismatch) {
                String mismatched = cached;
                prefs.edit().remove(PREF_ENDPOINT).putString(PREF_REGION, region).apply();
                cached = "";
                sLoggedEndpoint = null;
                HookEntry.logI(
                        "NiceGalleryCloudCoreHook: cleared mismatched endpoint "
                                + mismatched
                                + " for region "
                                + region);
            } else if (!cached.isEmpty() && !region.equals(cachedRegion)) {
                prefs.edit().putString(PREF_REGION, region).apply();
            }
            if (start.tracked != null) {
                start.tracked.endpoint = cached.isEmpty() ? null : cached;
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

    /** What applies to the request that a thread is sending right now. */
    private static final class Start {
        boolean editor;
        boolean studio;
        boolean locked;
        String region = STOCK_REGION;
        /** The address to put back after the lookup, or null if it was not replaced. */
        String configServer;
        TrackedRequest tracked;
    }

    /** Gives a redirected request another file for its endpoint. */
    private static final class OwnEndpointContext extends ContextWrapper {
        OwnEndpointContext(Context base) {
            super(base);
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            return super.getSharedPreferences(
                    ENDPOINT_PREFS.equals(name) ? OWN_ENDPOINT_PREFS : name, mode);
        }
    }

    private static String startingRegion() {
        Start start = STARTING.get();
        return start == null ? STOCK_REGION : start.region;
    }

    /**
     * Fallback when static-field caller resolution is unavailable.
     * The service has checked the package name of the caller and keeps it next to the other
     * identity fields. Without any package name there the request counts as one of the editor. Its
     * global style IDs would get a wrong style in China, while other apps only get a server abroad.
     * Null stands for an app that is never redirected.
     */
    private static String callerOf(Context ctx, Object requester)
            throws IllegalAccessException {
        boolean studio = false;
        boolean otherApp = false;
        for (Field holder : requester.getClass().getDeclaredFields()) {
            if (Modifier.isStatic(holder.getModifiers()) || holder.getType().isPrimitive()) {
                continue;
            }
            holder.setAccessible(true);
            Object identity = holder.get(requester);
            if (identity == null || identity.getClass().getClassLoader()
                    != requester.getClass().getClassLoader()) {
                continue;
            }
            for (Field field : identity.getClass().getDeclaredFields()) {
                if (field.getType() != String.class || Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                String value = (String) field.get(identity);
                if (EDITOR_PACKAGE.equals(value)) {
                    return EDITOR_PACKAGE;
                }
                studio |= STUDIO_PACKAGE.equals(value);
                otherApp |= isInstalled(ctx, value);
            }
        }
        if (studio) {
            return STUDIO_PACKAGE;
        }
        return otherApp ? null : EDITOR_PACKAGE;
    }

    private static boolean isInstalled(Context ctx, String name) {
        if (name == null || name.indexOf('.') <= 0 || name.length() > 200) {
            return false;
        }
        try {
            ctx.getPackageManager().getPackageInfo(name, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    private static TrackedRequest rememberTrackedRequest(Object request, String kind) {
        TrackedRequest tracked = new TrackedRequest(request, kind);
        synchronized (TRACKED_REQUESTS) {
            TRACKED_REQUESTS.removeIf(known -> known.request.get() == null);
            while (TRACKED_REQUESTS.size() >= MAX_TRACKED_REQUESTS) {
                TRACKED_REQUESTS.remove(0);
            }
            TRACKED_REQUESTS.add(tracked);
        }
        return tracked;
    }

    /** Resolves caller kind and endpoint for a reply parser holding a tracked request. */
    private static NiceGalleryConnection.Target resolveReplyTarget(Object parser) {
        synchronized (TRACKED_REQUESTS) {
            for (Field field : parser.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Object value = field.get(parser);
                    if (value == null) {
                        continue;
                    }
                    for (TrackedRequest known : TRACKED_REQUESTS) {
                        if (known.request.get() == value) {
                            String endpoint = known.endpoint;
                            return endpoint == null || endpoint.isEmpty()
                                    ? null
                                    : new NiceGalleryConnection.Target(known.kind, endpoint);
                        }
                    }
                } catch (IllegalAccessException ignored) {
                }
            }
        }
        return null;
    }

    /** The service compares this address with the saved one, for the requests of all apps. */
    private static void restoreConfigServer(Object target) {
        Start start = STARTING.get();
        if (start == null || start.configServer == null || target == null) {
            return;
        }
        try {
            resolveConfigServerField(target).set(target, start.configServer);
        } catch (ReflectiveOperationException | RuntimeException e) {
            HookEntry.logE("NiceGalleryCloudCoreHook: config server not restored", e);
        }
        start.configServer = null;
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
                        boolean studio = NiceGalleryLink.PATH_STUDIO.equals(message);
                        if (studio || NiceGalleryLink.PATH_STUDIO_STOCK.equals(message)) {
                            if (ctx != null) {
                                param.setResult(
                                        NiceGalleryLink.studioAnswer(tellStudio(ctx, studio)));
                            }
                            return;
                        }
                        param.setResult(
                                sCanKeepChina && NiceGalleryLink.PATH_GLOBAL.equals(message)
                                        ? NiceGalleryLink.ANSWER_KEEPS_CHINA
                                        : NiceGalleryLink.ANSWER);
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

    /** Creative Studio asks once when it starts, so the answer has to be fresh. */
    private static int tellStudio(Context ctx, boolean canUseGlobalStyles) {
        sSyncedAtMs = 0L;
        syncIfStale(ctx);
        int switches = sChosenStudioSwitches;
        int known = studioSwitches(ctx);
        if (switches == NiceGalleryLink.STUDIO_UNKNOWN) {
            switches = known;
        }
        if (!canUseGlobalStyles) {
            switches &= ~NiceGalleryLink.STUDIO_GLOBAL;
        }
        if (!sCanKeepChina || (switches & NiceGalleryLink.STUDIO_GLOBAL) == 0) {
            switches &= ~NiceGalleryLink.STUDIO_KEEP_CHINA;
        }
        if (switches == known) {
            return known;
        }
        sStudioSwitches = switches;
        ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                .edit()
                .putInt(STATE_STUDIO, switches)
                .commit();
        HookEntry.logI("NiceGalleryCloudCoreHook: Creative Studio runs with " + switches);
        return switches;
    }

    private static int studioSwitches(Context ctx) {
        Integer switches = sStudioSwitches;
        if (switches == null) {
            switches = ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE)
                    .getInt(STATE_STUDIO, 0);
            sStudioSwitches = switches;
        }
        return switches;
    }

    private static boolean usesGlobalStudio(Context ctx) {
        return (studioSwitches(ctx) & NiceGalleryLink.STUDIO_GLOBAL) != 0;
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

    private static void hookCountryCode(Class<?> props) {
        XC_MethodHook country = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                boolean isCountry = param.args == null
                        || param.args.length == 0
                        || PROP_COUNTRY_ISO.equals(param.args[0]);
                String region = startingRegion();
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
            sChosenStudioSwitches =
                    (config.getBoolean(KEY_GLOBAL_STUDIO, false)
                                    ? NiceGalleryLink.STUDIO_GLOBAL
                                    : 0)
                            | (config.getBoolean(KEY_STUDIO_HIDE_MARK, false)
                                    ? NiceGalleryLink.STUDIO_HIDE_MARK
                                    : 0)
                            | (config.getBoolean(KEY_KEEP_CHINA_ONLY, false)
                                    ? NiceGalleryLink.STUDIO_KEEP_CHINA
                                    : 0);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryCloudCoreHook: config sync failed", t);
        } finally {
            if (sChosenRegion != null) {
                sSyncedAtMs = Math.max(1L, SystemClock.elapsedRealtime());
            }
        }
    }
}
