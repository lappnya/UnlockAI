package com.lapp.unlockai;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Switches the Photo Editor's portrait, photo and pet styles to the global edition. The servers
 * outside China reject the China style IDs, so this must run together with
 * {@link NiceGalleryCloudCoreHook}, which moves the style requests to the chosen region.
 */
final class NiceGalleryStyleHook {
    private static final String AI_TYPE_PACKAGE = "com.samsung.android.lvmmanager.ai.type.";
    private static final String CLASS_PHOTO_REQUEST = AI_TYPE_PACKAGE + "ReStyleRequestContent";
    private static final String CLASS_PET_REQUEST = AI_TYPE_PACKAGE + "PetPortraitRequestContent";
    private static final String CLASS_SERVICE_VERSION =
            "com.samsung.android.connsource.direct.scs.vision.version.ImagenServiceVersion";
    private static final String CLASS_FLOATING_FEATURE =
            "com.samsung.android.feature.SemFloatingFeature";
    private static final String FEATURE_AI_VERSION =
            "SEC_FLOATING_FEATURE_COMMON_CONFIG_AI_VERSION";
    /** The global edition asks for GEMPIX from this AI version on. */
    private static final int GEMPIX_MIN_AI_VERSION = 20261;

    /** Present only in the China portrait ID table. */
    private static final String CHINA_PORTRAIT_ID = "chn_mt_hsch";
    /** In the order of the global portrait menu. */
    private static final String[] GLOBAL_PORTRAIT_IDS = {
            "comic", "studio", "k_pop", "fisheye", "cinematic",
            "clay", "3d_cartoon", "watercolor", "sketch"
    };

    /** Both editions list the photo styles in the same order under different IDs. */
    private static final Map<String, String> PHOTO_IDS = Map.of(
            "3DCartoon_PE_SeedV3", "3d_cartoon",
            "RetroAnime_PE_SeedV3", "retro_anime",
            "PopArt_PE_SeedV3", "pop_art",
            "Sci-fi_PE_SeedV3", "sci_fi",
            "Crayon_PE_SeedV3", "crayon",
            "SimpleAnime_PE_SeedV3", "anime",
            "Comic_PE_SeedV3", "comic",
            "OilPainting_PE_SeedV3", "oil_painting",
            "Watercolor_PE_SeedV3", "watercolor");

    /** Kept apart from the photo IDs because oil_painting means different things in each. */
    private static final Map<String, String> PET_IDS = Map.ofEntries(
            Map.entry("SneakyPeak", "sneaky_peak"),
            Map.entry("fisheye_lens", "style3"),
            Map.entry("PopUpPal", "pop_up"),
            Map.entry("3D_cartoon", "style1"),
            Map.entry("BubbleTime", "bubble_time"),
            Map.entry("storybook", "story_book"),
            Map.entry("oil_painting", "style2"),
            Map.entry("FeltToy", "felt_toy"),
            Map.entry("studio0", "style4"),
            Map.entry("studio1", "style5"),
            Map.entry("studio2", "style6"),
            Map.entry("studio3", "style7"),
            Map.entry("studio4", "style8"),
            Map.entry("studio5", "style9"),
            Map.entry("studio6", "style10"),
            Map.entry("studio7", "style11"),
            Map.entry("studio8", "style12"),
            Map.entry("studio9", "style13"));

    private static final AtomicBoolean LOGGED_MENU = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_GEMPIX_ERROR = new AtomicBoolean(false);
    private static final Set<String> LOGGED_STYLE_MAPS = ConcurrentHashMap.newKeySet();

    private NiceGalleryStyleHook() {
    }

