package com.lapp.unlockai;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Tells UnlockAI which server answered, for the last connection on the settings page. Both hooked
 * apps parse a log that only comes with a finished reply. Only the server name and the fields
 * listed here leave the process, so nothing about the picture can slip through.
 */
final class NiceGalleryConnection {
    static final String KIND_EDIT = "edit";
    static final String KIND_STYLES = "styles";
    static final String KIND_STUDIO = "studio";

    private static final Uri CONFIG_URI =
            Uri.parse("content://com.lapp.unlockai.config/nicegallery");
    private static final String METHOD_REPORT = "report_nicegallery_connection";
    private static final String KEY_KIND = "nicegallery_kind";
    private static final String KEY_SERVER = "nicegallery_server";
    private static final String KEY_DETAIL = "nicegallery_detail";

    static final class Target {
        final String kind;
        final String server;

        Target(String kind, String server) {
            this.kind = kind;
            this.server = server;
        }
    }
    private static final String STEPS = "result";
    private static final String[] FIELDS = {
            "task", "provider", "model", "modelVersion", "promptVersion", "modelLatency",
            "scsServerLatency", "dataReceivedElapsedTime"
    };
    private static final String REPLY_MARK = "\"scsServerLatency\"";
    private static final String CLASS_LOG_SERVER_LOG =
            "com.samsung.android.lvmcommon.utils.logger.LogServerLog";

    private NiceGalleryConnection() {
    }

    static void watchPhotoEditor(
            ClassLoader cl, Supplier<Context> context, Supplier<String> server, Executor executor) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLASS_LOG_SERVER_LOG,
                    cl,
                    "parseLog",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object raw =
                                    param.args != null && param.args.length > 0
                                            ? param.args[0]
                                            : null;
                            onReplyJson(raw, context, KIND_EDIT, server.get(), executor);
                        }
                    });
            HookEntry.logI("NiceGalleryConnection: hooked PhotoEditor LogServerLog.parseLog");
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryConnection: hook PhotoEditor parseLog failed", t);
        }
    }

    static void watchCloudCore(
            XC_LoadPackage.LoadPackageParam lpparam,
            String spec,
            Supplier<Context> context,
            Function<Object, Target> targetResolver,
            Executor executor) {
        try {
            if (spec == null || spec.isEmpty()) {
                HookEntry.logI(
                        "NiceGalleryConnection: VisualCloudCore reply parser anchor not found,"
                                + " skipping");
                return;
            }
            int hash = spec.indexOf('#');
            if (hash <= 0 || hash + 1 >= spec.length()) {
                return;
            }
            String className = spec.substring(0, hash);
            String methodName = spec.substring(hash + 1);
            Class<?> cls = Class.forName(className, false, lpparam.classLoader);
            Method target = cls.getDeclaredMethod(methodName, Object.class);

            Field resultField = null;
            int resultFieldCount = 0;
            Field extractorField = null;
            Method extractorMethod = null;
            int extractorCount = 0;
            for (Field f : cls.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                Class<?> type = f.getType();
                if (type == Object.class) {
                    resultField = f;
                    resultFieldCount++;
                } else if (type.isInterface()) {
                    Method candidate = findSingleObjectUnaryMethod(type);
                    if (candidate != null) {
                        extractorField = f;
                        extractorMethod = candidate;
                        extractorCount++;
                    }
                }
            }
            if (resultFieldCount != 1
                    || extractorCount != 1
                    || resultField == null
                    || extractorField == null
                    || extractorMethod == null) {
                HookEntry.logI(
                        "NiceGalleryConnection: VisualCloudCore reply parser fields unexpected"
                                + " for "
                                + spec
                                + " (result="
                                + resultFieldCount
                                + ", extractor="
                                + extractorCount
                                + ")");
                return;
            }
            resultField.setAccessible(true);
            extractorField.setAccessible(true);
            extractorMethod.setAccessible(true);

            final Field finalResultField = resultField;
            final Field finalExtractorField = extractorField;
            final Method finalExtractorMethod = extractorMethod;
            XposedBridge.hookMethod(
                    target,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getThrowable() != null) {
                                return;
                            }
                            Target target = targetResolver.apply(param.thisObject);
                            if (target == null || target.server == null || target.server.isEmpty()) {
                                return;
                            }
                            try {
                                Object response = finalResultField.get(param.thisObject);
                                Object extractor = finalExtractorField.get(param.thisObject);
                                if (response != null && extractor != null) {
                                    Object raw = finalExtractorMethod.invoke(extractor, response);
                                    onReplyJson(raw, context, target.kind, target.server, executor);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    });
            HookEntry.logI("NiceGalleryConnection: hooked VisualCloudCore " + spec);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryConnection: hook VisualCloudCore reply parser failed", t);
        }
    }

    private static Method findSingleObjectUnaryMethod(Class<?> iface) {
        Method match = null;
        for (Method m : iface.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1
                    && params[0] == Object.class
                    && m.getReturnType() == Object.class) {
                if (match != null) {
                    return null;
                }
                match = m;
            }
        }
        return match;
    }

    private static void onReplyJson(
            Object raw,
            Supplier<Context> context,
            String kind,
            String server,
            Executor executor) {
        if (!isReply(raw)) {
            return;
        }
        Context ctx = context.get();
        if (ctx == null || server == null || server.isEmpty()) {
            return;
        }
        try {
            JSONObject reply = new JSONObject((String) raw);
            String detail = detailOf(reply);
            executor.execute(() -> report(ctx, kind, server, detail));
        } catch (JSONException ignored) {
        }
    }

    static boolean isReply(Object json) {
        return json instanceof String && ((String) json).contains(REPLY_MARK);
    }

    /** Must not parse a string, because that would run into the hook again. */
    static String detailOf(JSONObject reply) {
        try {
            JSONObject detail = copyFields(reply);
            JSONArray steps = reply.optJSONArray(STEPS);
            if (steps != null) {
                JSONArray copies = new JSONArray();
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject step = steps.optJSONObject(i);
                    if (step != null) {
                        copies.put(copyFields(step));
                    }
                }
                detail.put(STEPS, copies);
            }
            return detail.toString();
        } catch (JSONException e) {
            return "";
        }
    }

    private static JSONObject copyFields(JSONObject from) throws JSONException {
        JSONObject copy = new JSONObject();
        for (String field : FIELDS) {
            if (from.has(field)) {
                copy.put(field, from.get(field));
            }
        }
        return copy;
    }

    private static void report(Context ctx, String kind, String server, String detail) {
        try {
            Bundle extras = new Bundle();
            extras.putString(KEY_KIND, kind);
            extras.putString(KEY_SERVER, server);
            extras.putString(KEY_DETAIL, detail);
            ctx.getContentResolver().call(CONFIG_URI, METHOD_REPORT, null, extras);
        } catch (Throwable t) {
            HookEntry.logI("NiceGalleryConnection: UnlockAI did not take the report");
        }
    }
}
