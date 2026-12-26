package com.lapp.unlockai;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;
import org.json.JSONObject;

public final class AiCoreChnHook {
    private static final String MARKER = "__NOTI_SUMMARY__";
    private static final String PLAYGROUND_MARKER = "__NOTI_PLAYGROUND__";
    private static final String DEFAULT_ADAPTER = "default_adapter";
    private static final String CLS_MINICPM_NATIVE = "com.samsung.android.minicpm.MinicpmNative";
    private static final String PROMPT_UNIFIED =
            "把下面这段内容改写成一句20字左右的通知摘要\n"
                    + "规则\n"
                    + "1. 只输出一句话，字数控制在20字\n"
                    + "2. 保留核心的人、事、时间、地点、金额或验证码\n"
                    + "3. 抽象长网名统称群友，发癫玩梗长文直接说意图，不复述细节\n"
                    + "4. 看不懂的缩写或无上下文短句直接保留原词，不瞎猜\n"
                    + "5. 遇到表格或清单，只概括主题和总价，不逐项罗列\n"
                    + "%s";
    private static final int MAX_INPUT_CHARS = 1200;
    private static final ThreadLocal<Boolean> IS_NOTI_SUMMARY = new ThreadLocal<>();
    private static final ThreadLocal<String> SUMMARY_TYPE = new ThreadLocal<>();
    private static final ThreadLocal<String> NOTI_SUMMARY_PROMPT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> IS_PLAYGROUND = new ThreadLocal<>();
    private static final ThreadLocal<String> PLAYGROUND_PROMPT = new ThreadLocal<>();
    private static final ThreadLocal<String> PLAYGROUND_ADAPTER = new ThreadLocal<>();
    private static final Object CONT_LOCK = new Object();
    private static final WeakHashMap<Object, RequestContext> CONTINUATION_CONTEXTS =
            new WeakHashMap<>();

    private static final class RequestContext {
        final boolean isNotiSummary;
        final String summaryType;
        final String notiSummaryPrompt;
        final boolean isPlayground;
        final String playgroundPrompt;
        final String playgroundAdapter;

        RequestContext(
                boolean isNotiSummary,
                String summaryType,
                String notiSummaryPrompt,
                boolean isPlayground,
                String playgroundPrompt,
                String playgroundAdapter) {
            this.isNotiSummary = isNotiSummary;
            this.summaryType = summaryType;
            this.notiSummaryPrompt = notiSummaryPrompt;
            this.isPlayground = isPlayground;
            this.playgroundPrompt = playgroundPrompt;
            this.playgroundAdapter = playgroundAdapter;
        }
    }

    private static void applyThreadLocals(RequestContext ctx) {
        if (ctx.isNotiSummary) {
            IS_NOTI_SUMMARY.set(Boolean.TRUE);
            SUMMARY_TYPE.set(ctx.summaryType);
            if (ctx.notiSummaryPrompt != null) {
                NOTI_SUMMARY_PROMPT.set(ctx.notiSummaryPrompt);
            } else {
                NOTI_SUMMARY_PROMPT.remove();
            }
        } else {
            IS_NOTI_SUMMARY.remove();
            SUMMARY_TYPE.remove();
            NOTI_SUMMARY_PROMPT.remove();
        }
        if (ctx.isPlayground) {
            IS_PLAYGROUND.set(Boolean.TRUE);
            PLAYGROUND_PROMPT.set(ctx.playgroundPrompt);
            PLAYGROUND_ADAPTER.set(ctx.playgroundAdapter);
        } else {
            IS_PLAYGROUND.remove();
            PLAYGROUND_PROMPT.remove();
            PLAYGROUND_ADAPTER.remove();
        }
    }

    private static void clearThreadLocals() {
        IS_NOTI_SUMMARY.remove();
        SUMMARY_TYPE.remove();
        NOTI_SUMMARY_PROMPT.remove();
        IS_PLAYGROUND.remove();
        PLAYGROUND_PROMPT.remove();
        PLAYGROUND_ADAPTER.remove();
    }

    private static Object extractContinuation(Object[] args) {
        if (args == null || args.length == 0) {
            return null;
        }
        Object last = args[args.length - 1];
        if (last == null) {
            return null;
        }
        for (Class<?> c = last.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            for (Class<?> iface : c.getInterfaces()) {
                if ("kotlin.coroutines.Continuation".equals(iface.getName())) {
                    return last;
                }
            }
        }
        return null;
    }

