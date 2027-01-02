package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Creative Studio with the global styles, and without the visible mark on pictures.
 *
 * The app is the same package everywhere and asks one method whether it runs in China. That method
 * also decides about the marks, the fonts and the privacy terms, so it only gives another answer
 * while the lists of styles and examples are made. Marks inside the file and content credentials
 * stay as they are. The requests themselves are redirected by {@link NiceGalleryCloudCoreHook}.
 *
 * Picture styles that only exist in China can stay in the list. Their requests get a mark and go to
 * the server in China. Stickers need no such exception, the global server knows all of them.
 */
public final class CreativeStudioHook {
    private static final String TARGET_PACKAGE = "com.samsung.android.app.sketchbook";
    private static final String SETTINGS_PROCESS = TARGET_PACKAGE + ":settings";
    private static final String RUNE = TARGET_PACKAGE + ".common.rune.AiDrawingRune";
    private static final String IS_CHINA = "getSUPPORT_AI_DRAWING_CHINA";
    private static final String CONTAINERS =
            TARGET_PACKAGE + ".model.styleinfo.stylecontainer.";
    private static final String REPOSITORY =
            TARGET_PACKAGE + ".model.styleinfo.repository.StyleRepository";
    private static final String CHINA_STYLES = TARGET_PACKAGE + ".model.styleinfo.styles.chn.";
    private static final String STYLE_DATA =
            TARGET_PACKAGE + ".model.styleinfo.data.StyleInfoDTO";
    private static final String STEPS = TARGET_PACKAGE + ".executor.pipeline.inputdata.";
    private static final String INPUT = STEPS + "ScsInputConstants";
    private static final String SEEDS = TARGET_PACKAGE + ".template.seed.";
    private static final String MARKS = TARGET_PACKAGE + ".common.utils.watermark.";

    private static final String STYLE_CONTAINER = CONTAINERS + "StyleContainer";
    private static final String KEY_DB_MODE_IMAGE = "db_mode_image";
    private static final String KEY_DB_MODE_STICKER = "db_mode_sticker";
    private static final int MODE_UNSET = -1;
    private static final int MODE_STOCK = 0;
    private static final int MODE_GLOBAL = 1;
    private static final int MODE_GLOBAL_MIXED = 2;

    /** All picture styles from China have a name that begins like this. */
    private static final String CHINA_NAME = "bd_";
    /** The built-in ones without a counterpart. Embroidery and photorealistic are downloaded. */
    private static final String[] CHINA_ONLY_STYLES = {
            "ImageWoolChnStyle", "ImagePixelArtChnStyle", "ImageFigurineChnStyle"
    };

    private static final String STATE_PREFS = "unlockai_studio";
    private static final long ANSWER_TIMEOUT_MS = 2_500L;

    private static final Map<String, String> GLOBAL_NAMES = globalNames();

    private static final ThreadLocal<Integer> MAKING_LISTS = new ThreadLocal<>();
    private static final ThreadLocal<Object> PRESSED_IN = new ThreadLocal<>();
    /** Set while a thread puts together a request for a style from China. */
    private static final ThreadLocal<Boolean> CHINA_REQUEST = new ThreadLocal<>();

    private static volatile FutureTask<Integer> sAnswer = null;
    /** Null until first needed. One run of the app keeps its switches. */
    private static volatile Integer sSwitches = null;
    private static volatile Context sContext = null;
    private static volatile boolean sCanKeepChina = false;

