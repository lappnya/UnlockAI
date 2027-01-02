package com.lapp.unlockai;

import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Rewrites the composer requests of the Samsung Keyboard for the servers outside China.
 *
 * The keyboard for China adds the kind of text as an extra parameter and sends the length as level
 * 1 or 2. The other servers reject that. They expect no such parameter and a number of sentences,
 * which this class takes from the global branch of the same keyboard.
 *
 * The prompts are kept on the servers, and those outside China have none for chats and shopping
 * reviews. Such a request stays on the stock server, or becomes standard text if the user prefers.
 */
final class TextAiComposer {
    private static final String PKG = TextAiLink.SERVICE_PACKAGE + ".llm.connection.";
    private static final String CLS_HANDLER = PKG + "handler.ScsMultiModalRequestHandler";
    private static final String CLS_BASE_HANDLER = PKG + "handler.BaseRequestHandler";
    private static final String CLS_REQUEST = PKG + "request.LlmRequest";
    private static final String CLS_COMPOSER_REQUEST = PKG + "request.WritingComposerRequest";
    private static final String PARAM_KIND = "feature_type";
    private static final List<String> CHINA_ONLY_KINDS = Arrays.asList("chat", "shoppingreviews");
    private static final int LEVEL_STANDARD = 1;
    private static final int LEVEL_DETAILED = 2;

    private TextAiComposer() {
    }

    static void init(ClassLoader cl) {
        try {
            Class<?> base = XposedHelpers.findClass(CLS_BASE_HANDLER, cl);
            Class<?> composer = XposedHelpers.findClass(CLS_COMPOSER_REQUEST, cl);
            Method execute = TextAiHook.onlyMethod(
                    XposedHelpers.findClass(CLS_HANDLER, cl), false, void.class);
            Field context = TextAiHook.onlyField(base, Context.class);
            Field request = TextAiHook.onlyField(
                    base, XposedHelpers.findClass(CLS_REQUEST, cl));
            Field length = TextAiHook.onlyField(composer, int.class);
            // One is the header, the other holds the extra parameters.
            List<Field> maps = new ArrayList<>();
            for (Field field : base.getDeclaredFields()) {
                if (field.getType() == Map.class) {
                    field.setAccessible(true);
                    maps.add(field);
                }
            }
            if (maps.size() != 2) {
                throw new IllegalStateException("expected two maps, found " + maps.size());
            }
            XposedBridge.hookMethod(execute, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
                    Object sent = request.get(param.thisObject);
                    if (!composer.isInstance(sent)) {
                        return;
                    }
                    Map<?, ?> first = (Map<?, ?>) maps.get(0).get(param.thisObject);
                    Map<?, ?> second = (Map<?, ?>) maps.get(1).get(param.thisObject);
                    boolean firstIsHeader = TextAiHook.isHeader(first);
                    Map<?, ?> header = firstIsHeader ? first : second;
                    Map<?, ?> extras = firstIsHeader ? second : first;
                    Context ctx = (Context) context.get(param.thisObject);
                    if (extras == null || !extras.containsKey(PARAM_KIND)
                            || TextAiHook.countryFor(ctx, header) == null) {
                        return;
                    }
                    String kind = String.valueOf(extras.get(PARAM_KIND));
                    if (CHINA_ONLY_KINDS.contains(kind) && TextAiHook.keepsChinaOnly(ctx)) {
                        TextAiHook.setStays(true);
                        HookEntry.logI("TextAi: composer kind " + kind + " stays in China");
                        return;
                    }
                    extras.remove(PARAM_KIND);
                    length.setInt(sent, sentencesOf(kind, length.getInt(sent)));
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    TextAiHook.setStays(false);
                }
            });
        } catch (Throwable t) {
            HookEntry.logE("TextAi: the composer stays as it is and may be rejected", t);
        }
    }

    static int sentencesOf(String kind, int level) {
        if (level != LEVEL_STANDARD && level != LEVEL_DETAILED) {
            return level;
        }
        boolean detailed = level == LEVEL_DETAILED;
        switch (kind) {
            case "email":
                return detailed ? 10 : 7;
            case "social":
                return detailed ? 10 : 6;
            default:
                // Also for the kinds that only exist in China, unless they stay there.
                return detailed ? 8 : 5;
        }
    }
}
