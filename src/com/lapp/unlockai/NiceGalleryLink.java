package com.lapp.unlockai;

import android.content.Context;
import android.net.Uri;

/**
 * Messages to the hooked apps. The settings page asks whether they run this module, and the Photo
 * Editor and Visual Cloud Core agree on the style edition. The servers in China answer a global
 * style ID with a wrong style instead of an error, so the editor sends global IDs only after the
 * hook in Visual Cloud Core has confirmed them.
 *
 * A message is a MIME type query, which needs no permission. Without the hook the queried
 * providers answer null to every URI. This class must stay free of Xposed types, because the
 * settings page uses it too.
 */
public final class NiceGalleryLink {
    static final String CLOUD_CORE_PROVIDER =
            "com.samsung.android.visual.cloudcore.SupportedFeatureProvider";
    static final String EDITOR_PROVIDER =
            "com.sec.android.mimage.photoretouching.provider.AiFeatureContentProvider";
    static final String ANSWER = "vnd.unlockai/active";
    static final String PATH_GLOBAL = "unlockai_styles_global";
    static final String PATH_STOCK = "unlockai_styles_stock";
    static final String PATH_SKETCHBOOK_QUERY = "unlockai_sketchbook_query";
    private static final String PATH_PING = "unlockai_ping";
    private static final String SKETCHBOOK_PREFIX = "vnd.unlockai/sb-";
    private static final String CLOUD_CORE_AUTHORITY =
            "com.samsung.android.visual.cloudcore.feature";
    private static final String EDITOR_AUTHORITY =
            "com.sec.android.mimage.photoretouching.AiFeatureContentProvider";

    private NiceGalleryLink() {
    }

    /** Whether Visual Cloud Core runs this module. May start that app, so call it off the main thread. */
    public static boolean isCloudCoreActive(Context ctx) {
        return ask(ctx, CLOUD_CORE_AUTHORITY, PATH_PING);
    }

    /**
     * Whether the Photo Editor runs this module. The same applies. An idle editor that still works
     * with earlier switches also ends its process, so that it starts with the current ones.
     */
    public static boolean isEditorActive(Context ctx) {
        return ask(ctx, EDITOR_AUTHORITY, PATH_PING);
    }

    /** Tells Visual Cloud Core which style IDs the editor sends. False if nobody confirmed. */
    static boolean announce(Context ctx, boolean globalStyles) {
        return ask(ctx, CLOUD_CORE_AUTHORITY, globalStyles ? PATH_GLOBAL : PATH_STOCK);
    }

    static String encodeSketchbookState(boolean globalStyles, boolean removeVisibleWatermark) {
        return SKETCHBOOK_PREFIX
                + "g" + (globalStyles ? "1" : "0")
                + "-w" + (removeVisibleWatermark ? "1" : "0");
    }

    /**
     * Queries Visual Cloud Core (which holds QUERY_ALL_PACKAGES and can read UnlockAI's provider)
     * for the live NiceGallery switches and simultaneous scope confirmation.
     * Returns "vnd.unlockai/sb-g{0|1}-w{0|1}" when Visual Cloud Core runs this module, or null.
     */
    static String querySketchbookState(Context ctx) {
        try {
            Uri uri = Uri.parse("content://" + CLOUD_CORE_AUTHORITY + "/" + PATH_SKETCHBOOK_QUERY);
            String type = ctx.getContentResolver().getType(uri);
            return type != null && type.startsWith(SKETCHBOOK_PREFIX) ? type : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** The path of a message, or null for any other URI. */
    static String messageOf(Object uri) {
        String path = uri instanceof Uri ? ((Uri) uri).getLastPathSegment() : null;
        return PATH_GLOBAL.equals(path)
                        || PATH_STOCK.equals(path)
                        || PATH_PING.equals(path)
                        || PATH_SKETCHBOOK_QUERY.equals(path)
                ? path
                : null;
    }

    private static boolean ask(Context ctx, String authority, String path) {
        try {
            Uri uri = Uri.parse("content://" + authority + "/" + path);
            return ANSWER.equals(ctx.getContentResolver().getType(uri));
        } catch (Throwable t) {
            return false;
        }
    }
}