    private CreativeStudioHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null
                || lpparam.classLoader == null
                || lpparam.processName == null
                || !lpparam.processName.startsWith(TARGET_PACKAGE)
                || SETTINGS_PROCESS.equals(lpparam.processName)) {
            return;
        }
        boolean styles = false;
        boolean marks = false;
        try {
            hookStyles(lpparam.classLoader);
            styles = true;
        } catch (Throwable t) {
            HookEntry.logE("CreativeStudioHook: global styles not available in this version", t);
        }
        try {
            hookVisibleMark(lpparam.classLoader);
            marks = true;
        } catch (Throwable t) {
            HookEntry.logE("CreativeStudioHook: visible mark not found in this version", t);
        }
        if (styles || marks) {
            hookStart(styles);
        }
        HookEntry.logI("CreativeStudioHook: styles=" + styles + ", marks=" + marks);
    }

    private static void hookStart(boolean styles) {
        XposedHelpers.findAndHookMethod(
                Application.class,
                "attach",
                Context.class,
                new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        if (sAnswer != null || !(param.args[0] instanceof Context)) {
                            return;
                        }
                        Context ctx = (Context) param.args[0];
                        sContext = ctx;
                        FutureTask<Integer> answer = new FutureTask<>(
                                () -> NiceGalleryLink.askStudioSwitches(ctx, styles));
                        sAnswer = answer;
                        new Thread(answer, "UnlockAI-studio").start();
                    }
                });
    }

    private static boolean has(int flag) {
        return (switches() & flag) != 0;
    }

    private static boolean keepsChinaOnly() {
        return sCanKeepChina
                && has(NiceGalleryLink.STUDIO_GLOBAL)
                && has(NiceGalleryLink.STUDIO_KEEP_CHINA);
    }

    private static boolean isChinaOnly(String style) {
        String name = style.toLowerCase(Locale.ROOT);
        return name.startsWith(CHINA_NAME) && !GLOBAL_NAMES.containsKey(name);
    }

    private static int switches() {
        Integer known = sSwitches;
        if (known != null) {
            return known;
        }
        FutureTask<Integer> question = sAnswer;
        Context ctx = sContext;
        if (question == null || ctx == null) {
            return 0;
        }
        int answer = NiceGalleryLink.STUDIO_UNKNOWN;
        try {
            answer = question.get(ANSWER_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
            // Falls back to the last answer.
        }
        synchronized (CreativeStudioHook.class) {
            if (sSwitches == null) {
                if (answer == NiceGalleryLink.STUDIO_UNKNOWN) {
                    HookEntry.logI(
                            "CreativeStudioHook: Visual Cloud Core did not confirm,"
                                    + " keeping stock styles and visible mark");
                    answer = 0;
                }
                sSwitches = answer;
                HookEntry.logI("CreativeStudioHook: this run uses "
                        + ((answer & NiceGalleryLink.STUDIO_GLOBAL) != 0 ? "global" : "stock")
                        + ((answer & NiceGalleryLink.STUDIO_KEEP_CHINA) != 0
                                ? " styles and those only in China" : " styles")
                        + ", visible mark "
                        + ((answer & NiceGalleryLink.STUDIO_HIDE_MARK) != 0 ? "off" : "on"));
            }
            return sSwitches;
        }
    }

    /** Finds everything first, so that either all of it changes or nothing. */
    private static void hookStyles(ClassLoader cl) throws ReflectiveOperationException {
        List<Runnable> parts = new ArrayList<>();
        parts.add(styleLists(cl));
        parts.add(homePage(cl));
        parts.add(stickerPacks(cl));
        parts.add(oldProjects(cl));
        Runnable chinaStyles = null;
        try {
            chinaStyles = chinaStyles(cl);
        } catch (ReflectiveOperationException e) {
            HookEntry.logE("CreativeStudioHook: styles from China not available", e);
        }
        for (Runnable part : parts) {
            part.run();
        }
        if (chinaStyles != null) {
            chinaStyles.run();
            sCanKeepChina = true;
        }
    }

    private static Runnable styleLists(ClassLoader cl) throws ReflectiveOperationException {
        Method isChina = method(cl, RUNE, IS_CHINA, boolean.class);
        Method inputSize = method(cl, INPUT, "getMAX_INPUT_IMAGE_LONG_EDGE", int.class);
        Class<?> repository = Class.forName(REPOSITORY, false, cl);
        List<Executable> makers = new ArrayList<>();
        List<Method> downloaded = new ArrayList<>();
        for (String name : new String[] {"ImageStyleContainer", "StickerStyleContainer"}) {
            Class<?> container = Class.forName(CONTAINERS + name, false, cl);
            makers.add(container.getDeclaredConstructor(Context.class, repository));
            downloaded.add(only(container, "getDynamicStyleDTOsFromJSON"));
        }
        Class<?> baseContainer = Class.forName(STYLE_CONTAINER, false, cl);
        Method containerInit = baseContainer.getDeclaredMethod("init");
        Method loadFromDb = baseContainer.getDeclaredMethod("loadStylesFromDatabase");
        Method getDefaults = baseContainer.getDeclaredMethod("getDefaultLocalStyleList");
        Method setList = baseContainer.getDeclaredMethod("set_styleList", List.class);
        Method saveToDb = baseContainer.getDeclaredMethod("saveStylesToDatabase", List.class);
        getDefaults.setAccessible(true);
        setList.setAccessible(true);
        saveToDb.setAccessible(true);

        return () -> {
            XposedBridge.hookMethod(isChina, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (MAKING_LISTS.get() != null && has(NiceGalleryLink.STUDIO_GLOBAL)) {
                        param.setResult(false);
                    }
                }
            });
            for (Executable maker : makers) {
                markAsMaker(maker);
            }
            XposedBridge.hookMethod(inputSize, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (CHINA_REQUEST.get() == null) {
                        enterMaker();
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (CHINA_REQUEST.get() == null) {
                        leaveMaker();
                    }
                }
            });
            XposedBridge.deoptimizeMethod(inputSize);
            for (Method list : downloaded) {
                XposedBridge.hookMethod(list, new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        // Samsung offers these by the region of the phone, so they are for China.
                        if (has(NiceGalleryLink.STUDIO_GLOBAL)
                                && !(keepsChinaOnly() && isPictureList(param.thisObject))) {
                            param.setResult(Collections.emptyList());
                        }
                    }
                });
            }
            XposedBridge.deoptimizeMethod(containerInit);
            XposedBridge.hookMethod(loadFromDb, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    String key = dbModeKey(param.thisObject);
                    Context ctx = sContext;
                    if (key == null || ctx == null) {
                        return;
                    }
                    int targetMode = currentStyleMode();
                    SharedPreferences prefs =
                            ctx.getSharedPreferences(STATE_PREFS, Context.MODE_PRIVATE);
                    int previousMode = prefs.getInt(key, MODE_UNSET);
                    if (previousMode == targetMode) {
                        return;
                    }
                    try {
                        Object defaults = getDefaults.invoke(param.thisObject);
                        if (!(defaults instanceof List)) {
                            return;
                        }
                        List<Object> list = new ArrayList<>((List<?>) defaults);
                        setList.invoke(param.thisObject, list);
                        saveToDb.invoke(param.thisObject, list);
                        prefs.edit().putInt(key, targetMode).apply();
                        HookEntry.logI(
                                "CreativeStudioHook: refreshed "
                                        + key
                                        + " in stock style.db ("
                                        + previousMode
                                        + " -> "
                                        + targetMode
                                        + ", count="
                                        + list.size()
                                        + ")");
                        param.setResult(null);
                    } catch (Throwable t) {
                        HookEntry.logE(
                                "CreativeStudioHook: failed to refresh " + key + " in style.db",
                                t);
                    }
                }
            });
        };
    }

    private static int currentStyleMode() {
        if (!has(NiceGalleryLink.STUDIO_GLOBAL)) {
            return MODE_STOCK;
        }
        return keepsChinaOnly() ? MODE_GLOBAL_MIXED : MODE_GLOBAL;
    }

    private static String dbModeKey(Object container) {
        if (container == null) {
            return null;
        }
        String className = container.getClass().getName();
        if (className.equals(CONTAINERS + "ImageStyleContainer")) {
            return KEY_DB_MODE_IMAGE;
        }
        if (className.equals(CONTAINERS + "StickerStyleContainer")) {
            return KEY_DB_MODE_STICKER;
        }
        return null;
    }

    private static boolean isPictureList(Object container) {
        return container.getClass().getName().equals(CONTAINERS + "ImageStyleContainer");
    }

    /** Adds the picture styles without a counterpart to the end of the global list. */
    private static Runnable chinaStyles(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> container = Class.forName(CONTAINERS + "ImageStyleContainer", false, cl);
        Executable maker = container.getDeclaredConstructor(
                Context.class, Class.forName(REPOSITORY, false, cl));
        Field builtIn = container.getDeclaredField("defaultLocalStyleList");
        if (builtIn.getType() != List.class) {
            throw new NoSuchFieldException(builtIn.toString());
        }
        builtIn.setAccessible(true);
        List<Constructor<?>> styles = new ArrayList<>();
        for (String name : CHINA_ONLY_STYLES) {
            styles.add(Class.forName(CHINA_STYLES + name, false, cl)
                    .getDeclaredConstructor(Context.class));
        }
        Method downloaded = only(container, "getDynamicStyleDTOsFromJSON");
        Method nameOf = method(cl, STYLE_DATA, "getStyleNameForScs", String.class);

        return () -> {
            XposedBridge.hookMethod(maker, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (param.getThrowable() != null || !keepsChinaOnly()) {
                        return;
                    }
                    List<Object> list = new ArrayList<>((List<?>) builtIn.get(param.thisObject));
                    for (Constructor<?> style : styles) {
                        list.add(style.newInstance(param.args[0]));
                    }
                    builtIn.set(param.thisObject, list);
                }
            });
            XposedBridge.hookMethod(downloaded, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) throws Throwable {
                    if (!(param.getResult() instanceof List) || !keepsChinaOnly()) {
                        return;
                    }
                    List<Object> list = new ArrayList<>();
                    for (Object style : (List<?>) param.getResult()) {
                        if (isChinaOnly((String) nameOf.invoke(style))) {
                            list.add(style);
                        }
                    }
                    param.setResult(list);
                }
            });
        };
    }

    /** While this runs, the app is told that it is not in China. */
    private static void markAsMaker(Executable maker) {
        XposedBridge.hookMethod(maker, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                enterMaker();
            }

            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                leaveMaker();
            }
        });
        XposedBridge.deoptimizeMethod(maker);
    }

    private static void enterMaker() {
        Integer depth = MAKING_LISTS.get();
        MAKING_LISTS.set(depth == null ? 1 : depth + 1);
    }

    private static void leaveMaker() {
        Integer depth = MAKING_LISTS.get();
        if (depth == null || depth <= 1) {
            MAKING_LISTS.remove();
        } else {
            MAKING_LISTS.set(depth - 1);
        }
    }

    /** The examples on the home page, and the cards for birthdays and the new year. */
    private static Runnable homePage(ClassLoader cl) throws ReflectiveOperationException {
        Method examples = Class.forName(SEEDS + "homecard.HomeCardTemplateSeed", false, cl)
                .getDeclaredMethod("getTemplates", Context.class);
        Method version =
                method(cl, SEEDS + "homecard.HomeCardTemplateSeed", "getVersion", double.class);
        Class<?> seeds = Class.forName(SEEDS + "TemplateSeedManager", false, cl);
        Method isChanged = only(seeds, "isPresetTemplateSeedChanged");
        Method remember = only(seeds, "updatePresetTemplateSeedVersion");
        Method cards = Class.forName(
                TARGET_PACKAGE + ".homecard.event.HomeCardEventSnapshotFactory", false, cl)
                .getDeclaredMethod("strategy_delegate$lambda$0");

        return () -> {
            markAsMaker(examples);
            markAsMaker(cards);
            XposedBridge.hookMethod(version, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    // The app stores its examples and makes them again when this number changes.
                    // That also brings the China ones back after the switch is turned off.
                    if (has(NiceGalleryLink.STUDIO_GLOBAL)
                            && param.getResult() instanceof Double) {
                        param.setResult((Double) param.getResult() + 0.5d);
                    }
                }
            });
            XposedBridge.deoptimizeMethod(isChanged);
            XposedBridge.deoptimizeMethod(remember);
        };
    }

    private static Runnable stickerPacks(ClassLoader cl) throws ReflectiveOperationException {
        Method hasPacks = method(cl, RUNE, "getSUPPORT_STICKER_SET", boolean.class);
        String type = TARGET_PACKAGE + ".model.designstudio.StudioType";
        String result = TARGET_PACKAGE + ".view.result.viewmodel.ResultViewModel";
        Method needsMark = method(cl, type, "getNeedWatermark", Boolean.class);
        Method isForOtherApp = method(cl, result, "needToReturnResultCase", boolean.class);
        isForOtherApp.setAccessible(true);
        Class<?> types = Class.forName(type, false, cl);
        Class<?> results = Class.forName(result, false, cl);
        Method button = only(results, "onStudioTypeButtonClickedInternal");
        List<Method> askers = new ArrayList<>();
        askers.add(only(types, "getOverrideSaveOptions"));
        askers.add(only(types, "getResources"));
        askers.add(only(results, "updateButtonVisibility"));
        askers.add(only(results, "isStickerPackInstalled"));
        askers.add(button);

        return () -> {
            XposedBridge.hookMethod(hasPacks, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (has(NiceGalleryLink.STUDIO_GLOBAL)) {
                        param.setResult(true);
                    }
                }
            });
            for (Method asker : askers) {
                XposedBridge.deoptimizeMethod(asker);
            }
            XposedBridge.hookMethod(button, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    PRESSED_IN.set(param.thisObject);
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    PRESSED_IN.remove();
                }
            });
            XposedBridge.hookMethod(needsMark, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    // In China this sticker gets a visible mark, which the server would then draw
                    // into the whole pack. Stickers for other apps and saved ones keep theirs.
                    Object model = PRESSED_IN.get();
                    if (model != null
                            && has(NiceGalleryLink.STUDIO_GLOBAL)
                            && "STICKER".equals(((Enum<?>) param.thisObject).name())
                            && !(Boolean) isForOtherApp.invoke(model)) {
                        param.setResult(Boolean.FALSE);
                    }
                }
            });
        };
    }

    /**
     * Changing an old picture sends the name of the style it was made with. The global server does
     * not know the names from China. Styles that only exist in China go there with a mark, or stay
     * as they are and fail if the user does not want that. New pictures take the same way.
     */
    private static Runnable oldProjects(ClassLoader cl) throws ReflectiveOperationException {
        Method styleName =
                method(cl, STEPS + "MakeInputForMultiModalViaNanoBananaScsStep", "getStyleName",
                        String.class);
        Class<?> base = Class.forName(STEPS + "BaseNanoBananaScsInputStep", false, cl);
        List<Method> askers = new ArrayList<>();
        askers.add(only(base, "createScsInputDtoListForStickerSet"));
        askers.add(only(base, "process-gIAlu-s$suspendImpl"));

        return () -> {
            XposedBridge.hookMethod(styleName, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    Object name = param.getResult();
                    String global = name == null ? null
                            : GLOBAL_NAMES.get(name.toString().toLowerCase(Locale.ROOT));
                    if (global != null && has(NiceGalleryLink.STUDIO_GLOBAL)) {
                        param.setResult(global);
                    } else if (name != null && isChinaOnly(name.toString()) && keepsChinaOnly()) {
                        CHINA_REQUEST.set(true);
                        param.setResult(NiceGalleryLink.CHINA_MARK + name);
                    }
                }
            });
            for (Method asker : askers) {
                XposedBridge.deoptimizeMethod(asker);
                XposedBridge.hookMethod(asker, new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        CHINA_REQUEST.remove();
                    }
                });
            }
        };
    }

    private static Map<String, String> globalNames() {
        Map<String, String> names = new HashMap<>();
        names.put("bd_3d_cartoon", "3d_cartoon");
        names.put("bd_illustration", "illustration");
        names.put("bd_oil_painting", "oil_painting");
        names.put("bd_pencil_drawing", "sketch");
        names.put("bd_pop_art", "pop_art");
        names.put("bd_watercolor", "watercolor");
        names.put("bd_webtoon", "webtoon");
        return names;
    }

    /** All saved and shared pictures get their visible mark from one method, after scaling. */
    private static void hookVisibleMark(ClassLoader cl) throws ReflectiveOperationException {
        Class<?> marks = Class.forName(MARKS + "WatermarkUtils", false, cl);
        Method draw = marks.getDeclaredMethod(
                "drawWatermark", Context.class, Canvas.class, Bitmap.class, Bitmap.class);
        Method combine = marks.getDeclaredMethod(
                "combineWatermark", Context.class, Bitmap.class, Bitmap.class);
        Method preview = Class.forName(MARKS + "WatermarkOverlayUtils", false, cl)
                .getDeclaredMethod(
                        "setupWatermarkOverlay",
                        LinearLayout.class,
                        ImageView.class,
                        TextView.class,
                        Context.class);
        if (draw.getReturnType() != void.class) {
            throw new NoSuchMethodException(draw.toString());
        }
        XposedBridge.hookMethod(draw, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (has(NiceGalleryLink.STUDIO_HIDE_MARK)) {
                    param.setResult(null);
                }
            }
        });
        XposedBridge.deoptimizeMethod(combine);
        XposedBridge.hookMethod(preview, new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                // The app shows the row itself again after an animation, so its content goes.
                if (has(NiceGalleryLink.STUDIO_HIDE_MARK)) {
                    ((View) param.args[1]).setVisibility(View.GONE);
                    ((View) param.args[2]).setVisibility(View.GONE);
                }
            }
        });
    }

    private static Method only(Class<?> type, String name) throws NoSuchMethodException {
        Method found = null;
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name)) {
                if (found != null) {
                    throw new NoSuchMethodException("more than one " + type.getName() + "." + name);
                }
                found = method;
            }
        }
        if (found == null) {
            throw new NoSuchMethodException(type.getName() + "." + name);
        }
        return found;
    }

    private static Method method(ClassLoader cl, String className, String name, Class<?> type)
            throws ReflectiveOperationException {
        Method method = Class.forName(className, false, cl).getDeclaredMethod(name);
        if (method.getReturnType() != type) {
            throw new NoSuchMethodException(method.toString());
        }
        return method;
    }
}
