package com.lapp.unlockai;

import android.util.Log;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.lang.reflect.Method;

public final class HookEntry implements IXposedHookLoadPackage {
    public static final String TAG = "NotiSumP1";

    public static void logI(String msg) {
        String line = "[" + TAG + "] " + msg;
        try {
            XposedBridge.log(line);
        } catch (Throwable ignored) {
        }
        try {
            Log.i(TAG, msg);
        } catch (Throwable ignored) {
        }
    }

    public static void logE(String msg, Throwable t) {
        String line = "[" + TAG + "] ERROR: " + msg;
        try {
            XposedBridge.log(line);
            if (t != null) {
                XposedBridge.log(t);
            }
        } catch (Throwable ignored) {
        }
        try {
            Log.e(TAG, msg, t);
        } catch (Throwable ignored) {
        }
    }

    public static void hookExactMethod(Method method, XC_MethodHook callback) {
        Class<?>[] paramTypes = method.getParameterTypes();
        Object[] args = new Object[paramTypes.length + 1];
        System.arraycopy(paramTypes, 0, args, 0, paramTypes.length);
        args[paramTypes.length] = callback;
        XposedHelpers.findAndHookMethod(method.getDeclaringClass(), method.getName(), args);
    }

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) {
            return;
        }
        String pkg = lpparam.packageName;
        try {
            if ("android".equals(pkg)) {
                logI("handleLoadPackage: android (process=" + lpparam.processName + ")");
                SystemServerHook.init(lpparam);
            } else if ("com.samsung.android.intellivoiceservice".equals(pkg)) {
                logI("handleLoadPackage: intellivoiceservice (process=" + lpparam.processName + ")");
                IntelliVoiceHook.init(lpparam);
                TextAiHook.init(lpparam);
            } else if ("com.samsung.android.offline.languagemodel.chn".equals(pkg)) {
                logI("handleLoadPackage: AICoreCHN (process=" + lpparam.processName + ")");
                AiCoreChnHook.init(lpparam);
            } else if ("com.android.systemui".equals(pkg)) {
                logI("handleLoadPackage: systemui (process=" + lpparam.processName + ")");
                SystemUiHook.init(lpparam);
            } else if ("com.sec.android.app.shealth".equals(pkg)) {
                if ("com.sec.android.app.shealth".equals(lpparam.processName)) {
                    logI("handleLoadPackage: shealth (process=" + lpparam.processName + ")");
                    HealthInHook.init(lpparam);
                }
            } else if ("com.sec.android.app.sbrowser".equals(pkg)) {
                if ("com.sec.android.app.sbrowser".equals(lpparam.processName)) {
                    logI("handleLoadPackage: sbrowser (process=" + lpparam.processName + ")");
                    SBrowserHook.init(lpparam);
                }
            } else if ("com.sec.android.daemonapp".equals(pkg)) {
                if (pkg.equals(lpparam.processName)) {
                    logI("handleLoadPackage: weather (process=" + lpparam.processName + ")");
                    WeatherHook.init(lpparam);
                }
            } else if ("com.samsung.android.app.dressroom".equals(pkg)) {
                if (pkg.equals(lpparam.processName)
                        || (pkg + ":search").equals(lpparam.processName)) {
                    logI("handleLoadPackage: " + pkg + " (process=" + lpparam.processName + ")");
                    WeatherWallpaperHook.init(lpparam);
                }
            } else if ("com.samsung.android.wallpaper.live".equals(pkg)) {
                // Live wallpaper engines may run in a dedicated subprocess on some One UI builds;
                // WeatherWallpaperHook here only installs lightweight SemFloatingFeature + atomic config.
                logI("handleLoadPackage: " + pkg + " (process=" + lpparam.processName + ")");
                WeatherWallpaperHook.init(lpparam);
            } else if ("com.sec.android.mimage.photoretouching".equals(pkg)) {
                if ("com.sec.android.mimage.photoretouching".equals(lpparam.processName)) {
                    logI("handleLoadPackage: photoretouching (process=" + lpparam.processName + ")");
                    NiceGalleryHook.init(lpparam);
                }
            } else if ("com.samsung.android.app.sketchbook".equals(pkg)) {
                // Other apps open Creative Studio in a process of its own, so all of them count.
                logI("handleLoadPackage: " + pkg + " (process=" + lpparam.processName + ")");
                CreativeStudioHook.init(lpparam);
            } else if ("com.samsung.android.visual.cloudcore".equals(pkg)) {
                if (pkg.equals(lpparam.processName)) {
                    logI("handleLoadPackage: cloudcore (process=" + lpparam.processName + ")");
                    NiceGalleryCloudCoreHook.init(lpparam);
                }
            } else if ("com.samsung.android.smartsuggestions".equals(pkg)) {
                if ("com.samsung.android.smartsuggestions".equals(lpparam.processName)
                        || "com.samsung.android.smartsuggestions:moneta".equals(lpparam.processName)) {
                    logI("handleLoadPackage: smartsuggestions (process=" + lpparam.processName + ")");
                    GoodNudgeHook.init(lpparam);
                }
            } else if ("com.android.settings".equals(pkg)) {
                if ("com.android.settings".equals(lpparam.processName)) {
                    logI("handleLoadPackage: settings (process=" + lpparam.processName + ")");
                    SettingsHook.init(lpparam);
                }
            }
        } catch (Throwable t) {
            logE("handleLoadPackage failed for " + pkg, t);
        }
    }
}
