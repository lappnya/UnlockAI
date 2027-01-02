package com.lapp.unlockai;

import android.content.ContentProvider;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Sends the cloud text AI of the chosen apps to a Samsung server outside China.
 *
 * All apps share one service and one connection, and every request has its own executor object. So
 * the request of a chosen app gets another connection just before it is sent, and the country code
 * in its header is replaced to match. The saved server address stays as it is, so other apps and
 * later requests are not affected.
 *
 * The code goes by types and signatures, because the member names change with every build. If one
 * of them is missing or ambiguous, nothing is redirected.
 */
public final class TextAiHook {
    private static final String PKG = TextAiLink.SERVICE_PACKAGE + ".";
    private static final String CLS_CONNECTION = "io.grpc.ManagedChannel";
    private static final String CLS_CONNECTOR = PKG + "common.connection.server.Channel";
    private static final String CLS_ENDPOINT = PKG + "common.connection.server.endpoint.Endpoint";
    private static final String CLS_REPLY = PKG + "llm.connection.server.DataResponseObserver2";
    private static final String CLS_RESPONSE = "com.samsung.scs.ScsLanguageResponse";
    private static final String[] CLS_EXECUTORS = {
            PKG + "llm.connection.server.ScsSingleModalRequestExecutor",
            PKG + "llm.connection.server.ScsMultiModalRequestExecutor"
    };
    private static final String CLS_SEM_SYS_PROPS = "android.os.SemSystemProperties";
    private static final String PROP_COUNTRY_ISO = "ro.csc.countryiso_code";
    private static final String HEADER_CALLER = "package-name";
    private static final String HEADER_KIND = "request-type";
    private static final String KIND_ON_DEVICE = "ONDEVICE";
    private static final String HEADER_STREAMING = "streaming-mode";
    private static final String APP_BROWSER = "com.sec.android.app.sbrowser";
    private static final String APP_KEYBOARD = "com.samsung.android.honeyboard";
    /** ResultCode.RESULT_NETWORK_ERROR of the Samsung SDK. */
    private static final int ERROR_NETWORK = 102;
    private static final long NO_REPLY_IDLE_MS = 10_000L;

    private static final String MODULE_PKG = "com.lapp.unlockai";
    private static final List<String> COUNTRIES = Arrays.asList("KR", "US", "GB");
    private static final String PREFS = "unlockai_text_ai";
    private static final String PREF_COUNTRY = "country:";
    private static final String PREF_RECORD = "record:";
    private static final String PREF_KEEP_CHINA_ONLY = "keep_china_only";

