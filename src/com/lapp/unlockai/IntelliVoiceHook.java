package com.lapp.unlockai;

import android.content.Context;
import android.os.Binder;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;

public final class IntelliVoiceHook {
    static final String MARKER = "__NOTI_SUMMARY__";
    static final String PLAYGROUND_MARKER = "__NOTI_PLAYGROUND__";
    private static final String MODULE_PKG = "com.lapp.unlockai";
    private static final String FEATURE_SUMMARIZER = "FT_SUMMARIZER";
    private static final String CLS_BINDER =
            "com.samsung.android.intellivoiceservice.llm.SummarizationService$SummarizationServiceBinder";
    private static final String CLS_ACCESS_VERIFIER =
            "com.samsung.android.intellivoiceservice.common.util.AccessVerifier";
    private static final String CLS_OBSERVER2 =
            "com.samsung.android.sivs.ai.sdkcommon.language.ILlmServiceObserver2";
    private static final ThreadLocal<Boolean> ALLOW_PLAYGROUND_THIS_THREAD = new ThreadLocal<>();

    private IntelliVoiceHook() {
    }

    private static Context resolveBinderContext(Object binderObj) {
        if (binderObj == null) {
            return null;
        }
        Class<?> cls = binderObj.getClass();
        for (String preferredName : new String[] { "P", "R" }) {
            try {
                Method m = cls.getDeclaredMethod(preferredName);
                if (Context.class.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    Object direct = m.invoke(binderObj);
                    if (direct instanceof Context) {
                        return (Context) direct;
                    }
                }
            } catch (NoSuchMethodException ignored) {
            } catch (Throwable ignored) {
            }
        }
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getParameterCount() == 0 && Context.class.isAssignableFrom(m.getReturnType())) {
                try {
                    m.setAccessible(true);
                    Object res = m.invoke(binderObj);
                    if (res instanceof Context) {
                        return (Context) res;
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        for (Field f : cls.getDeclaredFields()) {
            if (WeakReference.class.isAssignableFrom(f.getType())) {
                try {
                    f.setAccessible(true);
                    Object ref = f.get(binderObj);
                    if (ref instanceof WeakReference<?>) {
                        Object target = ((WeakReference<?>) ref).get();
                        if (target instanceof Context) {
                            return (Context) target;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return null;
    }

    private static boolean isCallerOurModule(Object binderObj) {
        try {
            int callingUid = Binder.getCallingUid();
            Context ctx = resolveBinderContext(binderObj);
            if (ctx == null) {
                return false;
            }
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(callingUid);
            if (pkgs == null) {
                return false;
            }
            for (String p : pkgs) {
                if (MODULE_PKG.equals(p)) {
                    return true;
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("IntelliVoice caller check failed", t);
        }
        return false;
    }

    private static Method resolveAccessVerifyMethod(Class<?> verifierCls) {
        try {
            Method preferred = verifierCls.getDeclaredMethod("b", String.class);
            if (preferred.getReturnType() == boolean.class) {
                return preferred;
            }
        } catch (NoSuchMethodException ignored) {
        }
        for (Method m : verifierCls.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1
                    && params[0] == String.class
                    && m.getReturnType() == boolean.class) {
                return m;
            }
        }
        return null;
    }

    private static boolean isSummarizeOnDeviceSignature(Method m, Class<?> observer2Cls) {
        Class<?>[] params = m.getParameterTypes();
        if (params.length != 5 || m.getReturnType() != void.class) {
            return false;
        }
        boolean matchObserver = observer2Cls != null
                ? observer2Cls.isAssignableFrom(params[3])
                : params[3].getName().contains("ILlmServiceObserver2");
        return Map.class.isAssignableFrom(params[0])
                && params[1] == String.class
                && params[2] == String.class
                && matchObserver
                && Map.class.isAssignableFrom(params[4]);
    }

    private static Method resolveSummarizeOnDeviceMethod(Class<?> binderCls, ClassLoader cl) {
        Class<?> observer2Cls = XposedHelpers.findClassIfExists(CLS_OBSERVER2, cl);
        for (String preferredName : new String[] { "c1", "s1", "summarizeOnDevice" }) {
            for (Method m : binderCls.getDeclaredMethods()) {
                if (preferredName.equals(m.getName()) && isSummarizeOnDeviceSignature(m, observer2Cls)) {
                    return m;
                }
            }
        }
        for (Method m : binderCls.getDeclaredMethods()) {
            if (isSummarizeOnDeviceSignature(m, observer2Cls)) {
                return m;
            }
        }
        return null;
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader cl = lpparam.classLoader;

        try {
            Class<?> verifierCls = XposedHelpers.findClassIfExists(CLS_ACCESS_VERIFIER, cl);
            if (verifierCls == null) {
                HookEntry.logE("IntelliVoice AccessVerifier class not found", null);
            } else {
                XC_MethodHook verifierHook = new XC_MethodHook() {
                    @Override
                    protected void beforeHookedMethod(MethodHookParam param) {
                        try {
                            if (Boolean.TRUE.equals(ALLOW_PLAYGROUND_THIS_THREAD.get())
                                    && param.args != null
                                    && param.args.length == 1
                                    && FEATURE_SUMMARIZER.equals(param.args[0])) {
                                param.setResult(Boolean.TRUE);
                            }
                        } catch (Throwable t) {
                            HookEntry.logE("IntelliVoice AccessVerifier hook failed", t);
                        }
                    }
                };
                Method verifyMethod = resolveAccessVerifyMethod(verifierCls);
                if (verifyMethod != null) {
                    HookEntry.hookExactMethod(verifyMethod, verifierHook);
                } else {
                    XposedBridge.hookAllMethods(verifierCls, "b", verifierHook);
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("IntelliVoice AccessVerifier init failed", t);
        }

        try {
            Class<?> binderCls = XposedHelpers.findClassIfExists(CLS_BINDER, cl);
            if (binderCls == null) {
                HookEntry.logE("IntelliVoice SummarizationServiceBinder class not found", null);
                return;
            }
            XC_MethodHook summarizeHook = new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    ALLOW_PLAYGROUND_THIS_THREAD.remove();
                    try {
                        if (param.args != null
                                && param.args.length >= 3
                                && param.args[1] instanceof String) {
                            String input = (String) param.args[1];
                            if (input.startsWith(PLAYGROUND_MARKER)) {
                                if (isCallerOurModule(param.thisObject)) {
                                    ALLOW_PLAYGROUND_THIS_THREAD.set(Boolean.TRUE);
                                } else {
                                    param.args[1] = input.substring(PLAYGROUND_MARKER.length());
                                    HookEntry.logI("IntelliVoice playground request rejected: unauthorized caller");
                                }
                                return;
                            }
                            if ("ActionPoint".equals(param.args[2]) && !input.startsWith(MARKER)) {
                                param.args[1] = MARKER + input;
                            }
                        }
                    } catch (Throwable t) {
                        HookEntry.logE("IntelliVoice summarize hook failed", t);
                    }
                }

                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    ALLOW_PLAYGROUND_THIS_THREAD.remove();
                }
            };
            Method target = resolveSummarizeOnDeviceMethod(binderCls, cl);
            if (target != null) {
                HookEntry.hookExactMethod(target, summarizeHook);
            } else {
                XposedBridge.hookAllMethods(binderCls, "s1", summarizeHook);
            }
        } catch (Throwable t) {
            HookEntry.logE("IntelliVoice Binder hook init failed", t);
        }
    }
}