    private static Object extractParentCompletion(Object cont) {
        if (cont == null) {
            return null;
        }
        try {
            Method m = cont.getClass().getMethod("getCompletion");
            return m.invoke(cont);
        } catch (Throwable ignored) {
        }
        for (Class<?> c = cont.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField("completion");
                f.setAccessible(true);
                return f.get(cont);
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static boolean isCoroutineSuspended(Object res) {
        return res != null
                && "COROUTINE_SUSPENDED".equals(res.toString())
                && res.getClass().getName().endsWith("CoroutineSingletons");
    }

    private AiCoreChnHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        AiCoreChnDexResolver.Anchors anchors = AiCoreChnDexResolver.resolve(lpparam);
        HookEntry.logI("AiCoreChnHook: anchors " + anchors.summary());
        ClassLoader cl = lpparam.classLoader;
        hookFeatureGate(cl, anchors);
        hookLoraApply(cl, anchors);
        hookInferenceManager(cl, anchors);
        hookPromptTemplate(cl, anchors);
    }

    private static void hookFeatureGate(ClassLoader cl, AiCoreChnDexResolver.Anchors anchors) {
        try {
            // 1. Bypass 9001 Feature unavailable on call_summary fallback
            Class<?> featureGateCls = XposedHelpers.findClassIfExists(anchors.featureGateClass, cl);
            if (featureGateCls == null) {
                HookEntry.logE(
                        "AICoreCHN feature gate class (" + anchors.featureGateClass + ") not found",
                        null);
                return;
            }
            Method targetMethod = resolveBooleanStringMethodPreferName(
                    featureGateCls, anchors.featureGateMethod);
            XC_MethodHook gateHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (param.args != null && param.args.length >= 1
                                && "call_summary".equals(param.args[0])) {
                            param.setResult(Boolean.TRUE);
                        }
                    } catch (Throwable t) {
                        HookEntry.logE("AICoreCHN featureGate hook failed", t);
                    }
                }
            };
            if (targetMethod != null) {
                HookEntry.hookExactMethod(targetMethod, gateHook);
            } else {
                XposedBridge.hookAllMethods(featureGateCls, anchors.featureGateMethod, gateHook);
            }
        } catch (Throwable t) {
            HookEntry.logE("AICoreCHN hookFeatureGate init failed", t);
        }
    }

    private static Method resolveBooleanStringMethodPreferName(Class<?> cls, String preferredName) {
        if (preferredName != null) {
            try {
                Method m = cls.getDeclaredMethod(preferredName, String.class);
                if (m.getReturnType() == boolean.class) {
                    return m;
                }
            } catch (NoSuchMethodException ignored) {
            }
        }
        for (Method m : cls.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1
                    && params[0] == String.class
                    && m.getReturnType() == boolean.class) {
                return m;
            }
        }
        return null;
    }

    private static void hookLoraApply(ClassLoader cl, AiCoreChnDexResolver.Anchors anchors) {
        XC_MethodHook loraHook = new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam p) {
                try {
                    if (p.args != null && p.args.length >= 1
                            && "callsummary".equals(p.args[0])) {
                        if (Boolean.TRUE.equals(IS_PLAYGROUND.get())) {
                            String adapter = PLAYGROUND_ADAPTER.get();
                            if (adapter == null || adapter.trim().isEmpty()) {
                                adapter = DEFAULT_ADAPTER;
                            }
                            p.args[0] = adapter;
                        } else if (Boolean.TRUE.equals(IS_NOTI_SUMMARY.get())) {
                            p.args[0] = DEFAULT_ADAPTER;
                        }
                    }
                } catch (Throwable t) {
                    HookEntry.logE("LoRA apply hook failed", t);
                }
            }
        };

        // Primary: DEX-resolved Java wrapper invoking MinicpmNative.nativeApplyLora(String)
        if (!anchors.loraApplyClass.isEmpty() && !anchors.loraApplyMethod.isEmpty()) {
            try {
                Class<?> wrapperCls = XposedHelpers.findClassIfExists(anchors.loraApplyClass, cl);
                if (wrapperCls != null) {
                    Method applyMethod = wrapperCls.getDeclaredMethod(
                            anchors.loraApplyMethod, String.class);
                    if (applyMethod.getReturnType() == void.class) {
                        HookEntry.hookExactMethod(applyMethod, loraHook);
                        HookEntry.logI("Hooked LoRA apply: "
                                + anchors.loraApplyClass + "." + anchors.loraApplyMethod);
                        return;
                    }
                }
            } catch (Throwable t) {
                HookEntry.logE("Primary LoRA apply hook failed, trying JNI fallback", t);
            }
        }

        // Fallback: un-obfuscated JNI method MinicpmNative.nativeApplyLora(String)
        try {
            Class<?> nativeCls = XposedHelpers.findClassIfExists(CLS_MINICPM_NATIVE, cl);
            if (nativeCls != null) {
                Method nativeMethod = nativeCls.getDeclaredMethod("nativeApplyLora", String.class);
                if (nativeMethod.getReturnType() == void.class) {
                    HookEntry.hookExactMethod(nativeMethod, loraHook);
                    HookEntry.logI("Hooked LoRA apply fallback: MinicpmNative.nativeApplyLora");
                    return;
                }
            }
            HookEntry.logE("AICoreCHN LoRA apply target not found", null);
        } catch (Throwable t) {
            HookEntry.logE("Fallback LoRA apply hook failed", t);
        }
    }

    private static void hookInferenceManager(ClassLoader cl, AiCoreChnDexResolver.Anchors anchors) {
        try {
            // 2. Detect & strip marker in InferenceManager
            Class<?> infMgrCls = XposedHelpers.findClassIfExists(anchors.inferenceManagerClass, cl);
            if (infMgrCls == null) {
                HookEntry.logE(
                        "AICoreCHN InferenceManager class ("
                                + anchors.inferenceManagerClass
                                + ") not found",
                        null);
                return;
            }
            XC_MethodHook infHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object cont = extractContinuation(param.args);
                        if (param.args != null && param.args.length >= 2
                                && param.args[1] instanceof String) {
                            String text = (String) param.args[1];
                            if (text.startsWith(MARKER)) {
                                text = text.substring(MARKER.length());
                                String summaryType = "direct";
                                String customPrompt = null;
                                try {
                                    JSONObject obj = new JSONObject(text);
                                    summaryType = obj.optString("type", "direct");
                                    customPrompt = formatNotiSummaryPrompt(
                                            obj.optString("promptTemplate", ""));
                                    String conv = obj.optString("conversation", "");
                                    if (!conv.trim().isEmpty()) {
                                        text = conv.trim();
                                    }
                                } catch (Throwable ignored) {
                                }
                                if (text.length() > MAX_INPUT_CHARS) {
                                    text = text.substring(0, MAX_INPUT_CHARS);
                                }
                                param.args[1] = text;
                                RequestContext reqCtx = new RequestContext(
                                        true, summaryType, customPrompt, false, null, null);
                                applyThreadLocals(reqCtx);
                                if (cont != null) {
                                    synchronized (CONT_LOCK) {
                                        CONTINUATION_CONTEXTS.put(cont, reqCtx);
                                    }
                                }
                                return;
                            } else if (text.startsWith(PLAYGROUND_MARKER)) {
                                String rawJson = text.substring(PLAYGROUND_MARKER.length());
                                String mode = "prompt";
                                String promptTemplate = "";
                                String userText = "";
                                String adapter = DEFAULT_ADAPTER;
                                try {
                                    JSONObject obj = new JSONObject(rawJson);
                                    mode = obj.optString("mode", "prompt");
                                    promptTemplate = obj.optString("promptTemplate", "");
                                    userText = obj.optString("text", "").trim();
                                    adapter = obj.optString("adapter", DEFAULT_ADAPTER).trim();
                                } catch (Throwable ignored) {
                                }
                                if (userText.isEmpty()) {
                                    userText = rawJson.trim();
                                }
                                if (userText.length() > MAX_INPUT_CHARS) {
                                    userText = userText.substring(0, MAX_INPUT_CHARS);
                                }
                                if (adapter.isEmpty()) {
                                    adapter = DEFAULT_ADAPTER;
                                }
                                String effectivePrompt;
                                if ("free".equals(mode)) {
                                    effectivePrompt = "%s";
                                } else {
                                    String formatted = formatNotiSummaryPrompt(promptTemplate);
                                    effectivePrompt = (formatted != null && !formatted.isEmpty())
                                            ? formatted
                                            : "%s";
                                }
                                param.args[1] = userText;
                                RequestContext reqCtx = new RequestContext(
                                        false, null, null, true, effectivePrompt, adapter);
                                applyThreadLocals(reqCtx);
                                if (cont != null) {
                                    synchronized (CONT_LOCK) {
                                        CONTINUATION_CONTEXTS.put(cont, reqCtx);
                                    }
                                }
                                return;
                            }
                        }
                        if (cont != null) {
                            RequestContext restored;
                            synchronized (CONT_LOCK) {
                                restored = CONTINUATION_CONTEXTS.get(cont);
                                if (restored == null) {
                                    Object parent = extractParentCompletion(cont);
                                    if (parent != null) {
                                        restored = CONTINUATION_CONTEXTS.get(parent);
                                    }
                                }
                            }
                            if (restored != null) {
                                applyThreadLocals(restored);
                            }
                        }
                    } catch (Throwable t) {
                        HookEntry.logE("AICoreCHN InferenceManager before failed", t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        clearThreadLocals();
                        if (param.getThrowable() != null
                                || !isCoroutineSuspended(param.getResult())) {
                            Object cont = extractContinuation(param.args);
                            if (cont != null) {
                                Object parent = extractParentCompletion(cont);
                                synchronized (CONT_LOCK) {
                                    CONTINUATION_CONTEXTS.remove(cont);
                                    if (parent != null) {
                                        CONTINUATION_CONTEXTS.remove(parent);
                                    }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            };

            boolean hooked = false;
            for (Method m : infMgrCls.getDeclaredMethods()) {
                Class<?>[] params = m.getParameterTypes();
                if (anchors.inferenceManagerMethod.equals(m.getName())
                        && params.length >= 2
                        && params[1] == String.class) {
                    HookEntry.hookExactMethod(m, infHook);
                    hooked = true;
                }
            }
            if (!hooked) {
                for (Method m : infMgrCls.getDeclaredMethods()) {
                    Class<?>[] params = m.getParameterTypes();
                    if (params.length >= 2 && params[1] == String.class) {
                        HookEntry.hookExactMethod(m, infHook);
                        hooked = true;
                    }
                }
            }
            if (!hooked) {
                XposedBridge.hookAllMethods(infMgrCls, anchors.inferenceManagerMethod, infHook);
            }
        } catch (Throwable t) {
            HookEntry.logE("AICoreCHN hookInferenceManager init failed", t);
        }
    }

    private static void hookPromptTemplate(ClassLoader cl, AiCoreChnDexResolver.Anchors anchors) {
        try {
            // 3. Swap prompt template in prompt helper
            Class<?> promptCls = XposedHelpers.findClassIfExists(anchors.promptRepoClass, cl);
            if (promptCls == null) {
                HookEntry.logE(
                        "AICoreCHN prompt class (" + anchors.promptRepoClass + ") not found",
                        null);
                return;
            }
            XC_MethodHook promptHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if (Boolean.TRUE.equals(IS_PLAYGROUND.get())) {
                            String prompt = PLAYGROUND_PROMPT.get();
                            if (prompt == null || prompt.isEmpty()) {
                                prompt = "%s";
                            }
                            param.setResult(prompt);
                        } else if (Boolean.TRUE.equals(IS_NOTI_SUMMARY.get())) {
                            String customPrompt = NOTI_SUMMARY_PROMPT.get();
                            if (customPrompt != null && !customPrompt.isEmpty()) {
                                param.setResult(customPrompt);
                            } else {
                                param.setResult(PROMPT_UNIFIED);
                            }
                        }
                    } catch (Throwable t) {
                        HookEntry.logE("AICoreCHN prompt hook failed", t);
                    }
                }
            };

            boolean hooked = false;
            for (Method m : promptCls.getDeclaredMethods()) {
                if (anchors.promptRepoMethod.equals(m.getName())
                        && m.getReturnType() == String.class) {
                    HookEntry.hookExactMethod(m, promptHook);
                    hooked = true;
                }
            }
            if (!hooked) {
                for (Method m : promptCls.getDeclaredMethods()) {
                    if (m.getReturnType() == String.class && !"toString".equals(m.getName())) {
                        HookEntry.hookExactMethod(m, promptHook);
                        hooked = true;
                    }
                }
            }
            if (!hooked) {
                XposedBridge.hookAllMethods(promptCls, anchors.promptRepoMethod, promptHook);
            }
        } catch (Throwable t) {
            HookEntry.logE("AICoreCHN hookPromptTemplate init failed", t);
        }
    }

    /**
     * Sanitizes a custom prompt template so String.format(template, conversation) keeps only the
     * first %s placeholder, escapes stray % characters, and appends \n%s when %s is absent.
     */
    private static String formatNotiSummaryPrompt(String rawPrompt) {
        if (rawPrompt == null) {
            return null;
        }
        String trimmed = rawPrompt.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder(trimmed.length() + 8);
        boolean keptFirstPlaceholder = false;
        int len = trimmed.length();
        for (int i = 0; i < len; i++) {
            char c = trimmed.charAt(i);
            if (c != '%') {
                sb.append(c);
                continue;
            }
            if (!keptFirstPlaceholder && i + 1 < len && trimmed.charAt(i + 1) == 's') {
                sb.append("%s");
                keptFirstPlaceholder = true;
                i++;
            } else if (i + 1 < len && trimmed.charAt(i + 1) == '%') {
                sb.append("%%");
                i++;
            } else {
                sb.append("%%");
            }
        }
        if (!keptFirstPlaceholder) {
            sb.append("\n%s");
        }
        return sb.toString();
    }
}
