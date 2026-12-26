package com.lapp.unlockai;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import java.util.concurrent.Executor;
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
    private static final Uri CONFIG_URI =
            Uri.parse("content://com.lapp.unlockai.config/nicegallery");
    private static final String METHOD_REPORT = "report_nicegallery_connection";
    private static final String KEY_SERVER = "nicegallery_server";
    private static final String KEY_DETAIL = "nicegallery_detail";
    private static final String STEPS = "result";
    private static final String[] FIELDS = {
            "task", "provider", "model", "modelVersion", "promptVersion", "modelLatency",
            "scsServerLatency", "dataReceivedElapsedTime"
    };
    private static final String REPLY_MARK = "\"scsServerLatency\"";

    private NiceGalleryConnection() {
    }

    static void watch(Supplier<Context> context, Supplier<String> server, Executor executor) {
        try {
            XposedHelpers.findAndHookConstructor(
                    JSONObject.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.getThrowable() != null || !isReply(param.args[0])) {
                                return;
                            }
                            Context ctx = context.get();
                            String name = server.get();
                            if (ctx != null && name != null && !name.isEmpty()) {
                                String detail = detailOf((JSONObject) param.thisObject);
                                executor.execute(() -> report(ctx, name, detail));
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryConnection: hook failed", t);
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

    private static void report(Context ctx, String server, String detail) {
        try {
            Bundle extras = new Bundle();
            extras.putString(KEY_SERVER, server);
            extras.putString(KEY_DETAIL, detail);
            ctx.getContentResolver().call(CONFIG_URI, METHOD_REPORT, null, extras);
        } catch (Throwable t) {
            HookEntry.logI("NiceGalleryConnection: UnlockAI did not take the report");
        }
    }
}
