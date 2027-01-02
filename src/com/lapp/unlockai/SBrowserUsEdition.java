package com.lapp.unlockai;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/**
 * Lets the China build of Samsung Internet run as the US edition.
 *
 * The build check alone is not enough. Any build also asks the SIM card and the firmware for the
 * country, so all four answers change together or none of them does.
 */
final class SBrowserUsEdition {
    private static final String COUNTRY = "US";
    private static final String APP_INFO =
            "com.sec.android.app.sbrowser.common.application.AppInfo";
    private static final String COUNTRY_UTIL =
            "com.sec.android.app.sbrowser.common.device.CountryUtil";
    private static final String SYSTEM_PROPERTIES =
            "com.sec.android.app.sbrowser.common.device.SystemProperties";

    /** Null until decided. One run of the browser keeps one edition, a new choice needs a restart. */
    private static volatile Boolean sActive;

    private SBrowserUsEdition() {
    }

    /** Returns false, with nothing changed, when this browser version lacks any of the four. */
    static boolean hook(ClassLoader cl) {
        Method chinaBuild;
        Method[] countries;
        try {
            chinaBuild = find(cl, APP_INFO, "isCnApk", boolean.class);
            countries = new Method[] {
                find(cl, COUNTRY_UTIL, "getCountryIsoCode", String.class),
                find(cl, SYSTEM_PROPERTIES, "getCscCountryIsoCode", String.class),
                find(cl, SYSTEM_PROPERTIES, "getCountryCodeintoLocaleForGED", String.class),
            };
        } catch (Throwable t) {
            HookEntry.logE("SBrowserUsEdition: not available in this browser version", t);
            return false;
        }
        XposedBridge.hookMethod(chinaBuild, answer(Boolean.FALSE));
        for (Method country : countries) {
            XposedBridge.hookMethod(country, answer(COUNTRY));
        }
        return true;
    }

    /** The first call counts. */
    static synchronized void decide(boolean active) {
        if (sActive == null) {
            sActive = active;
            HookEntry.logI("SBrowserUsEdition: this run uses the "
                    + (active ? "US" : "original") + " edition");
        }
    }

    static boolean isActive() {
        return Boolean.TRUE.equals(sActive);
    }

    static boolean isDecided() {
        return sActive != null;
    }

    private static XC_MethodHook answer(Object value) {
        return new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                if (isActive()) {
                    param.setResult(value);
                }
            }
        };
    }

    private static Method find(ClassLoader cl, String className, String name, Class<?> returnType)
            throws ReflectiveOperationException {
        Method method = Class.forName(className, false, cl).getDeclaredMethod(name);
        if (!Modifier.isStatic(method.getModifiers()) || method.getReturnType() != returnType) {
            throw new NoSuchMethodException(method.toString());
        }
        method.setAccessible(true);
        return method;
    }
}
