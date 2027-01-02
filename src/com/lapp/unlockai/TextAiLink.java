package com.lapp.unlockai;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import java.util.Map;

/**
 * Tells Samsung's text AI service which server each app uses, and brings back its connection
 * records. Several modules share this service. UnlockAI starts every exchange, because the service
 * does not ask to see other apps and so cannot rely on finding our config provider.
 *
 * This class must stay free of Xposed types, because the settings page uses it too.
 */
public final class TextAiLink {
    public static final String SERVICE_PACKAGE = "com.samsung.android.intellivoiceservice";
    static final String PROVIDER = SERVICE_PACKAGE + ".SupportedFeatureProvider";
    static final String METHOD_SYNC = "unlockai_text_ai_sync";
    /** Whether requests that only the server in China understands stay there. */
    static final String KEY_KEEP_CHINA_ONLY = "keep_china_only";
    /** False if this version of the service is not supported. */
    public static final String KEY_READY = "ready";
    /** The last connection of each app as JSON, under its package name. */
    public static final String KEY_RECORDS = "records";
    public static final String RECORD_SERVER = "server";
    public static final String RECORD_TIME = "time";
    public static final String RECORD_DETAIL = "detail";
    /** Only there if the request failed. */
    public static final String RECORD_ERROR = "error";

    private static final Uri AUTHORITY =
            Uri.parse("content://com.samsung.android.intellivoiceservice.feature");

    private TextAiLink() {
    }

    /**
     * @param countries the package names of the redirected apps, each with the country that belongs
     *     to its server. All other apps go back to the stock server.
     * @return null if the service does not run this module. May start the service, so call it off
     *     the main thread.
     */
    public static Bundle sync(
            Context ctx, Map<String, String> countries, boolean keepChinaOnly) {
        try {
            Bundle settings = new Bundle();
            countries.forEach(settings::putString);
            settings.putBoolean(KEY_KEEP_CHINA_ONLY, keepChinaOnly);
            return ctx.getContentResolver().call(AUTHORITY, METHOD_SYNC, null, settings);
        } catch (Throwable t) {
            return null;
        }
    }
}