    /**
     * Installs the hooks that only the styles need. Every target is resolved first, so a mismatch
     * throws before anything changes.
     */
    static void install(
            ClassLoader cl, NiceGalleryDexResolver.Anchors anchors, BooleanSupplier open)
            throws ReflectiveOperationException {
        Class<?> gate = Class.forName(anchors.gateClass, false, cl);
        Method isChina = NiceGalleryHook.findBooleanGetter(gate, anchors.isChinaMethod);
        NiceGalleryHook.findExecutable(cl, anchors.portraitMenu);
        Executable idAssigner = NiceGalleryHook.findExecutable(cl, anchors.portraitIdAssigner);
        Class<?> photoRequest = Class.forName(CLASS_PHOTO_REQUEST, false, cl);
        Class<?> petRequest = Class.forName(CLASS_PET_REQUEST, false, cl);
        petRequest.getMethod(
                "setServiceVersion", Class.forName(CLASS_SERVICE_VERSION, false, cl));

        hookPortraitMenu(isChina, anchors, open);
        hookPortraitIds(idAssigner, open);
        hookRequestIds(photoRequest, PHOTO_IDS, "photo", null, open);
        hookRequestIds(petRequest, PET_IDS, "pet", cl, open);
    }

    /**
     * Answers "not China" to the menu constructor alone. The same gate also decides the AI
     * generated labels that China requires, so every other caller keeps the real answer.
     */
    private static void hookPortraitMenu(
            Method isChina, NiceGalleryDexResolver.Anchors anchors, BooleanSupplier open) {
        Set<String> callers = NiceGalleryHook.callerKeys(anchors.isChinaCallers);
        String menu = NiceGalleryDexResolver.callerKey(anchors.portraitMenu);
        XposedBridge.hookMethod(isChina, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!open.getAsBoolean()
                        || !menu.equals(NiceGalleryHook.nearestCaller(callers))) {
                    return;
                }
                param.setResult(false);
                if (LOGGED_MENU.compareAndSet(false, true)) {
                    HookEntry.logI("NiceGalleryHook: global portrait menu in use");
                }
            }
        });
    }

    private static void hookPortraitIds(Executable idAssigner, BooleanSupplier open) {
        XposedBridge.hookMethod(idAssigner, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (!open.getAsBoolean() || param.getThrowable() != null) {
                    return;
                }
                for (Field field : idAssigner.getDeclaringClass().getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers())
                            || field.getType() != String[].class) {
                        continue;
                    }
                    field.setAccessible(true);
                    String[] ids = (String[]) field.get(null);
                    if (ids != null && Arrays.asList(ids).contains(CHINA_PORTRAIT_ID)) {
                        field.set(null, GLOBAL_PORTRAIT_IDS.clone());
                        HookEntry.logI("NiceGalleryHook: global portrait IDs in use");
                        return;
                    }
                }
                HookEntry.logI("NiceGalleryHook: China portrait ID table not found");
            }
        });
    }

    /** Pet requests also need the version that the editor only sets outside China. */
    private static void hookRequestIds(
            Class<?> request,
            Map<String, String> ids,
            String label,
            ClassLoader versionLoader,
            BooleanSupplier open
    ) {
        XposedBridge.hookAllConstructors(request, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (!open.getAsBoolean() || param.args == null) {
                    return;
                }
                for (int i = 0; i < param.args.length; i++) {
                    Object arg = param.args[i];
                    String globalId = arg instanceof String ? ids.get(arg) : null;
                    if (globalId != null) {
                        param.args[i] = globalId;
                        if (LOGGED_STYLE_MAPS.add(label + ":" + arg)) {
                            HookEntry.logI("NiceGalleryHook: " + label + " style "
                                    + arg + " -> " + globalId);
                        }
                    }
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (versionLoader == null
                        || !open.getAsBoolean()
                        || param.getThrowable() != null
                        || aiVersion(versionLoader) < GEMPIX_MIN_AI_VERSION) {
                    return;
                }
                try {
                    Object gempix = XposedHelpers.getStaticObjectField(
                            XposedHelpers.findClass(CLASS_SERVICE_VERSION, versionLoader),
                            "GEMPIX");
                    XposedHelpers.callMethod(param.thisObject, "setServiceVersion", gempix);
                } catch (Throwable t) {
                    if (LOGGED_GEMPIX_ERROR.compareAndSet(false, true)) {
                        HookEntry.logE("NiceGalleryHook: set GEMPIX service version failed", t);
                    }
                }
            }
        });
    }

    private static int aiVersion(ClassLoader cl) {
        Object features = XposedHelpers.callStaticMethod(
                XposedHelpers.findClass(CLASS_FLOATING_FEATURE, cl), "getInstance");
        return (Integer) XposedHelpers.callMethod(features, "getInt", FEATURE_AI_VERSION);
    }
}
