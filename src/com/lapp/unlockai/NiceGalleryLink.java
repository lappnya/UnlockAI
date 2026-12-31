package com.lapp.unlockai;

import android.content.Context;
import android.net.Uri;

/**
 * Messages to the hooked apps. The settings page asks whether they run this module, and the Photo
 * Editor and Visual Cloud Core agree on the style edition. The servers in China answer a global
 * style ID with a wrong style instead of an error, so the editor sends global IDs only after the
 * hook in Visual Cloud Core has confirmed them.
 *
 * Creative Studio cannot see UnlockAI, so it asks Visual Cloud Core for its switches.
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
    /** The same, and requests with {@link #CHINA_MARK} stay in China. */
    static final String ANSWER_KEEPS_CHINA = "vnd.unlockai/active-china";
    /**
     * Stands before the name of a style that only exists in China, on the way to Visual Cloud Core.
     * The name alone does not say enough, because both editions use watercolor and sketch for
     * different portrait styles.
     */
    static final String CHINA_MARK = "unlockai_china_";
    static final String PATH_GLOBAL = "unlockai_styles_global";
    static final String PATH_STOCK = "unlockai_styles_stock";
    static final String PATH_STUDIO = "unlockai_studio";
    /** From a version of Creative Studio whose styles this module cannot change. */
    static final String PATH_STUDIO_STOCK = "unlockai_studio_stock";
    static final int STUDIO_GLOBAL = 1;
    static final int STUDIO_HIDE_MARK = 2;
    /** Only together with {@link #STUDIO_GLOBAL}. */
    static final int STUDIO_KEEP_CHINA = 4;
    /** Creative Studio got no answer. */
    static final int STUDIO_UNKNOWN = -1;
    static final int STYLES_NOT_CONFIRMED = 0;
    static final int STYLES_CONFIRMED = 1;
    static final int STYLES_KEEP_CHINA = 2;
    private static final String STUDIO_ANSWER = "vnd.unlockai/studio-";
    private static final String PATH_PING = "unlockai_ping";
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

    /** Tells Visual Cloud Core which style IDs the editor sends, and returns what it confirmed. */
    static int announce(Context ctx, boolean globalStyles) {
        String answer = query(ctx, CLOUD_CORE_AUTHORITY, globalStyles ? PATH_GLOBAL : PATH_STOCK);
        if (ANSWER_KEEPS_CHINA.equals(answer)) {
            return STYLES_KEEP_CHINA;
        }
        return ANSWER.equals(answer) ? STYLES_CONFIRMED : STYLES_NOT_CONFIRMED;
    }

    /** The path of a message, or null for any other URI. */
    static String messageOf(Object uri) {
        String path = uri instanceof Uri ? ((Uri) uri).getLastPathSegment() : null;
        return PATH_GLOBAL.equals(path) || PATH_STOCK.equals(path) || PATH_PING.equals(path)
                        || PATH_STUDIO.equals(path) || PATH_STUDIO_STOCK.equals(path)
                ? path
                : null;
    }

    /** The switches of Creative Studio, or {@link #STUDIO_UNKNOWN}. */
    static int askStudioSwitches(Context ctx, boolean canUseGlobalStyles) {
        String answer = query(
                ctx, CLOUD_CORE_AUTHORITY, canUseGlobalStyles ? PATH_STUDIO : PATH_STUDIO_STOCK);
        if (answer == null || !answer.startsWith(STUDIO_ANSWER)) {
            return STUDIO_UNKNOWN;
        }
        try {
            return Integer.parseInt(answer.substring(STUDIO_ANSWER.length()));
        } catch (NumberFormatException e) {
            return STUDIO_UNKNOWN;
        }
    }

    static String studioAnswer(int switches) {
        return STUDIO_ANSWER + switches;
    }

    private static boolean ask(Context ctx, String authority, String path) {
        return ANSWER.equals(query(ctx, authority, path));
    }

    private static String query(Context ctx, String authority, String path) {
        try {
            return ctx.getContentResolver()
                    .getType(Uri.parse("content://" + authority + "/" + path));
        } catch (Throwable t) {
            return null;
        }
    }
}
