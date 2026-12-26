package com.lapp.unlockai;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * LSPosed hooks for Samsung Health Global ({@code com.sec.android.app.shealth}).
 *
 * <p>Scopes:
 * <ul>
 *   <li>Unlock {@code Set Features} entry, bypass the daily password verification gate, and
 *       bypass the secondary developer-key dialog for {@code dev_mode_key_validation}.</li>
 *   <li>Support toggling and persisting DataPlatform developer mode ({@code DEVELOPER_MODE} /
 *       {@code SDK_POLICY_CONTROL}) for third-party HealthData clients.</li>
 *   <li>Bypass CN locale, missing {@code offline.languagemodel}, floating feature, SCS, and
 *       {@code ProdFinal} reset gates for Health Assist / Insight LLM.</li>
 *   <li>Bridge Health Assist insight generation ({@code m2c.b} / {@code yuu.b}) to UnlockAI's
 *       {@code healthin_generate} ContentProvider endpoint on a background thread.</li>
 * </ul>
 */
public final class HealthInHook {
    private static final Uri CONFIG_URI = Uri.parse("content://com.lapp.unlockai.config/healthin");
    private static final String CONFIG_METHOD_GET = "get_healthin_config";
    private static final String CONFIG_METHOD_GENERATE = "healthin_generate";
    private static final String KEY_ENABLED = "enabled";
    private static final String KEY_UNLOCK_SET_FEATURES = "unlock_set_features";
    private static final String KEY_DATA_DEV_MODE = "healthin_data_dev_mode";
    private static final String KEY_CLOUD_AI_ENABLED = "healthin_cloud_ai_enabled";
    private static final String KEY_CLOUD_TIMEOUT_SEC = "healthin_cloud_timeout_sec";
    private static final String KEY_HEALTH_CONTEXT = "health_context";
    private static final String KEY_TIMEOUT_MS = "timeout_ms";
    private static final String KEY_SUCCESS = "success";
    private static final String KEY_TITLE = "title";
    private static final String KEY_BODY = "body";
    private static final String KEY_ERROR = "error";
    private static final String KEY_LATENCY_MS = "latency_ms";

    private static final String CLS_FEATURE_MANAGER =
            "com.samsung.android.app.shealth.config.FeatureManager";
    private static final String CLS_FEATURE_VERIFICATION_UTILS =
            "com.samsung.android.app.shealth.config.FeatureVerificationUtils";
    private static final String CLS_FEATURE =
            "com.samsung.android.app.shealth.config.Feature";
    private static final String CLS_FEATURE_LIST_ACTIVITY =
            "com.samsung.android.app.shealth.config.FeatureListActivity";
    private static final String CLS_DATA_CONFIG =
            "com.samsung.android.sdk.healthdata.privileged.config.DataConfig";
    private static final String CLS_DATA_FEATURE =
            "com.samsung.android.sdk.healthdata.privileged.config.DataConfig$DataFeature";
    private static final String FEATURE_KEY_DEV_MODE = "dev_mode_key_validation";
    private static final String FEATURE_KEY_DATA_SDK_DEV_MODE =
            "data_sdk_dev_mode_key_validation";
    private static final String CLS_SCS_FEATURE =
            "com.samsung.android.sdk.scs.base.feature.Feature";
    private static final String CLS_KOTLIN_PAIR = "kotlin.Pair";
    private static final String CLS_COROUTINE_SINGLETONS =
            "kotlin.coroutines.intrinsics.CoroutineSingletons";

    private static final String SCS_FEATURE_SUGGESTION = "FEATURE_AI_GEN_SUGGESTION";
    private static final String SCS_FEATURE_SUGGESTION_ONDEVICE =
            "FEATURE_AI_GEN_SUGGESTION_ONDEVICE";

    private static final double MIN_SUPPORTED_MODEL_VERSION = 4.0d;
    private static final int DEFAULT_CLOUD_TIMEOUT_SEC = 30;
    private static final String CONFIG_CACHE_FILE = "unlockai_healthin_config.properties";
    private static final long INIT_SYNC_TIMEOUT_MS = 250L;
    private static final long CONFIG_TTL_MS = 300_000L;
    private static final long CONFIG_RETRY_BACKOFF_MS = 3_000L;

    private static final ExecutorService CONFIG_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final ExecutorService CLOUD_EXECUTOR = Executors.newFixedThreadPool(2);
    private static final Object REFRESH_LOCK = new Object();
    private static final Object CACHE_IO_LOCK = new Object();
    private static final AtomicBoolean LOGGED_AI_GATE_BYPASS = new AtomicBoolean(false);
    private static final AtomicBoolean LOGGED_CONFIG_ERROR = new AtomicBoolean(false);
    private static volatile HealthInDexResolver.Anchors sAnchors = new HealthInDexResolver.Anchors();

    private static volatile Context sAppContext;
    private static volatile ClassLoader sAppClassLoader;
    private static volatile boolean sHealthInEnabled = false;
    private static volatile boolean sUnlockSetFeatures = true;
    private static volatile boolean sDataDevMode = false;
    private static volatile boolean sCloudAiEnabled = false;
    private static volatile int sCloudTimeoutSec = DEFAULT_CLOUD_TIMEOUT_SEC;
    private static volatile boolean sConfigLoaded = false;
    private static volatile boolean sObserverRegistered = false;
    private static volatile long sLastRefreshElapsedMs = 0L;
    private static volatile long sLastAttemptElapsedMs = 0L;

    private HealthInHook() {
    }

