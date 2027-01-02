package com.lapp.unlockai;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/**
 * Switches the Photo Editor's portrait, photo and pet styles to the global edition. The servers
 * outside China reject the China style IDs, so this must run together with
 * {@link NiceGalleryCloudCoreHook}, which moves the style requests to the chosen region.
 *
 * Portrait styles without a counterpart abroad can follow at the end of the global menu. The editor
 * makes these entries itself. Their IDs get a mark, so that the requests stay in China.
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

    /** An entry of the global portrait menu, by the name that the editor gives it. */
    private static final String GLOBAL_PORTRAIT_NAME = "k_pop_star";
    /** In the order of the China portrait menu. */
    private static final String[] CHINA_PORTRAIT_IDS = {
            "3d_cartoon", CHINA_PORTRAIT_ID, "chn_mt_shuicai", "chn_mt_toy", "chn_mt_qxht",
            "watercolor", "chn_mt_sumiao", "chn_mt_menghe", "chn_mt_gfsm", "sketch"
    };
    private static final String CHINA_PORTRAIT_NAME = "modern_cartoon";
    /** 3D cartoon, watercolour and sketch, which the global menu has as well. */
    private static final Set<String> SHARED_CHINA_PORTRAIT_IDS =
            Set.of("3d_cartoon", "chn_mt_shuicai", "chn_mt_sumiao");
    /** Room for styles that the editor downloads, as in the stock tables. */
    private static final int SPARE_STYLES = 10;
    private static final int MAX_FACES = 5;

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
    private static final ThreadLocal<Boolean> FILLING_CHINA_MENU = new ThreadLocal<>();
    private static final Set<boolean[]> EXPANDED_MARKS =
            Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

    /** The table that turns a position in the menu into a style ID. Null before the first use. */
    private static volatile Field sPortraitIds = null;
    private static volatile boolean sHasChinaPortraits = false;
    private static volatile boolean sChinaPortraitsFailed = false;

    private NiceGalleryStyleHook() {
    }

    /**
     * Installs the hooks that only the styles need. Every target is resolved first, so a mismatch
     * throws before anything changes.
     */
    static void install(
            ClassLoader cl,
            NiceGalleryDexResolver.Anchors anchors,
            BooleanSupplier open,
            BooleanSupplier chinaPortraits)
            throws ReflectiveOperationException {
        Class<?> gate = Class.forName(anchors.gateClass, false, cl);
        Method isChina = NiceGalleryHook.findBooleanGetter(gate, anchors.isChinaMethod);
        NiceGalleryHook.findExecutable(cl, anchors.portraitMenu);
        Executable idAssigner = NiceGalleryHook.findExecutable(cl, anchors.portraitIdAssigner);
        Class<?> photoRequest = Class.forName(CLASS_PHOTO_REQUEST, false, cl);
        Class<?> petRequest = Class.forName(CLASS_PET_REQUEST, false, cl);
        petRequest.getMethod(
                "setServiceVersion", Class.forName(CLASS_SERVICE_VERSION, false, cl));

        Method menuFiller = null;
        if (anchors.hasChinaPortraits()) {
            menuFiller = (Method) NiceGalleryHook.findExecutable(cl, anchors.portraitMenuFiller);
        } else {
            HookEntry.logI("NiceGalleryHook: portrait styles from China not available <"
                    + anchors.chinaPortraitProblem + ">");
        }

        hookPortraitMenu(isChina, anchors, open);
        hookPortraitIds(idAssigner, open, menuFiller == null ? () -> false : chinaPortraits);
        if (menuFiller != null) {
            hookMenuFiller(menuFiller, (Method) idAssigner, chinaPortraits);
        }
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

    private static void hookPortraitIds(
            Executable idAssigner, BooleanSupplier open, BooleanSupplier chinaPortraits) {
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
                        usePortraitIds(field, !sChinaPortraitsFailed
                                && chinaPortraits.getAsBoolean()
                                && Arrays.equals(ids, CHINA_PORTRAIT_IDS));
                        return;
                    }
                }
                HookEntry.logI("NiceGalleryHook: China portrait ID table not found");
            }
        });
    }

    private static void usePortraitIds(Field table, boolean withChina)
            throws IllegalAccessException {
        List<String> ids = new ArrayList<>(Arrays.asList(GLOBAL_PORTRAIT_IDS));
        if (withChina) {
            for (String id : CHINA_PORTRAIT_IDS) {
                if (!SHARED_CHINA_PORTRAIT_IDS.contains(id)) {
                    ids.add(NiceGalleryLink.CHINA_MARK + id);
                }
            }
            // The editor counts the attempts per style, in tables as long as the stock menu.
            for (Field field : table.getDeclaringClass().getDeclaredFields()) {
                if (field.getType() != int[].class || !Modifier.isStatic(field.getModifiers())
                        || Modifier.isFinal(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                int[] counts = (int[]) field.get(null);
                if (counts != null && counts.length < ids.size() + SPARE_STYLES) {
                    field.set(null, Arrays.copyOf(counts, ids.size() + SPARE_STYLES));
                }
            }
        }
        table.set(null, ids.toArray(new String[0]));
        sPortraitIds = table;
        sHasChinaPortraits = withChina;
        HookEntry.logI("NiceGalleryHook: global portrait IDs in use, " + ids.size() + " styles");
    }

    /** The menu and the table of IDs must agree, so both have the styles from China or neither. */
    private static void hookMenuFiller(
            Method filler, Method idAssigner, BooleanSupplier chinaPortraits) {
        XposedBridge.hookMethod(filler, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                if (Boolean.TRUE.equals(FILLING_CHINA_MENU.get())
                        || param.getThrowable() != null
                        || !chinaPortraits.getAsBoolean()) {
                    return;
                }
                if (sPortraitIds == null) {
                    idAssigner.setAccessible(true);
                    idAssigner.invoke(null);
                }
                if (!sHasChinaPortraits) {
                    HookEntry.logI("NiceGalleryHook: portrait styles from China left out");
                    return;
                }
                FILLING_CHINA_MENU.set(Boolean.TRUE);
                try {
                    addChinaPortraits(param.thisObject, filler);
                } catch (Throwable t) {
                    sChinaPortraitsFailed = true;
                    usePortraitIds(sPortraitIds, false);
                    HookEntry.logE("NiceGalleryHook: portrait styles from China left out", t);
                } finally {
                    FILLING_CHINA_MENU.remove();
                }
            }
        });
    }

    /** Lets the editor fill the China menu too, and keeps what the global menu does not have. */
    private static void addChinaPortraits(Object menu, Method filler) throws Throwable {
        List<Object> entries = null;
        Field[] fields = instanceFields(menu.getClass());
        for (Field field : fields) {
            Object value = field.get(menu);
            if (value instanceof ArrayList && hasName((List<?>) value, GLOBAL_PORTRAIT_NAME)) {
                @SuppressWarnings("unchecked")
                List<Object> found = (List<Object>) value;
                entries = found;
                break;
            }
        }
        int globalCount = GLOBAL_PORTRAIT_IDS.length;
        int chinaOnlyCount = CHINA_PORTRAIT_IDS.length - SHARED_CHINA_PORTRAIT_IDS.size();
        if (entries != null
                && entries.size() == globalCount + chinaOnlyCount
                && hasName(entries, CHINA_PORTRAIT_NAME)) {
            return;
        }
        if (entries == null || entries.size() != globalCount) {
            throw new IllegalStateException("another global menu");
        }
        Field position = null;
        for (Field field : instanceFields(entries.get(0).getClass())) {
            if (field.getType() == int.class && isPosition(field, entries)) {
                position = field;
                break;
            }
        }
        Field edition = null;
        for (Field field : filler.getDeclaringClass().getDeclaredFields()) {
            if (field.getType() == int.class && !Modifier.isStatic(field.getModifiers())) {
                if (edition != null) {
                    throw new IllegalStateException("the edition is not clear");
                }
                edition = field;
            }
        }
        if (position == null || edition == null) {
            throw new IllegalStateException("position=" + position + ", edition=" + edition);
        }

        edition.setAccessible(true);
        int global = edition.getInt(menu);
        List<Object> china;
        try {
            edition.setInt(menu, global == 0 ? 1 : 0);
            XposedBridge.invokeOriginalMethod(filler, menu, new Object[0]);
        } finally {
            edition.setInt(menu, global);
            List<Object> added = entries.subList(globalCount, entries.size());
            china = new ArrayList<>(added);
            added.clear();
        }
        if (china.size() != CHINA_PORTRAIT_IDS.length
                || !hasName(china, CHINA_PORTRAIT_NAME)
                || !isPosition(position, china)) {
            throw new IllegalStateException("another China menu");
        }

        List<Object> kept = new ArrayList<>();
        for (int i = 0; i < china.size(); i++) {
            if (!SHARED_CHINA_PORTRAIT_IDS.contains(CHINA_PORTRAIT_IDS[i])) {
                position.setInt(china.get(i), globalCount + kept.size());
                kept.add(china.get(i));
            }
        }
        for (Field field : fields) {
            // Which results are new, for every style and face.
            if (field.getType() == boolean[].class && field.get(menu) != null) {
                boolean[] marks = (boolean[]) field.get(menu);
                if (!EXPANDED_MARKS.contains(marks)) {
                    boolean[] expanded =
                            Arrays.copyOf(marks, marks.length + kept.size() * MAX_FACES);
                    EXPANDED_MARKS.add(expanded);
                    field.set(menu, expanded);
                }
            }
        }
        entries.addAll(kept);
        HookEntry.logI("NiceGalleryHook: " + kept.size() + " portrait styles from China kept");
    }

    private static Field[] instanceFields(Class<?> type) {
        List<Field> fields = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers())) {
                    field.setAccessible(true);
                    fields.add(field);
                }
            }
        }
        return fields.toArray(new Field[0]);
    }

    private static boolean isPosition(Field field, List<?> entries) throws IllegalAccessException {
        for (int i = 0; i < entries.size(); i++) {
            if (field.getInt(entries.get(i)) != i) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasName(List<?> entries, String name) throws IllegalAccessException {
        for (Object entry : entries) {
            if (entry == null || entry instanceof String) {
                return false;
            }
            for (Field field : entry.getClass().getDeclaredFields()) {
                if (field.getType() != String.class || Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                if (name.equals(field.get(entry))) {
                    return true;
                }
            }
        }
        return false;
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