    private static final ThreadLocal<Request> SENDING = new ThreadLocal<>();
    /** Set while a thread sends a request that stays on the stock server, see TextAiComposer. */
    private static final ThreadLocal<Boolean> STAYS = new ThreadLocal<>();
    private static final Map<Object, Request> WAITING =
            Collections.synchronizedMap(new WeakHashMap<>());
    private static final Map<String, Object> CONNECTIONS = new HashMap<>();
    private static final ScheduledExecutorService WATCHDOG =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "UnlockAI-TextAi-Watchdog");
                t.setDaemon(true);
                return t;
            });

    private static Method sConnect;
    private static Constructor<?> sNewEndpoint;
    private static Method sFail;
    private static Method sEnterIdle;
    private static Method sIsShutdown;
    private static Method sIsTerminated;
    private static Method sShutdown;
    private static volatile boolean sReady;

    private TextAiHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        // The service has more processes, for speech and translation. None of them sends text AI.
        if (!TextAiLink.SERVICE_PACKAGE.equals(lpparam.processName)) {
            return;
        }
        ClassLoader cl = lpparam.classLoader;
        try {
            hookLink(cl);
        } catch (Throwable t) {
            // Without the link nobody could turn it off again.
            HookEntry.logE("TextAi: settings link not found, stay off", t);
            return;
        }
        try {
            Class<?> connection = XposedHelpers.findClass(CLS_CONNECTION, cl);
            Class<?> endpoint = XposedHelpers.findClass(CLS_ENDPOINT, cl);
            Class<?> reply = XposedHelpers.findClass(CLS_REPLY, cl);
            sConnect = onlyMethod(
                    XposedHelpers.findClass(CLS_CONNECTOR, cl), true, connection, endpoint);
            sNewEndpoint = endpoint.getDeclaredConstructor(String.class, int.class);
            sNewEndpoint.setAccessible(true);
            sFail = onlyMethod(reply, false, void.class, int.class, String.class);
            sEnterIdle = findNoArgMethod(connection, "enterIdle");
            sIsShutdown = findNoArgMethod(connection, "isShutdown");
            sIsTerminated = findNoArgMethod(connection, "isTerminated");
            sShutdown = findNoArgMethod(connection, "shutdown");
            if (sEnterIdle == null) {
                HookEntry.logI("TextAi: enterIdle not found, will evict closed channels");
            }
            Method finished = onlyMethod(reply, false, void.class);
            Executor[] executors = new Executor[CLS_EXECUTORS.length];
            for (int i = 0; i < executors.length; i++) {
                executors[i] = new Executor(
                        XposedHelpers.findClass(CLS_EXECUTORS[i], cl), connection, reply);
            }

            hookCountry(XposedHelpers.findClass(CLS_SEM_SYS_PROPS, cl));
            hookReplies(reply, finished);
            for (Executor executor : executors) {
                XposedBridge.hookMethod(executor.send, new SendHook(executor));
            }
            sReady = true;
            TextAiComposer.init(cl);
            HookEntry.logI("TextAi: ready");
        } catch (Throwable t) {
            HookEntry.logE("TextAi: this version is not supported, stay off", t);
        }
    }

    private static void hookLink(ClassLoader cl) {
        XposedHelpers.findAndHookMethod(
                TextAiLink.PROVIDER,
                cl,
                "call",
                String.class,
                String.class,
                Bundle.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (TextAiLink.METHOD_SYNC.equals(param.args[0])) {
                            param.setResult(
                                    sync((ContentProvider) param.thisObject,
                                            (Bundle) param.args[2]));
                        }
                    }
                });
    }

    private static Bundle sync(ContentProvider provider, Bundle settings) {
        Context ctx = provider.getContext();
        if (ctx == null || settings == null
                || !MODULE_PKG.equals(provider.getCallingPackage())) {
            return null;
        }
        SharedPreferences prefs = prefsOf(ctx);
        SharedPreferences.Editor editor = prefs.edit();
        Bundle records = new Bundle();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            if (entry.getKey().startsWith(PREF_RECORD)) {
                records.putString(
                        entry.getKey().substring(PREF_RECORD.length()),
                        String.valueOf(entry.getValue()));
            } else if (entry.getKey().startsWith(PREF_COUNTRY)) {
                editor.remove(entry.getKey());
            }
        }
        editor.putBoolean(
                PREF_KEEP_CHINA_ONLY, settings.getBoolean(TextAiLink.KEY_KEEP_CHINA_ONLY));
        settings.remove(TextAiLink.KEY_KEEP_CHINA_ONLY);
        for (String app : settings.keySet()) {
            String country = settings.getString(app);
            if (COUNTRIES.contains(country)) {
                editor.putString(PREF_COUNTRY + app, country);
            }
        }
        editor.commit();
        Bundle answer = new Bundle();
        answer.putBoolean(TextAiLink.KEY_READY, sReady);
        answer.putBundle(TextAiLink.KEY_RECORDS, records);
        return answer;
    }

    private static SharedPreferences prefsOf(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The parts of one of the classes that send requests. */
    private static final class Executor {
        final Method send;
        final Field connection;
        final Field context;
        final Field header;
        final Field reply;

        Executor(Class<?> cls, Class<?> connectionType, Class<?> replyType) {
            send = onlyMethod(cls, false, void.class);
            connection = onlyField(cls, connectionType);
            context = onlyField(cls, Context.class);
            header = onlyField(cls, Map.class);
            reply = onlyField(cls, replyType);
        }
    }

    /** One redirected request. Holds none of its text, apart from the start of a page summary. */
    private static final class Request {
        final Context ctx;
        final String caller;
        final String country;
        final String server;
        /** Null for all apps but the browser. */
        final TextAiSummaryKeys summaryKeys;
        /** Null for all apps but the keyboard. */
        final TextAiOutline outline;
        boolean countryUsed;
        String log;
        volatile Object channel;
        volatile boolean replied;
        volatile boolean done;
        volatile ScheduledFuture<?> watchdog;

        Request(Context ctx, String caller, String country, boolean streaming) {
            this.ctx = ctx;
            this.caller = caller;
            this.country = country;
            this.server = "scs-" + NiceGalleryHook.clusterForCountry(country) + ".bixbyllm.com";
            this.summaryKeys =
                    APP_BROWSER.equals(caller) ? new TextAiSummaryKeys(streaming) : null;
            this.outline =
                    streaming && APP_KEYBOARD.equals(caller) ? new TextAiOutline() : null;
        }
    }

    private static final class SendHook extends XC_MethodHook {
        private final Executor executor;

        SendHook(Executor executor) {
            this.executor = executor;
        }

        @Override
        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
            Request request = requestOf(param.thisObject);
            if (request == null) {
                return;
            }
            Object reply = executor.reply.get(param.thisObject);
            WAITING.put(reply, request);
            try {
                Object ch = connectionTo(request.server);
                request.channel = ch;
                executor.connection.set(param.thisObject, ch);
                request.watchdog = WATCHDOG.schedule(() -> {
                    if (!request.replied && !request.done) {
                        HookEntry.logI("TextAi: no reply in " + NO_REPLY_IDLE_MS
                                + "ms for " + request.caller + ", idling " + request.server);
                        idleChannel(request.channel, request.server);
                    }
                    request.watchdog = null;
                }, NO_REPLY_IDLE_MS, TimeUnit.MILLISECONDS);
                SENDING.set(request);
                HookEntry.logI("TextAi: " + request.caller + " -> " + request.server);
            } catch (Throwable t) {
                // The app shows an error. Falling back to China would hide the problem.
                WAITING.remove(reply);
                onRequestDone(request, true);
                HookEntry.logE("TextAi: no connection to " + request.server, t);
                param.setResult(null);
                sFail.invoke(reply, ERROR_NETWORK, "UnlockAI could not connect");
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            Request request = SENDING.get();
            SENDING.remove();
            if (request != null && param.getThrowable() != null) {
                try {
                    WAITING.remove(executor.reply.get(param.thisObject));
                } catch (Throwable ignored) {
                }
                onRequestDone(request, true);
                return;
            }
            if (request != null && !request.countryUsed) {
                HookEntry.logE("TextAi: country code was not replaced", null);
            }
        }

        /** Null if this request stays on the stock server. */
        private Request requestOf(Object sender) throws IllegalAccessException {
            Map<?, ?> header = (Map<?, ?>) executor.header.get(sender);
            Context ctx = (Context) executor.context.get(sender);
            String country = countryFor(ctx, header);
            return country == null
                    ? null
                    : new Request(ctx, String.valueOf(header.get(HEADER_CALLER)), country,
                            "true".equalsIgnoreCase(
                                    String.valueOf(header.get(HEADER_STREAMING))));
        }
    }

    static boolean isHeader(Map<?, ?> map) {
        return map != null && map.containsKey(HEADER_CALLER);
    }

    /** The country of the server for this request, or null if it stays on the stock server. */
    static String countryFor(Context ctx, Map<?, ?> header) {
        if (!sReady || STAYS.get() != null || ctx == null || !isHeader(header)
                || KIND_ON_DEVICE.equalsIgnoreCase(String.valueOf(header.get(HEADER_KIND)))) {
            return null;
        }
        return prefsOf(ctx).getString(PREF_COUNTRY + header.get(HEADER_CALLER), null);
    }

    static boolean keepsChinaOnly(Context ctx) {
        return prefsOf(ctx).getBoolean(PREF_KEEP_CHINA_ONLY, false);
    }

    /** For the request that this thread sends next. */
    static void setStays(boolean stays) {
        if (stays) {
            STAYS.set(true);
        } else {
            STAYS.remove();
        }
    }

    /** One channel shell per server; dead channels are recreated, idle TCP is dropped per task. */
    private static Object connectionTo(String server) throws ReflectiveOperationException {
        synchronized (CONNECTIONS) {
            Object connection = CONNECTIONS.get(server);
            if (connection != null && !isChannelAlive(connection)) {
                CONNECTIONS.remove(server);
                connection = null;
                HookEntry.logI("TextAi: recreating closed channel for " + server);
            }
            if (connection == null) {
                connection = sConnect.invoke(null, sNewEndpoint.newInstance(server, 0));
                if (connection == null) {
                    throw new IllegalStateException("no connection");
                }
                CONNECTIONS.put(server, connection);
            }
            return connection;
        }
    }

    private static boolean isChannelAlive(Object channel) {
        if (channel == null) {
            return false;
        }
        try {
            if (sIsShutdown != null && Boolean.TRUE.equals(sIsShutdown.invoke(channel))) {
                return false;
            }
            if (sIsTerminated != null && Boolean.TRUE.equals(sIsTerminated.invoke(channel))) {
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void onRequestDone(Request request, boolean failed) {
        if (request == null || request.done) {
            return;
        }
        request.done = true;
        ScheduledFuture<?> future = request.watchdog;
        if (future != null) {
            future.cancel(false);
            request.watchdog = null;
        }
        idleChannel(request.channel, request.server);
    }

    private static void idleChannel(Object channel, String server) {
        if (channel == null) {
            return;
        }
        if (!isChannelAlive(channel)) {
            evictChannel(channel, server);
            return;
        }
        if (sEnterIdle != null) {
            try {
                sEnterIdle.invoke(channel);
                return;
            } catch (Throwable t) {
                HookEntry.logE("TextAi: enterIdle failed for " + server + ", evicting", t);
            }
        }
        evictChannel(channel, server);
        if (sShutdown != null) {
            try {
                sShutdown.invoke(channel);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void evictChannel(Object channel, String server) {
        synchronized (CONNECTIONS) {
            if (CONNECTIONS.get(server) == channel) {
                CONNECTIONS.remove(server);
            }
        }
    }

    private static Method findNoArgMethod(Class<?> cls, String name) {
        try {
            Method m = cls.getMethod(name);
            m.setAccessible(true);
            return m;
        } catch (Throwable t) {
            return null;
        }
    }

    /** The header is built on the thread that sends the request. */
    private static void hookCountry(Class<?> props) {
        XC_MethodHook country = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Request request = SENDING.get();
                boolean isCountry = param.args == null
                        || param.args.length == 0
                        || PROP_COUNTRY_ISO.equals(param.args[0]);
                if (request != null && isCountry) {
                    request.countryUsed = true;
                    param.setResult(request.country);
                }
            }
        };
        XposedHelpers.findAndHookMethod(props, "getCountryIso", country);
        // Reached instead of the above if the compiler has inlined it.
        XposedHelpers.findAndHookMethod(props, "get", String.class, country);
        XposedHelpers.findAndHookMethod(props, "get", String.class, String.class, country);
    }

    private static void hookReplies(Class<?> reply, Method finished) {
        XposedBridge.hookMethod(finished, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Request request = WAITING.remove(param.thisObject);
                onRequestDone(request, false);
                record(request, null);
            }
        });
        XposedBridge.hookMethod(sFail, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                Request request = WAITING.remove(param.thisObject);
                onRequestDone(request, true);
                record(request, (Integer) param.args[0]);
            }
        });
        try {
            Method received = onlyMethod(reply, false, void.class,
                    XposedHelpers.findClass(CLS_RESPONSE, reply.getClassLoader()));
            XposedBridge.hookMethod(received, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    onReply(WAITING.get(param.thisObject), param);
                }
            });
        } catch (Throwable t) {
            HookEntry.logE("TextAi: replies not found, summaries may look wrong", t);
        }
    }

    private static void onReply(Request request, XC_MethodHook.MethodHookParam param) {
        if (request == null) {
            return;
        }
        request.replied = true;
        ScheduledFuture<?> future = request.watchdog;
        if (future != null) {
            future.cancel(false);
            request.watchdog = null;
        }
        try {
            Object response = param.args[0];
            Object data = XposedHelpers.callMethod(response, "getResponseData");
            Object log = XposedHelpers.callMethod(data, "getDebugLog");
            if (NiceGalleryConnection.isReply(log)) {
                request.log = (String) log;
            }
            if (request.summaryKeys != null) {
                List<?> results = (List<?>) XposedHelpers.callMethod(data, "getResultsList");
                for (Object result : results) {
                    String piece = (String) XposedHelpers.callMethod(result, "getContent");
                    XposedHelpers.setObjectField(
                            result, "content_", request.summaryKeys.next(piece));
                }
            }
            if (request.outline != null) {
                List<?> results = (List<?>) XposedHelpers.callMethod(data, "getResultsList");
                if (results.size() == 1) {
                    Object result = results.get(0);
                    List<String> pieces = request.outline.next(
                            (String) XposedHelpers.callMethod(result, "getContent"));
                    for (int i = 0; i < pieces.size(); i++) {
                        XposedHelpers.setObjectField(result, "content_", pieces.get(i));
                        if (i < pieces.size() - 1) {
                            // Sent on at once, so the same reply can carry the next piece.
                            XposedBridge.invokeOriginalMethod(
                                    param.method, param.thisObject, param.args);
                        }
                    }
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("TextAi: reply not read", t);
        }
    }

    /** For the last connection on the settings page. Keeps no text, see NiceGalleryConnection. */
    private static void record(Request request, Integer error) {
        if (request == null) {
            return;
        }
        try {
            JSONObject record = new JSONObject()
                    .put(TextAiLink.RECORD_SERVER, request.server)
                    .put(TextAiLink.RECORD_TIME, System.currentTimeMillis())
                    .put(TextAiLink.RECORD_ERROR, error);
            if (request.log != null) {
                record.put(TextAiLink.RECORD_DETAIL,
                        NiceGalleryConnection.detailOf(new JSONObject(request.log)));
            }
            prefsOf(request.ctx).edit()
                    .putString(PREF_RECORD + request.caller, record.toString())
                    .apply();
            HookEntry.logI("TextAi: " + request.caller
                    + (error == null ? " answered" : " failed, error " + error));
        } catch (JSONException e) {
            HookEntry.logE("TextAi: no record", e);
        }
    }

    static Method onlyMethod(
            Class<?> owner, boolean isStatic, Class<?> result, Class<?>... params) {
        Method found = null;
        for (Method method : owner.getDeclaredMethods()) {
            if (!method.isSynthetic()
                    && Modifier.isStatic(method.getModifiers()) == isStatic
                    && method.getReturnType() == result
                    && Arrays.equals(method.getParameterTypes(), params)) {
                if (found != null) {
                    throw new IllegalStateException("two matching methods in " + owner.getName());
                }
                found = method;
            }
        }
        if (found == null) {
            throw new IllegalStateException("no matching method in " + owner.getName());
        }
        found.setAccessible(true);
        return found;
    }

    static Field onlyField(Class<?> owner, Class<?> type) {
        Field found = null;
        for (Field field : owner.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && field.getType() == type) {
                if (found != null) {
                    throw new IllegalStateException("two matching fields in " + owner.getName());
                }
                found = field;
            }
        }
        if (found == null) {
            throw new IllegalStateException("no matching field in " + owner.getName());
        }
        found.setAccessible(true);
        return found;
    }
}