    public static void init(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.classLoader == null) {
            return;
        }
        sAnchors = HealthInDexResolver.resolve(lpparam);
        HookEntry.logI("HealthInHook: anchors " + sAnchors.summary());
        ClassLoader cl = lpparam.classLoader;
        sAppClassLoader = cl;
        hookApplicationLifecycle();
        hookFeatureManager(cl);
        hookFeatureVerificationUtils(cl);
        hookDeveloperModeValidationBypass(cl);
        hookDataPlatformDeveloperMode(cl);
        hookAiAdmissionGates(cl, sAnchors);
        hookFeatureSetDevPersistence(cl);
        hookCloudInsightGeneration(cl, sAnchors);
    }

    private static void hookApplicationLifecycle() {
        try {
            XposedHelpers.findAndHookMethod(
                    Application.class,
                    "onCreate",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Object target = param.thisObject;
                            if (target instanceof Application) {
                                ensureInitialized((Application) target);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook Application.onCreate failed", t);
        }
    }

    private static void hookFeatureManager(ClassLoader classLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLS_FEATURE_MANAGER,
                    classLoader,
                    "isEnabled",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldUnlockSetFeatures()) {
                                param.setResult(true);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook FeatureManager.isEnabled failed", t);
        }
    }

    private static void hookFeatureVerificationUtils(ClassLoader classLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLS_FEATURE_VERIFICATION_UTILS,
                    classLoader,
                    "isVerified",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldUnlockSetFeatures()) {
                                param.setResult(true);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook FeatureVerificationUtils.isVerified failed", t);
        }
    }

    private static void ensureInitialized(Application app) {
        Context appCtx = app.getApplicationContext();
        if (appCtx == null) {
            appCtx = app;
        }
        sAppContext = appCtx;
        boolean loadedFromCache = loadLocalCache(appCtx);
        registerConfigObserverOnce(appCtx);
        final Context refreshCtx = appCtx;
        Future<?> initFuture = CONFIG_EXECUTOR.submit(() -> refreshConfigSync(refreshCtx, true));
        if (!loadedFromCache && !sConfigLoaded) {
            try {
                initFuture.get(INIT_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void registerConfigObserverOnce(Context ctx) {
        if (sObserverRegistered) {
            return;
        }
        synchronized (REFRESH_LOCK) {
            if (sObserverRegistered) {
                return;
            }
            try {
                ContentObserver observer = new ContentObserver(new Handler(Looper.getMainLooper())) {
                    @Override
                    public void onChange(boolean selfChange) {
                        CONFIG_EXECUTOR.execute(() -> refreshConfigSync(ctx, true));
                    }
                };
                ctx.getContentResolver().registerContentObserver(CONFIG_URI, true, observer);
                sObserverRegistered = true;
            } catch (Throwable t) {
                HookEntry.logE("HealthInHook: registerConfigObserver failed", t);
            }
        }
    }

    private static void hookAiAdmissionGates(
            ClassLoader classLoader,
            HealthInDexResolver.Anchors anchors
    ) {
        hookStaticBooleanGate(
                classLoader,
                anchors.featureLoaderClass,
                anchors.featureLoaderSlcMethod,
                () -> {
                    logAiBypassOnce();
                    return true;
                },
                "FeatureLoader.slc"
        );
        hookStaticBooleanGate(
                classLoader,
                anchors.featureLoaderClass,
                anchors.featureLoaderCnMethod,
                () -> {
                    ensureSupportedModelVersion(classLoader, anchors);
                    logAiBypassOnce();
                    return true;
                },
                "FeatureLoader.cn"
        );
        hookNonStubFunctionInfo(classLoader, anchors);
        hookStaticBooleanGate(
                classLoader,
                anchors.varUtilsClass,
                anchors.varUtilsFloatingMethod,
                () -> {
                    logAiBypassOnce();
                    return true;
                },
                "VarUtils.floating"
        );
        hookStaticBooleanGate(
                classLoader,
                anchors.varUtilsClass,
                anchors.varUtilsSupportMethod,
                () -> {
                    ensureSupportedModelVersion(classLoader, anchors);
                    logAiBypassOnce();
                    return true;
                },
                "VarUtils.support"
        );
        hookScsFeatureCheck(classLoader);
    }

    private static void hookStaticBooleanGate(
            ClassLoader classLoader,
            String className,
            String methodName,
            java.util.function.BooleanSupplier onBypass,
            String label
    ) {
        try {
            XposedHelpers.findAndHookMethod(
                    className,
                    classLoader,
                    methodName,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldBypassAiGates() && onBypass.getAsBoolean()) {
                                param.setResult(true);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook " + label + " failed", t);
        }
    }

    private static void hookNonStubFunctionInfo(
            ClassLoader classLoader,
            HealthInDexResolver.Anchors anchors
    ) {
        try {
            XposedHelpers.findAndHookMethod(
                    anchors.featureLoaderClass,
                    classLoader,
                    anchors.featureLoaderFuncInfoMethod,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!shouldBypassAiGates()) {
                                return;
                            }
                            Object result = param.getResult();
                            if (result instanceof String
                                    && ((String) result).toLowerCase(java.util.Locale.ROOT).contains("stub")) {
                                param.setResult(null);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook FeatureLoader.funcInfo failed", t);
        }
    }

    private static void hookScsFeatureCheck(ClassLoader classLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLS_SCS_FEATURE,
                    classLoader,
                    "checkFeature",
                    Context.class,
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldBypassAiGates()) {
                                return;
                            }
                            Object featureArg = param.args != null && param.args.length > 1
                                    ? param.args[1]
                                    : null;
                            if (SCS_FEATURE_SUGGESTION.equals(featureArg)
                                    || SCS_FEATURE_SUGGESTION_ONDEVICE.equals(featureArg)) {
                                logAiBypassOnce();
                                param.setResult(0);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook Feature.checkFeature failed", t);
        }
    }

    private static void hookFeatureSetDevPersistence(ClassLoader classLoader) {
        Class<?> featureCls;
        try {
            featureCls = XposedHelpers.findClass(CLS_FEATURE, classLoader);
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: resolve Feature class failed", t);
            return;
        }
        hookSetDevOverload(featureCls, String.class, "mStringValue",
                (sp, key, defVal) -> sp.getString(key, (String) defVal));
        hookSetDevOverload(featureCls, boolean.class, "mBooleanValue",
                (sp, key, defVal) -> sp.getBoolean(key, Boolean.TRUE.equals(defVal)));
        hookSetDevOverload(featureCls, int.class, "mIntValue",
                (sp, key, defVal) -> sp.getInt(key, defVal instanceof Integer ? (Integer) defVal : 0));
    }

    @FunctionalInterface
    private interface SharedPrefReader {
        Object read(SharedPreferences sp, String key, Object fallback);
    }

    private static void hookSetDevOverload(
            Class<?> featureCls,
            Class<?> valueType,
            String fieldName,
            SharedPrefReader reader
    ) {
        try {
            XposedHelpers.findAndHookMethod(
                    featureCls,
                    "setDev",
                    valueType,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (!(shouldBypassAiGates()
                                    || shouldUnlockSetFeatures()
                                    || shouldEnableDataPlatformDevMode())) {
                                return;
                            }
                            Object featureObj = param.thisObject;
                            if (featureObj == null) {
                                return;
                            }
                            Object keyObj = XposedHelpers.getObjectField(featureObj, "mKey");
                            if (!(keyObj instanceof String) || !isPersistedFeatureKey((String) keyObj)) {
                                return;
                            }
                            Object spObj = XposedHelpers.getStaticObjectField(
                                    featureCls, "sFeatureListSharedPref");
                            if (!(spObj instanceof SharedPreferences)) {
                                return;
                            }
                            Object defVal = param.args != null && param.args.length > 0
                                    ? param.args[0]
                                    : null;
                            Object persisted = reader.read((SharedPreferences) spObj, (String) keyObj, defVal);
                            XposedHelpers.setObjectField(featureObj, fieldName, persisted);
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook Feature.setDev(" + valueType.getSimpleName() + ") failed", t);
        }
    }

    private static boolean isPersistedFeatureKey(String key) {
        return key.startsWith("insight_")
                || key.startsWith("ai_assistant_")
                || "intelligence_insight_test_mode".equals(key)
                || FEATURE_KEY_DEV_MODE.equals(key)
                || FEATURE_KEY_DATA_SDK_DEV_MODE.equals(key);
    }

    private static void hookDeveloperModeValidationBypass(ClassLoader classLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLS_FEATURE_LIST_ACTIVITY,
                    classLoader,
                    "handleDeveloperModeEnable",
                    String.class,
                    android.widget.RadioGroup.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldUnlockSetFeatures() && !shouldEnableDataPlatformDevMode()) {
                                return;
                            }
                            if (param.thisObject == null
                                    || param.args == null
                                    || param.args.length < 2
                                    || !(param.args[0] instanceof String)
                                    || !(param.args[1] instanceof android.widget.RadioGroup)) {
                                return;
                            }
                            String key = (String) param.args[0];
                            android.widget.RadioGroup radioGroup =
                                    (android.widget.RadioGroup) param.args[1];
                            try {
                                Object fm = XposedHelpers.getObjectField(
                                        param.thisObject, "mFeatureManager");
                                if (fm == null) {
                                    return;
                                }
                                if (radioGroup.getChildCount() > 0) {
                                    android.view.View firstChild = radioGroup.getChildAt(0);
                                    if (firstChild != null) {
                                        radioGroup.check(firstChild.getId());
                                    }
                                }
                                XposedHelpers.callMethod(fm, "setStringValue", key, "on");
                                XposedHelpers.callMethod(param.thisObject, "addChangeItem", key);
                                XposedHelpers.callMethod(param.thisObject, "setChangedTag");
                                if (param.thisObject instanceof Context) {
                                    android.widget.Toast.makeText(
                                            (Context) param.thisObject,
                                            "Developer mode enabled.",
                                            android.widget.Toast.LENGTH_SHORT
                                    ).show();
                                }
                                param.setResult(null);
                            } catch (Throwable t) {
                                HookEntry.logE(
                                        "HealthInHook: bypass Developer Key Validation failed", t);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook handleDeveloperModeEnable failed", t);
        }
    }

    private static void hookDataPlatformDeveloperMode(ClassLoader classLoader) {
        try {
            XposedHelpers.findAndHookMethod(
                    CLS_FEATURE_MANAGER,
                    classLoader,
                    "getStringValue",
                    String.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldEnableDataPlatformDevMode()
                                    && param.args != null
                                    && param.args.length >= 1
                                    && FEATURE_KEY_DEV_MODE.equals(param.args[0])) {
                                param.setResult("on");
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook FeatureManager.getStringValue failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    CLS_DATA_CONFIG,
                    classLoader,
                    "updateDeveloperMode",
                    boolean.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (shouldEnableDataPlatformDevMode()
                                    && param.args != null
                                    && param.args.length >= 1) {
                                param.args[0] = Boolean.TRUE;
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook DataConfig.updateDeveloperMode failed", t);
        }

        try {
            XposedHelpers.findAndHookMethod(
                    CLS_DATA_FEATURE,
                    classLoader,
                    "isSupported",
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldEnableDataPlatformDevMode()
                                    || !(param.thisObject instanceof Enum<?>)) {
                                return;
                            }
                            String name = ((Enum<?>) param.thisObject).name();
                            if ("DEVELOPER_MODE".equals(name)) {
                                param.setResult(Boolean.TRUE);
                            } else if ("SDK_POLICY_CONTROL".equals(name)
                                    && isUseProdSdkPolicyServer(classLoader)) {
                                param.setResult(Boolean.FALSE);
                            }
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook DataFeature.isSupported failed", t);
        }
    }

    private static boolean isUseProdSdkPolicyServer(ClassLoader classLoader) {
        try {
            Class<?> dataConfigCls = XposedHelpers.findClass(CLS_DATA_CONFIG, classLoader);
            Object sFeaturesObj = XposedHelpers.getStaticObjectField(dataConfigCls, "sFeatures");
            if (sFeaturesObj instanceof Map<?, ?>) {
                @SuppressWarnings("unchecked")
                Map<Object, Object> features = (Map<Object, Object>) sFeaturesObj;
                for (Map.Entry<Object, Object> entry : features.entrySet()) {
                    if (entry.getKey() instanceof Enum<?>
                            && "USE_PROD_SDK_POLICY_SERVER".equals(
                                    ((Enum<?>) entry.getKey()).name())) {
                        return Boolean.TRUE.equals(entry.getValue());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void applyDataPlatformDevModeState(ClassLoader classLoader, boolean enabled) {
        if (classLoader == null) {
            return;
        }
        try {
            boolean target = enabled;
            if (!target) {
                Object fm = XposedHelpers.callStaticMethod(
                        XposedHelpers.findClass(CLS_FEATURE_MANAGER, classLoader),
                        "getInstance"
                );
                Object val = XposedHelpers.callMethod(
                        fm, "getStringValue", FEATURE_KEY_DEV_MODE);
                target = "on".equals(val);
            }
            Class<?> dataConfigCls = XposedHelpers.findClass(CLS_DATA_CONFIG, classLoader);
            XposedHelpers.callStaticMethod(dataConfigCls, "updateDeveloperMode", target);
            HookEntry.logI("HealthInHook: DataPlatform developer mode -> " + target);
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: applyDataPlatformDevModeState failed", t);
        }
    }

    private static void ensureSupportedModelVersion(
            ClassLoader classLoader,
            HealthInDexResolver.Anchors anchors
    ) {
        try {
            Class<?> loaderCls = XposedHelpers.findClass(anchors.featureLoaderClass, classLoader);
            String fieldName = anchors.featureLoaderVersionField;
            Object current = XposedHelpers.getStaticObjectField(loaderCls, fieldName);
            if (!(current instanceof Double) || ((Double) current) < MIN_SUPPORTED_MODEL_VERSION) {
                Field field = loaderCls.getDeclaredField(fieldName);
                field.setAccessible(true);
                field.set(null, Double.valueOf(MIN_SUPPORTED_MODEL_VERSION));
            }
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: set FeatureLoader version failed", t);
        }
    }

    private static void logAiBypassOnce() {
        if (LOGGED_AI_GATE_BYPASS.compareAndSet(false, true)) {
            HookEntry.logI("HealthInHook: AI admission gates bypassed (cloudAi=true)");
        }
    }

    private static void hookCloudInsightGeneration(
            ClassLoader classLoader,
            HealthInDexResolver.Anchors anchors
    ) {
        Class<?> pairCls;
        Class<?> singletonsCls;
        Class<?> lorjCls;
        try {
            pairCls = XposedHelpers.findClass(CLS_KOTLIN_PAIR, classLoader);
            singletonsCls = XposedHelpers.findClass(CLS_COROUTINE_SINGLETONS, classLoader);
            lorjCls = XposedHelpers.findClass(anchors.insightResultClass, classLoader);
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: resolve coroutine/insight types failed", t);
            return;
        }
        Object coroutineSuspended;
        try {
            coroutineSuspended =
                    XposedHelpers.getStaticObjectField(singletonsCls, "COROUTINE_SUSPENDED");
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: resolve COROUTINE_SUSPENDED failed", t);
            return;
        }
        if (coroutineSuspended == null) {
            return;
        }
        hookInsightManagerGenerate(
                classLoader,
                anchors.fineTuningManagerClass,
                anchors.fineTuningGenerateMethod,
                "FineTuning",
                pairCls,
                lorjCls,
                coroutineSuspended
        );
        hookInsightManagerGenerate(
                classLoader,
                anchors.promptEngineeringManagerClass,
                anchors.promptEngineeringGenerateMethod,
                "PromptEng",
                pairCls,
                lorjCls,
                coroutineSuspended
        );
    }

    private static void hookInsightManagerGenerate(
            ClassLoader classLoader,
            String managerClassName,
            String preferredMethodName,
            String label,
            Class<?> pairCls,
            Class<?> lorjCls,
            Object coroutineSuspended
    ) {
        try {
            Class<?> managerCls = XposedHelpers.findClass(managerClassName, classLoader);
            Method targetMethod = findInsightGenerateMethod(
                    managerCls, preferredMethodName, pairCls);
            if (targetMethod == null) {
                HookEntry.logE("HealthInHook: generate method not found in " + managerClassName, null);
                return;
            }
            HookEntry.hookExactMethod(
                    targetMethod,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            if (!shouldBypassAiGates()) {
                                return;
                            }
                            if (param.args == null || param.args.length < 4) {
                                return;
                            }
                            Context ctx = param.args[0] instanceof Context
                                    ? (Context) param.args[0]
                                    : resolveAppContext();
                            Object refPair = param.args[1];
                            String cardId = param.args[2] instanceof String
                                    ? (String) param.args[2]
                                    : "";
                            Object continuation = param.args[3];
                            if (ctx == null || continuation == null) {
                                return;
                            }
                            param.setResult(coroutineSuspended);
                            CLOUD_EXECUTOR.execute(() -> executeCloudGenerateAsync(
                                    classLoader,
                                    label,
                                    ctx,
                                    refPair,
                                    cardId,
                                    continuation,
                                    pairCls,
                                    lorjCls
                            ));
                        }
                    }
            );
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: hook " + label + " generate failed", t);
        }
    }

    private static Method findInsightGenerateMethod(
            Class<?> managerCls,
            String preferredName,
            Class<?> pairCls
    ) {
        Method fallbackMatch = null;
        for (Method m : managerCls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())) {
                continue;
            }
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length == 4
                    && pts[0] == Context.class
                    && pts[1] == pairCls
                    && pts[2] == String.class
                    && java.io.Serializable.class.isAssignableFrom(m.getReturnType())) {
                if (m.getName().equals(preferredName)) {
                    return m;
                }
                if (fallbackMatch == null) {
                    fallbackMatch = m;
                }
            }
        }
        return fallbackMatch;
    }

    private static void executeCloudGenerateAsync(
            ClassLoader classLoader,
            String label,
            Context ctx,
            Object refPair,
            String cardId,
            Object continuation,
            Class<?> pairCls,
            Class<?> lorjCls
    ) {
        AtomicBoolean resumed = new AtomicBoolean(false);
        try {
            String healthContext = buildHealthContext(classLoader, ctx, cardId, refPair);
            HookEntry.logI("HealthInHook[" + label + "]: generate cardId=" + cardId
                    + ", contextLen=" + healthContext.length());
            if (!healthContext.isEmpty()) {
                Context resolverCtx = ctx.getApplicationContext();
                if (resolverCtx == null) {
                    resolverCtx = ctx;
                }
                int timeoutSec = Math.max(5, Math.min(120, sCloudTimeoutSec));
                Bundle extras = new Bundle();
                extras.putString(KEY_HEALTH_CONTEXT, healthContext);
                extras.putInt(KEY_TIMEOUT_MS, timeoutSec * 1000);
                Bundle res = resolverCtx.getContentResolver().call(
                        CONFIG_URI,
                        CONFIG_METHOD_GENERATE,
                        null,
                        extras
                );
                if (res != null && res.getBoolean(KEY_SUCCESS, false)) {
                    String title = nonNullTrim(res.getString(KEY_TITLE));
                    String body = nonNullTrim(res.getString(KEY_BODY));
                    long latencyMs = res.getLong(KEY_LATENCY_MS, 0L);
                    if (!body.isEmpty()) {
                        Object lorj = newLorj(lorjCls, title, body);
                        Object pair = newKotlinPair(pairCls, Boolean.TRUE, lorj);
                        HookEntry.logI("HealthInHook[" + label + "]: cloud success cardId=" + cardId
                                + ", latency=" + latencyMs + "ms, titleLen=" + title.length()
                                + ", bodyLen=" + body.length());
                        resumeContinuationOnce(continuation, resumed, pair);
                        return;
                    }
                    HookEntry.logI("HealthInHook[" + label + "]: empty cloud body for cardId=" + cardId);
                } else {
                    String err = res != null ? nonNullTrim(res.getString(KEY_ERROR)) : "null_bundle";
                    HookEntry.logI("HealthInHook[" + label + "]: cloud failed cardId=" + cardId
                            + " (" + err + "), fallback to rule");
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook[" + label + "]: cloud generate error for cardId=" + cardId, t);
        } finally {
            if (!resumed.get()) {
                try {
                    Object emptyLorj = newLorj(lorjCls, "", "");
                    Object fallbackPair = newKotlinPair(pairCls, Boolean.FALSE, emptyLorj);
                    resumeContinuationOnce(continuation, resumed, fallbackPair);
                } catch (Throwable t) {
                    HookEntry.logE("HealthInHook[" + label + "]: fallback resume failed", t);
                }
            }
        }
    }

    private static String buildHealthContext(
            ClassLoader classLoader,
            Context ctx,
            String cardId,
            Object refPair
    ) {
        StringBuilder sb = new StringBuilder();
        String lowerCardId = nonNullTrim(cardId).toLowerCase(Locale.US);
        String refTitle = "";
        String refBody = "";
        if (refPair != null) {
            Object first = readPairElement(refPair, true);
            Object second = readPairElement(refPair, false);
            refTitle = first instanceof String ? nonNullTrim((String) first) : "";
            refBody = second instanceof String ? nonNullTrim((String) second) : "";
        }

        HealthInDexResolver.Anchors anchors = sAnchors;
        String suuServiceId = "";
        String suuStatus = "";
        String suuUserData = "";
        String suuAdditionalData = "";
        if (!lowerCardId.isEmpty()) {
            try {
                Class<?> initCls = XposedHelpers.findClass(anchors.promptInitClass, classLoader);
                Object mapObj = XposedHelpers.getStaticObjectField(initCls, anchors.promptInitMapField);
                if (!(mapObj instanceof Map)) {
                    XposedHelpers.callStaticMethod(initCls, anchors.promptInitMethod, ctx);
                    mapObj = XposedHelpers.getStaticObjectField(initCls, anchors.promptInitMapField);
                }
                if (mapObj instanceof Map) {
                    Object ktb = ((Map<?, ?>) mapObj).get(lowerCardId);
                    if (ktb != null) {
                        Class<?> genCls = XposedHelpers.findClass(anchors.promptGeneratorClass, classLoader);
                        Object suu = XposedHelpers.callStaticMethod(
                                genCls, anchors.promptGeneratorMethod, ctx, lowerCardId, ktb);
                        if (suu != null) {
                            String[] sections = readInsightPromptSections(suu);
                            suuServiceId = sections[0];
                            suuStatus = sections[1];
                            suuUserData = sections[2];
                            suuAdditionalData = sections[3];
                        }
                    }
                }
                if (suuUserData.isEmpty() && suuAdditionalData.isEmpty()) {
                    String[] fallback = extractFallbackPromptSections(classLoader, ctx, lowerCardId);
                    if (suuServiceId.isEmpty()) {
                        suuServiceId = fallback[0];
                    }
                    if (suuStatus.isEmpty()) {
                        suuStatus = fallback[1];
                    }
                    if (suuUserData.isEmpty()) {
                        suuUserData = fallback[2];
                    }
                    if (suuAdditionalData.isEmpty()) {
                        suuAdditionalData = fallback[3];
                    }
                }
            } catch (Throwable t) {
                HookEntry.logE("HealthInHook: extract PromptGenerator data failed for " + lowerCardId, t);
            }
        }

        if (!cardId.isEmpty()) {
            sb.append("[Card ID]\n").append(cardId);
            if (!suuServiceId.isEmpty()) {
                sb.append(" (").append(suuServiceId).append(")");
            }
        }
        appendSection(sb, suuStatus);
        appendSection(sb, suuUserData);
        appendSection(sb, suuAdditionalData);
        if (!refTitle.isEmpty() || !refBody.isEmpty()) {
            StringBuilder refSection = new StringBuilder("[Reference message]");
            if (!refTitle.isEmpty()) {
                refSection.append("\ntitle: ").append(refTitle);
            }
            if (!refBody.isEmpty()) {
                refSection.append("\nbody: ").append(refBody);
            }
            appendSection(sb, refSection.toString());
        }
        return sb.toString().trim();
    }

    private static Object readPairElement(Object pair, boolean first) {
        try {
            return XposedHelpers.callMethod(pair, first ? "getFirst" : "getSecond");
        } catch (Throwable ignored) {
        }
        try {
            return XposedHelpers.getObjectField(pair, first ? "a" : "b");
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String[] readInsightPromptSections(Object suu) {
        String[] out = new String[] {"", "", "", ""};
        try {
            Field[] fields = suu.getClass().getDeclaredFields();
            List<String> stringValues = new ArrayList<>();
            for (Field f : fields) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class) {
                    continue;
                }
                f.setAccessible(true);
                String val = nonNullTrimObj(f.get(suu));
                stringValues.add(val);
                if (val.startsWith("tracker.")) {
                    out[0] = val;
                } else if (val.startsWith("[User status]")) {
                    out[1] = val;
                } else if (val.startsWith("[User data]")) {
                    out[2] = val;
                } else if (val.startsWith("[Additional data]")) {
                    out[3] = val;
                }
            }
            if (out[0].isEmpty() && stringValues.size() >= 2) {
                out[0] = stringValues.get(1);
            }
            if (out[1].isEmpty() && stringValues.size() >= 3) {
                out[1] = stringValues.get(2);
            }
            if (out[2].isEmpty() && stringValues.size() >= 4) {
                out[2] = stringValues.get(3);
            }
            if (out[3].isEmpty() && stringValues.size() >= 5) {
                out[3] = stringValues.get(4);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * Fallback vitality metric extraction for rule cards omitted from {@code LlmPromptList.json}
     * (e.g. {@code active_time_82}), querying Samsung Health's {@code VitalityDataHandler} directly.
     */
    private static String[] extractFallbackPromptSections(
            ClassLoader classLoader,
            Context ctx,
            String lowerCardId
    ) {
        String[] result = new String[] {"", "", "", ""};
        HealthInDexResolver.Anchors anchors = sAnchors;
        try {
            Class<?> handlerCls = XposedHelpers.findClass(anchors.vitalityHandlerClass, classLoader);
            Object handler = handlerCls.getConstructor().newInstance();
            String conditionId = extractConditionId(lowerCardId);

            boolean hasCondition = false;
            if (!conditionId.isEmpty()) {
                List<?> condList = findConditionListField(handler);
                hasCondition = condList != null && condList.contains(conditionId);
                try {
                    Object rawStatus = XposedHelpers.callStaticMethod(
                            handlerCls, anchors.vitalityStatusMethod, ctx, -1, conditionId, "");
                    String trimmedStatus = nonNullTrimObj(rawStatus);
                    if (!trimmedStatus.isEmpty()) {
                        result[1] = "[User status]\n" + trimmedStatus;
                    }
                } catch (Throwable ignored) {
                }
            }

            List<List<String>> metricGroups = resolveFallbackMetricKeys(lowerCardId);
            String userText = invokeVitalityDataHandler(
                    handler, anchors.vitalityDataMethod, ctx, metricGroups.get(0), hasCondition);
            if (!userText.isEmpty()) {
                result[2] = "[User data]\n" + userText;
            }
            String additionalText = invokeVitalityDataHandler(
                    handler, anchors.vitalityDataMethod, ctx, metricGroups.get(1), hasCondition);
            if (!additionalText.isEmpty()) {
                result[3] = "[Additional data]\n" + additionalText;
            }
            if (!result[1].isEmpty() || !result[2].isEmpty() || !result[3].isEmpty()) {
                result[0] = "tracker.vitality";
            }
            HookEntry.logI("HealthInHook: fallback metrics cardId=" + lowerCardId
                    + ", condition=" + (conditionId.isEmpty() ? "-" : conditionId)
                    + ", hasCondition=" + hasCondition
                    + ", statusLen=" + result[1].length()
                    + ", userLen=" + result[2].length()
                    + ", addLen=" + result[3].length());
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: extractFallbackPromptSections failed for " + lowerCardId, t);
        }
        return result;
    }

    private static List<?> findConditionListField(Object handler) {
        List<?> fallbackList = null;
        try {
            for (Field f : handler.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || !List.class.isAssignableFrom(f.getType())) {
                    continue;
                }
                f.setAccessible(true);
                Object val = f.get(handler);
                if (val instanceof List<?>) {
                    List<?> list = (List<?>) val;
                    if (!list.isEmpty() && list.get(0) instanceof String
                            && ((String) list.get(0)).startsWith("condition_")) {
                        return list;
                    }
                    fallbackList = list;
                }
            }
        } catch (Throwable ignored) {
        }
        return fallbackList;
    }

    private static String invokeVitalityDataHandler(
            Object handler,
            String methodName,
            Context ctx,
            List<String> keys,
            boolean hasCondition
    ) {
        if (keys == null || keys.isEmpty()) {
            return "";
        }
        try {
            Object sb = XposedHelpers.callMethod(handler, methodName, ctx, keys, hasCondition);
            return sb != null ? nonNullTrim(sb.toString()) : "";
        } catch (Throwable t) {
            HookEntry.logE("HealthInHook: VitalityDataHandler.a failed for keys=" + keys, t);
            return "";
        }
    }

    private static String extractConditionId(String lowerCardId) {
        if (lowerCardId.startsWith("condition_")) {
            return lowerCardId;
        }
        int lastUnderscore = lowerCardId.lastIndexOf('_');
        if (lastUnderscore < 0 || lastUnderscore + 1 >= lowerCardId.length()) {
            return "";
        }
        String suffix = lowerCardId.substring(lastUnderscore + 1);
        for (int i = 0; i < suffix.length(); i++) {
            char c = suffix.charAt(i);
            if (c < '0' || c > '9') {
                return "";
            }
        }
        return "condition_" + suffix;
    }

    private static List<List<String>> resolveFallbackMetricKeys(String lowerCardId) {
        if (lowerCardId.startsWith("active_time") || lowerCardId.startsWith("activity_")) {
            return Arrays.asList(
                    Arrays.asList(
                            "active_time",
                            "avg_active_time",
                            "target_active_time",
                            "grade_previous_day_activity",
                            "grade_activity_consistency"
                    ),
                    Arrays.asList(
                            "energy_score",
                            "grade_energy_score",
                            "exercise_time",
                            "sleep_time",
                            "shr"
                    )
            );
        }
        if (lowerCardId.startsWith("exercise_")) {
            return Arrays.asList(
                    Arrays.asList(
                            "exercise_time",
                            "avg_exercise_time",
                            "target_exercise_time",
                            "active_time"
                    ),
                    Arrays.asList(
                            "energy_score",
                            "grade_energy_score",
                            "sleep_time",
                            "shr",
                            "stress_level"
                    )
            );
        }
        if (lowerCardId.startsWith("sleep_") || lowerCardId.startsWith("behavior_")) {
            return Arrays.asList(
                    Arrays.asList(
                            "sleep_time",
                            "avg_sleep_time",
                            "bedtime",
                            "avg_bedtime",
                            "grade_sleep_time",
                            "grade_sleep_regularity"
                    ),
                    Arrays.asList(
                            "energy_score",
                            "grade_energy_score",
                            "shr",
                            "sleeping_hrv",
                            "stress_level"
                    )
            );
        }
        if (lowerCardId.startsWith("shr_") || lowerCardId.startsWith("shrv_")) {
            return Arrays.asList(
                    Arrays.asList(
                            "shr",
                            "grade_shr",
                            "sleeping_hrv",
                            "grade_shrv_balance",
                            "stress_level"
                    ),
                    Arrays.asList(
                            "energy_score",
                            "grade_energy_score",
                            "sleep_time",
                            "active_time"
                    )
            );
        }
        if (lowerCardId.startsWith("temperature") || lowerCardId.startsWith("spo2")) {
            return Arrays.asList(
                    Arrays.asList(
                            "spo2",
                            "avg_spo2",
                            "sleep_time",
                            "sleeping_hrv"
                    ),
                    Arrays.asList(
                            "energy_score",
                            "grade_energy_score",
                            "shr",
                            "stress_level"
                    )
            );
        }
        return Arrays.asList(
                Arrays.asList(
                        "energy_score",
                        "grade_energy_score",
                        "sleep_time",
                        "active_time"
                ),
                Arrays.asList(
                        "exercise_time",
                        "shr",
                        "sleeping_hrv",
                        "stress_level"
                )
        );
    }

    private static void appendSection(StringBuilder sb, String section) {
        if (section == null || section.isEmpty()) {
            return;
        }
        if (sb.length() > 0) {
            sb.append("\n\n");
        }
        sb.append(section);
    }

    private static Object newLorj(Class<?> lorjCls, String title, String body) throws Exception {
        Constructor<?> ctor = lorjCls.getConstructor(String.class, String.class);
        return ctor.newInstance(title != null ? title : "", body != null ? body : "");
    }

    private static Object newKotlinPair(Class<?> pairCls, Object first, Object second) throws Exception {
        Constructor<?> ctor = pairCls.getConstructor(Object.class, Object.class);
        return ctor.newInstance(first, second);
    }

    private static void resumeContinuationOnce(
            Object continuation,
            AtomicBoolean resumed,
            Object value
    ) {
        if (resumed.compareAndSet(false, true)) {
            XposedHelpers.callMethod(continuation, "resumeWith", value);
        }
    }

    private static String nonNullTrim(String s) {
        return s == null ? "" : s.trim();
    }

    private static String nonNullTrimObj(Object o) {
        return o instanceof String ? ((String) o).trim() : "";
    }

    private static boolean shouldUnlockSetFeatures() {
        ensureConfigFresh();
        return sConfigLoaded && sHealthInEnabled && sUnlockSetFeatures;
    }

    private static boolean shouldEnableDataPlatformDevMode() {
        ensureConfigFresh();
        return sConfigLoaded && sHealthInEnabled && sDataDevMode;
    }

    private static boolean shouldBypassAiGates() {
        ensureConfigFresh();
        return sConfigLoaded && sHealthInEnabled && sCloudAiEnabled;
    }

    private static void ensureConfigFresh() {
        Context ctx = resolveAppContext();
        if (ctx == null) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!sConfigLoaded) {
            boolean retryReady = sLastAttemptElapsedMs == 0L
                    || now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS;
            if (retryReady) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    final Context refreshCtx = ctx;
                    try {
                        CONFIG_EXECUTOR.submit(() -> refreshConfigSync(refreshCtx, false))
                                .get(INIT_SYNC_TIMEOUT_MS, TimeUnit.MILLISECONDS);
                    } catch (Throwable ignored) {
                    }
                } else {
                    refreshConfigSync(ctx, false);
                }
            }
            return;
        }
        boolean ttlExpired = sLastRefreshElapsedMs == 0L
                || now - sLastRefreshElapsedMs >= CONFIG_TTL_MS;
        boolean retryReady = sLastAttemptElapsedMs == 0L
                || now - sLastAttemptElapsedMs >= CONFIG_RETRY_BACKOFF_MS;
        if (ttlExpired && retryReady) {
            sLastAttemptElapsedMs = now;
            final Context refreshCtx = ctx;
            CONFIG_EXECUTOR.execute(() -> refreshConfigSync(refreshCtx, false));
        }
    }

    private static Context resolveAppContext() {
        Context cached = sAppContext;
        if (cached != null) {
            return cached;
        }
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object app = XposedHelpers.callStaticMethod(atCls, "currentApplication");
            if (app instanceof Application) {
                ensureInitialized((Application) app);
                return sAppContext;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static void refreshConfigSync(Context ctx, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force) {
            if (sConfigLoaded
                    && sLastRefreshElapsedMs != 0L
                    && now - sLastRefreshElapsedMs < CONFIG_TTL_MS) {
                return;
            }
            if (!sConfigLoaded
                    && sLastAttemptElapsedMs != 0L
                    && now - sLastAttemptElapsedMs < CONFIG_RETRY_BACKOFF_MS) {
                return;
            }
        }
        boolean shouldSaveCache = false;
        boolean shouldApplyDataDev = false;
        boolean targetDataDevActive = false;
        synchronized (REFRESH_LOCK) {
            now = SystemClock.elapsedRealtime();
            if (!force) {
                if (sConfigLoaded
                        && sLastRefreshElapsedMs != 0L
                        && now - sLastRefreshElapsedMs < CONFIG_TTL_MS) {
                    return;
                }
                if (!sConfigLoaded
                        && sLastAttemptElapsedMs != 0L
                        && now - sLastAttemptElapsedMs < CONFIG_RETRY_BACKOFF_MS) {
                    return;
                }
            }
            sLastAttemptElapsedMs = now;
            try {
                Bundle res = ctx.getContentResolver().call(
                        CONFIG_URI,
                        CONFIG_METHOD_GET,
                        null,
                        null
                );
                if (res == null) {
                    return;
                }
                boolean wasDataDevActive = sConfigLoaded && sHealthInEnabled && sDataDevMode;
                boolean isFirstLiveSync = sLastRefreshElapsedMs == 0L;
                boolean nextEnabled = res.getBoolean(KEY_ENABLED, false);
                boolean nextUnlockSet = res.getBoolean(KEY_UNLOCK_SET_FEATURES, true);
                boolean nextDataDev = res.getBoolean(KEY_DATA_DEV_MODE, false);
                boolean nextCloudAi = res.getBoolean(KEY_CLOUD_AI_ENABLED, false);
                int timeoutSec = res.getInt(KEY_CLOUD_TIMEOUT_SEC, DEFAULT_CLOUD_TIMEOUT_SEC);
                int nextTimeout = Math.max(5, Math.min(120, timeoutSec));

                shouldSaveCache = !sConfigLoaded
                        || sHealthInEnabled != nextEnabled
                        || sUnlockSetFeatures != nextUnlockSet
                        || sDataDevMode != nextDataDev
                        || sCloudAiEnabled != nextCloudAi
                        || sCloudTimeoutSec != nextTimeout;

                sHealthInEnabled = nextEnabled;
                sUnlockSetFeatures = nextUnlockSet;
                sDataDevMode = nextDataDev;
                sCloudAiEnabled = nextCloudAi;
                sCloudTimeoutSec = nextTimeout;
                sConfigLoaded = true;
                sLastRefreshElapsedMs = SystemClock.elapsedRealtime();
                LOGGED_CONFIG_ERROR.set(false);
                targetDataDevActive = sHealthInEnabled && sDataDevMode;
                shouldApplyDataDev = targetDataDevActive != wasDataDevActive
                        || (isFirstLiveSync && targetDataDevActive);
            } catch (Throwable t) {
                if (LOGGED_CONFIG_ERROR.compareAndSet(false, true)) {
                    HookEntry.logE("HealthInHook: refreshConfigSync failed", t);
                }
            }
        }
        if (shouldSaveCache) {
            saveLocalCache(ctx);
        }
        if (shouldApplyDataDev) {
            applyDataPlatformDevModeState(sAppClassLoader, targetDataDevActive);
        }
    }

    private static boolean loadLocalCache(Context ctx) {
        if (ctx == null) {
            return false;
        }
        synchronized (CACHE_IO_LOCK) {
            File cacheFile = new File(ctx.getCacheDir(), CONFIG_CACHE_FILE);
            if (!cacheFile.isFile()) {
                return false;
            }
            Properties props = new Properties();
            try (FileInputStream fis = new FileInputStream(cacheFile)) {
                props.load(fis);
                String enabledVal = props.getProperty(KEY_ENABLED);
                if (enabledVal == null) {
                    return false;
                }
                sHealthInEnabled = Boolean.parseBoolean(enabledVal);
                String unlockVal = props.getProperty(KEY_UNLOCK_SET_FEATURES);
                sUnlockSetFeatures = unlockVal == null || Boolean.parseBoolean(unlockVal);
                sDataDevMode = Boolean.parseBoolean(props.getProperty(KEY_DATA_DEV_MODE));
                sCloudAiEnabled = Boolean.parseBoolean(props.getProperty(KEY_CLOUD_AI_ENABLED));
                String timeoutVal = props.getProperty(KEY_CLOUD_TIMEOUT_SEC);
                int parsedTimeout = DEFAULT_CLOUD_TIMEOUT_SEC;
                if (timeoutVal != null) {
                    try {
                        parsedTimeout = Integer.parseInt(timeoutVal.trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
                sCloudTimeoutSec = Math.max(5, Math.min(120, parsedTimeout));
                sConfigLoaded = true;
                return true;
            } catch (Throwable t) {
                HookEntry.logE("HealthInHook: loadLocalCache failed", t);
                return false;
            }
        }
    }

    private static void saveLocalCache(Context ctx) {
        if (ctx == null) {
            return;
        }
        synchronized (CACHE_IO_LOCK) {
            File cacheDir = ctx.getCacheDir();
            if (cacheDir == null) {
                return;
            }
            File cacheFile = new File(cacheDir, CONFIG_CACHE_FILE);
            File tmp = new File(cacheDir, CONFIG_CACHE_FILE + ".tmp." + Process.myPid());
            Properties props = new Properties();
            props.setProperty(KEY_ENABLED, String.valueOf(sHealthInEnabled));
            props.setProperty(KEY_UNLOCK_SET_FEATURES, String.valueOf(sUnlockSetFeatures));
            props.setProperty(KEY_DATA_DEV_MODE, String.valueOf(sDataDevMode));
            props.setProperty(KEY_CLOUD_AI_ENABLED, String.valueOf(sCloudAiEnabled));
            props.setProperty(KEY_CLOUD_TIMEOUT_SEC, String.valueOf(sCloudTimeoutSec));
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                props.store(fos, "UnlockAI HealthIn config cache");
            } catch (Throwable t) {
                tmp.delete();
                HookEntry.logE("HealthInHook: saveLocalCache failed", t);
                return;
            }
            if (!tmp.renameTo(cacheFile)) {
                tmp.delete();
            }
        }
    }
}
