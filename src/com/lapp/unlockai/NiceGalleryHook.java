package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Samsung Photo Editor (com.sec.android.mimage.photoretouching) hooks.
 * Step 1: Minimal verifiable build switching cloud AI region to US by default
 * and automatically resetting cached China endpoints.
 */
public final class NiceGalleryHook {
    private static final String TARGET_PACKAGE = "com.sec.android.mimage.photoretouching";
    private static final String DEFAULT_COUNTRY_ISO = "US";
    private static final String GLOBAL_CONFIG_SERVER = "scs-config-use2.bixbyllm.com";
    private static final String CLASS_SEM_SYS_PROPS = "android.os.SemSystemProperties";
    private static final String CLASS_SCS_CONFIG =
            "com.samsung.android.connsource.direct.scs.SCSConfiguration";
    private static final String CLASS_SCS_LLM_CONFIG =
            "com.samsung.android.connsource.direct.scs.SCSLLMConfiguration";
    private static final String PROP_COUNTRY_ISO = "ro.csc.countryiso_code";

    private static volatile boolean sEnabled = true;
    private static volatile String sTargetCountryIso = DEFAULT_COUNTRY_ISO;

    private static final AtomicBoolean LOGGED_COUNTRY_ISO = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_PROP_COUNTRY_ISO = new AtomicBoolean(false);

    private NiceGalleryHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null
                || lpparam.classLoader == null
                || !TARGET_PACKAGE.equals(lpparam.processName)) {
            return;
        }

        ClassLoader cl = lpparam.classLoader;
        hookApplicationLifecycle(cl);
        hookSystemCountryIso(cl);
        hookScsConfigClass(cl, CLASS_SCS_CONFIG, "SCSConfiguration");
        hookScsConfigClass(cl, CLASS_SCS_LLM_CONFIG, "SCSLLMConfiguration");
    }

    private static void hookApplicationLifecycle(ClassLoader cl) {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object target = param.thisObject;
                            if (target instanceof Application) {
                                maybeResetChinaEndpoints((Application) target, cl, "app_onCreate");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook Application.onCreate failed", t);
        }
    }

    private static void hookSystemCountryIso(ClassLoader cl) {
        Class<?> sysPropsCls;
        try {
            sysPropsCls = XposedHelpers.findClass(CLASS_SEM_SYS_PROPS, cl);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: find " + CLASS_SEM_SYS_PROPS + " failed", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    sysPropsCls,
                    "getCountryIso",
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!sEnabled) {
                                return;
                            }
                            Object orig = param.getResult();
                            String target = sTargetCountryIso;
                            param.setResult(target);
                            if (LOGGED_COUNTRY_ISO.compareAndSet(false, true)) {
                                HookEntry.logI(
                                        "NiceGalleryHook: getCountryIso overridden ("
                                                + orig
                                                + " -> "
                                                + target
                                                + ")");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook SemSystemProperties.getCountryIso failed", t);
        }

        XC_MethodHook propHook = new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                if (!sEnabled || param.args == null || param.args.length == 0) {
                    return;
                }
                if (PROP_COUNTRY_ISO.equals(param.args[0])) {
                    Object orig = param.getResult();
                    String target = sTargetCountryIso;
                    param.setResult(target);
                    if (LOGGED_PROP_COUNTRY_ISO.compareAndSet(false, true)) {
                        HookEntry.logI(
                                "NiceGalleryHook: "
                                        + PROP_COUNTRY_ISO
                                        + " overridden ("
                                        + orig
                                        + " -> "
                                        + target
                                        + ")");
                    }
                }
            }
        };

        try {
            XposedHelpers.findAndHookMethod(sysPropsCls, "get", String.class, propHook);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook SemSystemProperties.get(String) failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    sysPropsCls, "get", String.class, String.class, propHook);
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: hook SemSystemProperties.get(String, String) failed", t);
        }
    }

    private static void hookScsConfigClass(ClassLoader cl, String className, String simpleName) {
        Class<?> cls;
        try {
            cls = XposedHelpers.findClass(className, cl);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: find " + className + " failed", t);
            return;
        }

        try {
            XposedHelpers.findAndHookMethod(
                    cls,
                    "setConfigServer",
                    String.class,
                    int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!sEnabled || param.args == null || param.args.length == 0) {
                                return;
                            }
                            String host = (String) param.args[0];
                            if (host == null || host.trim().isEmpty() || isChinaEndpoint(host)) {
                                param.args[0] = GLOBAL_CONFIG_SERVER;
                                HookEntry.logI(
                                        "NiceGalleryHook: "
                                                + simpleName
                                                + ".setConfigServer rewritten "
                                                + host
                                                + " -> "
                                                + GLOBAL_CONFIG_SERVER);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook " + simpleName + ".setConfigServer failed", t);
        }

        try {
            XposedBridge.hookAllMethods(
                    cls,
                    "updateEndpoint",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (param.args != null
                                    && param.args.length > 0
                                    && param.args[0] instanceof Context) {
                                maybeResetChinaEndpoint(
                                        (Context) param.args[0],
                                        cls,
                                        simpleName,
                                        "updateEndpoint");
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook " + simpleName + ".updateEndpoint failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    cls,
                    "saveSCSEndpoint",
                    Context.class,
                    String.class,
                    long.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.args != null && param.args.length >= 2) {
                                HookEntry.logI(
                                        "NiceGalleryHook: "
                                                + simpleName
                                                + ".saveSCSEndpoint -> "
                                                + param.args[1]);
                            }
                        }
                    });
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: hook " + simpleName + ".saveSCSEndpoint failed", t);
        }
    }

    private static boolean isChinaEndpoint(String endpoint) {
        if (endpoint == null) {
            return false;
        }
        String lower = endpoint.toLowerCase(Locale.US);
        return lower.contains("cnn1") || lower.contains(".com.cn");
    }

    private static void maybeResetChinaEndpoints(Context ctx, ClassLoader cl, String reason) {
        try {
            Class<?> scsCls = XposedHelpers.findClass(CLASS_SCS_CONFIG, cl);
            maybeResetChinaEndpoint(ctx, scsCls, "SCSConfiguration", reason);
        } catch (Throwable t) {
            HookEntry.logE("NiceGalleryHook: reset SCSConfiguration on " + reason + " failed", t);
        }

        try {
            Class<?> llmCls = XposedHelpers.findClass(CLASS_SCS_LLM_CONFIG, cl);
            maybeResetChinaEndpoint(ctx, llmCls, "SCSLLMConfiguration", reason);
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: reset SCSLLMConfiguration on " + reason + " failed", t);
        }
    }

    private static void maybeResetChinaEndpoint(
            Context ctx, Class<?> configCls, String simpleName, String reason) {
        try {
            if (!sEnabled || ctx == null) {
                return;
            }
            Object instance = XposedHelpers.callStaticMethod(configCls, "getInstance");
            if (instance == null) {
                return;
            }
            Object cachedObj = XposedHelpers.callMethod(instance, "getLastSavedEndpoint", ctx);
            String cached = cachedObj instanceof String ? (String) cachedObj : null;
            if (cached != null && !cached.trim().isEmpty() && isChinaEndpoint(cached)) {
                XposedHelpers.callMethod(instance, "resetEndPointSharedPrefs", ctx);
                HookEntry.logI(
                        "NiceGalleryHook: reset China cache in "
                                + simpleName
                                + " (old="
                                + cached
                                + ", reason="
                                + reason
                                + ")");
            }
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryHook: maybeResetChinaEndpoint failed for "
                            + simpleName
                            + " ("
                            + reason
                            + ")",
                    t);
        }
    }
}
