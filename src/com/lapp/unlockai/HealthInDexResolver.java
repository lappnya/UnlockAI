package com.lapp.unlockai;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Resolves R8-obfuscated Samsung Health classes, methods, and fields dynamically via stable DEX
 * string anchors and Java reflection signatures, with per-APK-build disk caching and safe fallback
 * defaults for {@code v7.1.9.021}.
 */
final class HealthInDexResolver {

    private static final String CACHE_REL_PATH = "cache/unlockai_healthin_anchors.properties";
    private static final String KEY_APK_STAMP = "apk_stamp";

    private static final String TAG_FEATURE_LOADER = "SHEALTH#FeatureLoader";
    private static final String TAG_VAR_UTILS = "SHEALTH#VarUtils";
    private static final String TAG_FINE_TUNING = "SHEALTH#FineTuningManager";
    private static final String TAG_PROMPT_ENG = "SHEALTH#PromptEngineeringManager";
    private static final String TAG_PROMPT_INIT = "SHEALTH#GlobalPromptInit";
    private static final String TAG_PROMPT_GEN = "SHEALTH#PromptGenerator";
    private static final String TAG_VITALITY_HANDLER = "SHEALTH#VitalityDataHandler";

    private static final String ANCHOR_FEATURE_SLC = "3B";
    private static final String ANCHOR_FEATURE_CN = "zh";
    private static final String ANCHOR_FEATURE_FUNC_INFO =
            "com.samsung.android.offline.languagemodel.FUNCTION_INFO";
    private static final String ANCHOR_VAR_FLOATING =
            "SEC_FLOATING_FEATURE_GENAI_SUPPORT_OFFLINE_LANGUAGEMODEL";
    private static final String ANCHOR_VAR_FLOATING_V2 =
            "SEC_FLOATING_FEATURE_GENAI_CONFIG_LLM_VERSION";
    private static final String ANCHOR_VAR_SUPPORT = "You can invoke the feature";
    private static final String ANCHOR_PROMPT_SWITCH = "checking_ai_msg_switch_status";
    private static final String ANCHOR_PROMPT_STATUS = "[User status]\n";
    private static final String ANCHOR_TITLE = "title";
    private static final String ANCHOR_BODY = "body";

    static final class Anchors {
        String featureLoaderClass = "ptb";
        String featureLoaderSlcMethod = "a";
        String featureLoaderCnMethod = "b";
        String featureLoaderFuncInfoMethod = "d";
        String featureLoaderVersionField = "c";

        String varUtilsClass = "s490";
        String varUtilsFloatingMethod = "a";
        String varUtilsSupportMethod = "f";

        String fineTuningManagerClass = "m2c";
        String fineTuningGenerateMethod = "b";

        String promptEngineeringManagerClass = "yuu";
        String promptEngineeringGenerateMethod = "b";

        String insightResultClass = "orj";

        String promptInitClass = "ivu";
        String promptInitMethod = "a";
        String promptInitMapField = "b";

        String promptGeneratorClass = "hvu";
        String promptGeneratorMethod = "g";

        String vitalityHandlerClass = "d0a0";
        String vitalityDataMethod = "a";
        String vitalityStatusMethod = "b";

        boolean cacheHit = false;
        long resolveElapsedMs = 0L;

        Properties toProperties(String apkStamp) {
            Properties p = new Properties();
            p.setProperty(KEY_APK_STAMP, apkStamp);
            p.setProperty("featureLoaderClass", featureLoaderClass);
            p.setProperty("featureLoaderSlcMethod", featureLoaderSlcMethod);
            p.setProperty("featureLoaderCnMethod", featureLoaderCnMethod);
            p.setProperty("featureLoaderFuncInfoMethod", featureLoaderFuncInfoMethod);
            p.setProperty("featureLoaderVersionField", featureLoaderVersionField);
            p.setProperty("varUtilsClass", varUtilsClass);
            p.setProperty("varUtilsFloatingMethod", varUtilsFloatingMethod);
            p.setProperty("varUtilsSupportMethod", varUtilsSupportMethod);
            p.setProperty("fineTuningManagerClass", fineTuningManagerClass);
            p.setProperty("fineTuningGenerateMethod", fineTuningGenerateMethod);
            p.setProperty("promptEngineeringManagerClass", promptEngineeringManagerClass);
            p.setProperty("promptEngineeringGenerateMethod", promptEngineeringGenerateMethod);
            p.setProperty("insightResultClass", insightResultClass);
            p.setProperty("promptInitClass", promptInitClass);
            p.setProperty("promptInitMethod", promptInitMethod);
            p.setProperty("promptInitMapField", promptInitMapField);
            p.setProperty("promptGeneratorClass", promptGeneratorClass);
            p.setProperty("promptGeneratorMethod", promptGeneratorMethod);
            p.setProperty("vitalityHandlerClass", vitalityHandlerClass);
            p.setProperty("vitalityDataMethod", vitalityDataMethod);
            p.setProperty("vitalityStatusMethod", vitalityStatusMethod);
            return p;
        }

        void loadFrom(Properties p) {
            featureLoaderClass = getOr(p, "featureLoaderClass", featureLoaderClass);
            featureLoaderSlcMethod = getOr(p, "featureLoaderSlcMethod", featureLoaderSlcMethod);
            featureLoaderCnMethod = getOr(p, "featureLoaderCnMethod", featureLoaderCnMethod);
            featureLoaderFuncInfoMethod =
                    getOr(p, "featureLoaderFuncInfoMethod", featureLoaderFuncInfoMethod);
            featureLoaderVersionField =
                    getOr(p, "featureLoaderVersionField", featureLoaderVersionField);
            varUtilsClass = getOr(p, "varUtilsClass", varUtilsClass);
            varUtilsFloatingMethod = getOr(p, "varUtilsFloatingMethod", varUtilsFloatingMethod);
            varUtilsSupportMethod = getOr(p, "varUtilsSupportMethod", varUtilsSupportMethod);
            fineTuningManagerClass = getOr(p, "fineTuningManagerClass", fineTuningManagerClass);
            fineTuningGenerateMethod =
                    getOr(p, "fineTuningGenerateMethod", fineTuningGenerateMethod);
            promptEngineeringManagerClass =
                    getOr(p, "promptEngineeringManagerClass", promptEngineeringManagerClass);
            promptEngineeringGenerateMethod =
                    getOr(p, "promptEngineeringGenerateMethod", promptEngineeringGenerateMethod);
            insightResultClass = getOr(p, "insightResultClass", insightResultClass);
            promptInitClass = getOr(p, "promptInitClass", promptInitClass);
            promptInitMethod = getOr(p, "promptInitMethod", promptInitMethod);
            promptInitMapField = getOr(p, "promptInitMapField", promptInitMapField);
            promptGeneratorClass = getOr(p, "promptGeneratorClass", promptGeneratorClass);
            promptGeneratorMethod = getOr(p, "promptGeneratorMethod", promptGeneratorMethod);
            vitalityHandlerClass = getOr(p, "vitalityHandlerClass", vitalityHandlerClass);
            vitalityDataMethod = getOr(p, "vitalityDataMethod", vitalityDataMethod);
            vitalityStatusMethod = getOr(p, "vitalityStatusMethod", vitalityStatusMethod);
        }

        private static String getOr(Properties p, String key, String fallback) {
            String val = p.getProperty(key);
            return (val != null && !val.trim().isEmpty()) ? val.trim() : fallback;
        }

        String summary() {
            return "cacheHit=" + cacheHit
                    + ", elapsed=" + resolveElapsedMs + "ms"
                    + ", featureLoader=" + featureLoaderClass
                    + "{" + featureLoaderSlcMethod + "," + featureLoaderCnMethod
                    + "," + featureLoaderFuncInfoMethod + "," + featureLoaderVersionField + "}"
                    + ", varUtils=" + varUtilsClass
                    + "{" + varUtilsFloatingMethod + "," + varUtilsSupportMethod + "}"
                    + ", fineTuning=" + fineTuningManagerClass + "." + fineTuningGenerateMethod
                    + ", promptEng=" + promptEngineeringManagerClass + "."
                    + promptEngineeringGenerateMethod
                    + ", insightResult=" + insightResultClass
                    + ", promptInit=" + promptInitClass
                    + "{" + promptInitMethod + "," + promptInitMapField + "}"
                    + ", promptGen=" + promptGeneratorClass + "." + promptGeneratorMethod
                    + ", vitality=" + vitalityHandlerClass
                    + "{" + vitalityDataMethod + "," + vitalityStatusMethod + "}";
        }
    }

    private HealthInDexResolver() {
    }

    static Anchors resolve(XC_LoadPackage.LoadPackageParam lpparam) {
        long startMs = System.currentTimeMillis();
        Anchors anchors = new Anchors();
        if (lpparam == null || lpparam.appInfo == null) {
            return anchors;
        }
        ApplicationInfo appInfo = lpparam.appInfo;
        String apkStamp = buildApkStamp(appInfo);
        File cacheFile = resolveCacheFile(appInfo);
        if (cacheFile != null && readCacheIfValid(cacheFile, apkStamp, anchors)) {
            anchors.cacheHit = true;
            anchors.resolveElapsedMs = Math.max(0L, System.currentTimeMillis() - startMs);
            return anchors;
        }

        try {
            List<String> apkPaths = collectApkPaths(appInfo);
            ScanAccumulator acc = new ScanAccumulator();
            for (String path : apkPaths) {
                scanApk(path, acc);
            }
            applyScanResults(acc, lpparam.classLoader, anchors);
            if (cacheFile != null && !apkStamp.isEmpty()) {
                writeCacheQuietly(cacheFile, apkStamp, anchors);
            }
        } catch (Throwable t) {
            HookEntry.logE("HealthInDexResolver: DEX scan failed, using fallback defaults", t);
        }
        anchors.resolveElapsedMs = Math.max(0L, System.currentTimeMillis() - startMs);
        return anchors;
    }

    private static String buildApkStamp(ApplicationInfo appInfo) {
        if (appInfo.sourceDir == null || appInfo.sourceDir.isEmpty()) {
            return "";
        }
        File apk = new File(appInfo.sourceDir);
        return appInfo.sourceDir + "|" + apk.lastModified() + "|" + apk.length();
    }

    private static File resolveCacheFile(ApplicationInfo appInfo) {
        if (appInfo.dataDir == null || appInfo.dataDir.isEmpty()) {
            return null;
        }
        return new File(appInfo.dataDir, CACHE_REL_PATH);
    }

    private static boolean readCacheIfValid(File cacheFile, String apkStamp, Anchors anchors) {
        if (apkStamp.isEmpty() || !cacheFile.isFile()) {
            return false;
        }
        try (FileInputStream fis = new FileInputStream(cacheFile)) {
            Properties p = new Properties();
            p.load(fis);
            if (!apkStamp.equals(p.getProperty(KEY_APK_STAMP))) {
                return false;
            }
            anchors.loadFrom(p);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void writeCacheQuietly(File cacheFile, String apkStamp, Anchors anchors) {
        try {
            File parent = cacheFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            try (FileOutputStream fos = new FileOutputStream(cacheFile)) {
                anchors.toProperties(apkStamp).store(fos, "UnlockAI HealthIn DEX anchor cache");
            }
        } catch (Throwable ignored) {
        }
    }

    private static List<String> collectApkPaths(ApplicationInfo appInfo) {
        List<String> paths = new ArrayList<>();
        if (appInfo.sourceDir != null && !appInfo.sourceDir.isEmpty()) {
            paths.add(appInfo.sourceDir);
        }
        if (appInfo.splitSourceDirs != null) {
            for (String split : appInfo.splitSourceDirs) {
                if (split != null && !split.isEmpty()) {
                    paths.add(split);
                }
            }
        }
        return paths;
    }

    private static final class ScanAccumulator {
        final Map<String, String> slcCandidatesByClass = new HashMap<>();
        String featureLoaderClass;
        String featureLoaderSlcMethod;
        String featureLoaderCnMethod;
        String featureLoaderFuncInfoMethod;

        String varUtilsClass;
        String varUtilsFloatingMethod;
        String varUtilsSupportMethod;

        String fineTuningManagerClass;
        String fineTuningGenerateMethod;

        String promptEngineeringManagerClass;
        String promptEngineeringGenerateMethod;

        String insightResultClass;

        String promptInitClass;
        String promptInitMethod;

        String promptGeneratorClass;
        String promptGeneratorMethod;

        String vitalityHandlerClass;
    }

    private static final String[] WATCHED_STRINGS = {
            TAG_FEATURE_LOADER,
            TAG_VAR_UTILS,
            TAG_FINE_TUNING,
            TAG_PROMPT_ENG,
            TAG_PROMPT_INIT,
            TAG_PROMPT_GEN,
            TAG_VITALITY_HANDLER,
            ANCHOR_FEATURE_SLC,
            ANCHOR_FEATURE_CN,
            ANCHOR_FEATURE_FUNC_INFO,
            ANCHOR_VAR_FLOATING,
            ANCHOR_VAR_FLOATING_V2,
            ANCHOR_VAR_SUPPORT,
            ANCHOR_PROMPT_SWITCH,
            ANCHOR_PROMPT_STATUS,
            ANCHOR_TITLE,
            ANCHOR_BODY
    };

    private static void scanApk(String apkPath, ScanAccumulator acc) {
        try (ZipFile zip = new ZipFile(apkPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name == null || !name.startsWith("classes") || !name.endsWith(".dex")) {
                    continue;
                }
                byte[] dex = readEntryBytes(zip, entry);
                if (dex != null) {
                    scanDexBytes(dex, acc);
                }
            }
        } catch (Throwable t) {
            HookEntry.logE("HealthInDexResolver: scanApk failed for " + apkPath, t);
        }
    }

    private static byte[] readEntryBytes(ZipFile zip, ZipEntry entry) {
        long size = entry.getSize();
        int initialCap = (size > 0 && size <= 32_000_000L) ? (int) size : 65_536;
        try (InputStream is = zip.getInputStream(entry);
             ByteArrayOutputStream out = new ByteArrayOutputStream(initialCap)) {
            byte[] buf = new byte[32_768];
            int n;
            while ((n = is.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void scanDexBytes(byte[] dex, ScanAccumulator acc) {
        if (dex.length < 112) {
            return;
        }
        if (dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n') {
            return;
        }
        int stringIdsSize = readU32(dex, 56);
        int stringIdsOff = readU32(dex, 60);
        int typeIdsSize = readU32(dex, 64);
        int typeIdsOff = readU32(dex, 68);
        int protoIdsSize = readU32(dex, 72);
        int protoIdsOff = readU32(dex, 76);
        int methodIdsSize = readU32(dex, 88);
        int methodIdsOff = readU32(dex, 92);
        int classDefsSize = readU32(dex, 96);
        int classDefsOff = readU32(dex, 100);

        Map<Integer, String> watchedIdxToStr = new HashMap<>();
        for (String target : WATCHED_STRINGS) {
            int idx = binarySearchString(dex, stringIdsSize, stringIdsOff, target);
            if (idx >= 0) {
                watchedIdxToStr.put(idx, target);
            }
        }
        if (watchedIdxToStr.isEmpty()) {
            return;
        }

        boolean hasPrimaryTag = watchedIdxToStr.containsValue(TAG_FEATURE_LOADER)
                || watchedIdxToStr.containsValue(TAG_VAR_UTILS)
                || watchedIdxToStr.containsValue(TAG_FINE_TUNING)
                || watchedIdxToStr.containsValue(TAG_PROMPT_ENG)
                || watchedIdxToStr.containsValue(TAG_PROMPT_INIT)
                || watchedIdxToStr.containsValue(TAG_PROMPT_GEN)
                || watchedIdxToStr.containsValue(TAG_VITALITY_HANDLER);
        boolean canScanPojoOnly = (acc.insightResultClass == null)
                && watchedIdxToStr.containsValue(ANCHOR_TITLE)
                && watchedIdxToStr.containsValue(ANCHOR_BODY);
        if (!hasPrimaryTag && !canScanPojoOnly) {
            return;
        }

        Map<Integer, String> typeCache = new HashMap<>();
        int[] ulebOut = new int[2];

        for (int i = 0; i < classDefsSize; i++) {
            int defOff = classDefsOff + i * 32;
            if (defOff + 32 > dex.length) {
                break;
            }
            int classIdx = readU32(dex, defOff);
            int superclassIdx = readU32(dex, defOff + 8);
            int interfacesOff = readU32(dex, defOff + 12);
            int classDataOff = readU32(dex, defOff + 24);
            if (classDataOff == 0 || classDataOff >= dex.length) {
                continue;
            }

            int pos = classDataOff;
            pos = readUleb128(dex, pos, ulebOut);
            int staticFieldCount = ulebOut[0];
            pos = readUleb128(dex, pos, ulebOut);
            int instanceFieldCount = ulebOut[0];
            pos = readUleb128(dex, pos, ulebOut);
            int directMethodCount = ulebOut[0];
            pos = readUleb128(dex, pos, ulebOut);
            int virtualMethodCount = ulebOut[0];

            boolean isObjectPojoCandidate = (staticFieldCount == 0
                    && instanceFieldCount == 2
                    && interfacesOff == 0
                    && "Ljava/lang/Object;".equals(resolveTypeDescriptor(
                            dex, typeIdsSize, typeIdsOff, stringIdsSize, stringIdsOff,
                            superclassIdx, typeCache)));
            if (!hasPrimaryTag && !isObjectPojoCandidate) {
                continue;
            }

            String classDesc = resolveTypeDescriptor(
                    dex, typeIdsSize, typeIdsOff, stringIdsSize, stringIdsOff, classIdx, typeCache);
            if (classDesc == null) {
                continue;
            }

            for (int f = 0; f < staticFieldCount + instanceFieldCount; f++) {
                pos = readUleb128(dex, pos, ulebOut);
                pos = readUleb128(dex, pos, ulebOut);
            }

            int methodIdx = 0;
            int totalMethods = directMethodCount + virtualMethodCount;
            for (int m = 0; m < totalMethods; m++) {
                if (m == directMethodCount) {
                    methodIdx = 0;
                }
                pos = readUleb128(dex, pos, ulebOut);
                methodIdx += ulebOut[0];
                pos = readUleb128(dex, pos, ulebOut);
                int accessFlags = ulebOut[0];
                pos = readUleb128(dex, pos, ulebOut);
                int codeOff = ulebOut[0];
                if (codeOff == 0 || codeOff + 16 > dex.length) {
                    continue;
                }

                Set<String> foundStrings = collectWatchedStringsInMethod(
                        dex, codeOff, watchedIdxToStr);
                if (foundStrings.isEmpty()) {
                    continue;
                }

                String[] methodSig = resolveMethodNameAndProto(
                        dex,
                        methodIdsSize,
                        methodIdsOff,
                        protoIdsSize,
                        protoIdsOff,
                        typeIdsSize,
                        typeIdsOff,
                        stringIdsSize,
                        stringIdsOff,
                        methodIdx,
                        typeCache
                );
                if (methodSig == null) {
                    continue;
                }
                String methodName = methodSig[0];
                String returnType = methodSig[1];
                String paramsJoined = methodSig[2];
                String className = descriptorToJavaName(classDesc);
                boolean isStatic = (accessFlags & 0x0008) != 0;

                if (isStatic && "()".equals(paramsJoined) && "Z".equals(returnType)) {
                    if (foundStrings.contains(TAG_FEATURE_LOADER)
                            && foundStrings.contains(ANCHOR_FEATURE_CN)) {
                        acc.featureLoaderClass = className;
                        acc.featureLoaderCnMethod = methodName;
                    } else if (foundStrings.contains(ANCHOR_FEATURE_SLC)) {
                        acc.slcCandidatesByClass.put(className, methodName);
                    }
                    if (foundStrings.contains(TAG_VAR_UTILS)
                            && (foundStrings.contains(ANCHOR_VAR_FLOATING)
                                    || foundStrings.contains(ANCHOR_VAR_FLOATING_V2))) {
                        acc.varUtilsClass = className;
                        acc.varUtilsFloatingMethod = methodName;
                    } else if (foundStrings.contains(TAG_VAR_UTILS)
                            && foundStrings.contains(ANCHOR_VAR_SUPPORT)) {
                        acc.varUtilsClass = className;
                        acc.varUtilsSupportMethod = methodName;
                    }
                }

                if (isStatic
                        && "()".equals(paramsJoined)
                        && "Ljava/lang/String;".equals(returnType)
                        && foundStrings.contains(TAG_FEATURE_LOADER)
                        && foundStrings.contains(ANCHOR_FEATURE_FUNC_INFO)) {
                    acc.featureLoaderClass = className;
                    acc.featureLoaderFuncInfoMethod = methodName;
                }

                if ("Ljava/io/Serializable;".equals(returnType)
                        && paramsJoined.startsWith("(Landroid/content/Context;Lkotlin/Pair;Ljava/lang/String;")) {
                    if (foundStrings.contains(TAG_FINE_TUNING)) {
                        acc.fineTuningManagerClass = className;
                        acc.fineTuningGenerateMethod = methodName;
                    } else if (foundStrings.contains(TAG_PROMPT_ENG)) {
                        acc.promptEngineeringManagerClass = className;
                        acc.promptEngineeringGenerateMethod = methodName;
                    }
                }

                if (isStatic
                        && "(Landroid/content/Context;)".equals(paramsJoined)
                        && "V".equals(returnType)
                        && foundStrings.contains(TAG_PROMPT_INIT)) {
                    acc.promptInitClass = className;
                    acc.promptInitMethod = methodName;
                }

                if (isStatic
                        && paramsJoined.startsWith("(Landroid/content/Context;Ljava/lang/String;")
                        && foundStrings.contains(TAG_PROMPT_GEN)
                        && foundStrings.contains(ANCHOR_PROMPT_STATUS)) {
                    acc.promptGeneratorClass = className;
                    acc.promptGeneratorMethod = methodName;
                }

                if (foundStrings.contains(TAG_VITALITY_HANDLER)) {
                    acc.vitalityHandlerClass = className;
                }

                if (isObjectPojoCandidate
                        && "<init>".equals(methodName)
                        && "(Ljava/lang/String;Ljava/lang/String;)".equals(paramsJoined)
                        && "V".equals(returnType)
                        && foundStrings.contains(ANCHOR_TITLE)
                        && foundStrings.contains(ANCHOR_BODY)) {
                    acc.insightResultClass = className;
                }
            }
        }
    }

    private static void applyScanResults(
            ScanAccumulator acc,
            ClassLoader classLoader,
            Anchors anchors
    ) {
        if (acc.featureLoaderClass != null) {
            anchors.featureLoaderClass = acc.featureLoaderClass;
            String slc = acc.slcCandidatesByClass.get(acc.featureLoaderClass);
            if (slc != null) {
                acc.featureLoaderSlcMethod = slc;
            }
        }
        if (acc.featureLoaderCnMethod != null) {
            anchors.featureLoaderCnMethod = acc.featureLoaderCnMethod;
        }
        if (acc.featureLoaderFuncInfoMethod != null) {
            anchors.featureLoaderFuncInfoMethod = acc.featureLoaderFuncInfoMethod;
        }
        if (acc.featureLoaderSlcMethod != null) {
            anchors.featureLoaderSlcMethod = acc.featureLoaderSlcMethod;
        }
        if (acc.varUtilsClass != null) {
            anchors.varUtilsClass = acc.varUtilsClass;
        }
        if (acc.varUtilsFloatingMethod != null) {
            anchors.varUtilsFloatingMethod = acc.varUtilsFloatingMethod;
        }
        if (acc.varUtilsSupportMethod != null) {
            anchors.varUtilsSupportMethod = acc.varUtilsSupportMethod;
        }
        if (acc.fineTuningManagerClass != null) {
            anchors.fineTuningManagerClass = acc.fineTuningManagerClass;
        }
        if (acc.fineTuningGenerateMethod != null) {
            anchors.fineTuningGenerateMethod = acc.fineTuningGenerateMethod;
        }
        if (acc.promptEngineeringManagerClass != null) {
            anchors.promptEngineeringManagerClass = acc.promptEngineeringManagerClass;
        }
        if (acc.promptEngineeringGenerateMethod != null) {
            anchors.promptEngineeringGenerateMethod = acc.promptEngineeringGenerateMethod;
        }
        if (acc.insightResultClass != null) {
            anchors.insightResultClass = acc.insightResultClass;
        }
        if (acc.promptInitClass != null) {
            anchors.promptInitClass = acc.promptInitClass;
        }
        if (acc.promptInitMethod != null) {
            anchors.promptInitMethod = acc.promptInitMethod;
        }
        if (acc.promptGeneratorClass != null) {
            anchors.promptGeneratorClass = acc.promptGeneratorClass;
        }
        if (acc.promptGeneratorMethod != null) {
            anchors.promptGeneratorMethod = acc.promptGeneratorMethod;
        }
        if (acc.vitalityHandlerClass != null) {
            anchors.vitalityHandlerClass = acc.vitalityHandlerClass;
        }

        if (classLoader != null) {
            resolveReflectionMembers(classLoader, acc, anchors);
        }
    }

    private static void resolveReflectionMembers(
            ClassLoader cl,
            ScanAccumulator acc,
            Anchors anchors
    ) {
        try {
            Class<?> flCls = Class.forName(anchors.featureLoaderClass, false, cl);
            for (java.lang.reflect.Field f : flCls.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        && f.getType() == Double.class) {
                    anchors.featureLoaderVersionField = f.getName();
                    break;
                }
            }
            if (acc.featureLoaderSlcMethod == null
                    || anchors.featureLoaderSlcMethod == null
                    || anchors.featureLoaderSlcMethod.isEmpty()) {
                for (java.lang.reflect.Method m : flCls.getDeclaredMethods()) {
                    if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                            && m.getParameterCount() == 0
                            && m.getReturnType() == boolean.class
                            && !m.getName().equals(anchors.featureLoaderCnMethod)) {
                        anchors.featureLoaderSlcMethod = m.getName();
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        try {
            Class<?> initCls = Class.forName(anchors.promptInitClass, false, cl);
            for (java.lang.reflect.Field f : initCls.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(f.getModifiers())
                        && HashMap.class.isAssignableFrom(f.getType())) {
                    anchors.promptInitMapField = f.getName();
                    break;
                }
            }
            if (acc.promptInitMethod == null) {
                for (java.lang.reflect.Method m : initCls.getDeclaredMethods()) {
                    if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                            && m.getParameterCount() == 1
                            && m.getParameterTypes()[0] == Context.class
                            && m.getReturnType() == void.class) {
                        anchors.promptInitMethod = m.getName();
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        if (acc.promptGeneratorMethod == null) {
            try {
                Class<?> genCls = Class.forName(anchors.promptGeneratorClass, false, cl);
                for (java.lang.reflect.Method m : genCls.getDeclaredMethods()) {
                    if (java.lang.reflect.Modifier.isStatic(m.getModifiers())
                            && m.getParameterCount() == 3) {
                        Class<?>[] pts = m.getParameterTypes();
                        if (pts[0] == Context.class && pts[1] == String.class) {
                            anchors.promptGeneratorMethod = m.getName();
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        try {
            Class<?> handlerCls = Class.forName(anchors.vitalityHandlerClass, false, cl);
            for (java.lang.reflect.Method m : handlerCls.getDeclaredMethods()) {
                int mod = m.getModifiers();
                Class<?>[] pts = m.getParameterTypes();
                if (!java.lang.reflect.Modifier.isStatic(mod)
                        && pts.length == 3
                        && pts[0] == Context.class
                        && pts[1] == List.class
                        && pts[2] == boolean.class
                        && m.getReturnType() == StringBuilder.class) {
                    anchors.vitalityDataMethod = m.getName();
                } else if (java.lang.reflect.Modifier.isStatic(mod)
                        && pts.length == 4
                        && pts[0] == Context.class
                        && pts[1] == int.class
                        && pts[2] == String.class
                        && pts[3] == String.class
                        && m.getReturnType() == String.class) {
                    anchors.vitalityStatusMethod = m.getName();
                }
            }
        } catch (Throwable ignored) {
        }

        if (acc.fineTuningGenerateMethod == null) {
            anchors.fineTuningGenerateMethod = resolveInsightMethodName(
                    cl, anchors.fineTuningManagerClass, anchors.fineTuningGenerateMethod);
        }
        if (acc.promptEngineeringGenerateMethod == null) {
            anchors.promptEngineeringGenerateMethod = resolveInsightMethodName(
                    cl, anchors.promptEngineeringManagerClass, anchors.promptEngineeringGenerateMethod);
        }
    }

    private static String resolveInsightMethodName(
            ClassLoader cl,
            String managerClassName,
            String fallbackName
    ) {
        try {
            Class<?> cls = Class.forName(managerClassName, false, cl);
            for (java.lang.reflect.Method m : cls.getDeclaredMethods()) {
                if (java.lang.reflect.Modifier.isStatic(m.getModifiers())) {
                    continue;
                }
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 4
                        && pts[0] == Context.class
                        && "kotlin.Pair".equals(pts[1].getName())
                        && pts[2] == String.class
                        && m.getReturnType() == Serializable.class) {
                    return m.getName();
                }
            }
        } catch (Throwable ignored) {
        }
        return fallbackName;
    }

    private static Set<String> collectWatchedStringsInMethod(
            byte[] dex,
            int codeOff,
            Map<Integer, String> watchedIdxToStr
    ) {
        Set<String> found = new HashSet<>(2);
        int insnsSize = readU32(dex, codeOff + 12);
        int insnsOff = codeOff + 16;
        if (insnsSize <= 0 || insnsOff + insnsSize * 2 > dex.length) {
            return found;
        }
        int pc = 0;
        while (pc < insnsSize) {
            int unit = readU16(dex, insnsOff + pc * 2);
            int op = unit & 0xFF;
            int step;
            if (op == 0x00) {
                if (unit == 0x0100 && pc + 2 <= insnsSize) {
                    int size = readU16(dex, insnsOff + (pc + 1) * 2);
                    step = 4 + size * 2;
                } else if (unit == 0x0200 && pc + 2 <= insnsSize) {
                    int size = readU16(dex, insnsOff + (pc + 1) * 2);
                    step = 2 + size * 4;
                } else if (unit == 0x0300 && pc + 4 <= insnsSize) {
                    int width = readU16(dex, insnsOff + (pc + 1) * 2);
                    int count = readU32(dex, insnsOff + (pc + 2) * 2);
                    step = 4 + ((width * count + 1) / 2);
                } else {
                    step = 1;
                }
            } else if (op == 0x1A && pc + 1 < insnsSize) {
                int strIdx = readU16(dex, insnsOff + (pc + 1) * 2);
                String s = watchedIdxToStr.get(strIdx);
                if (s != null) {
                    found.add(s);
                }
                step = 2;
            } else if (op == 0x1B && pc + 2 < insnsSize) {
                int strIdx = readU32(dex, insnsOff + (pc + 1) * 2);
                String s = watchedIdxToStr.get(strIdx);
                if (s != null) {
                    found.add(s);
                }
                step = 3;
            } else {
                step = dalvikOpWidth(op);
            }
            if (step <= 0) {
                break;
            }
            pc += step;
        }
        return found;
    }

    private static int dalvikOpWidth(int op) {
        if (op == 0x01 || op == 0x04 || op == 0x07) return 1;
        if (op == 0x02 || op == 0x05 || op == 0x08) return 2;
        if (op == 0x03 || op == 0x06 || op == 0x09) return 3;
        if (op >= 0x0A && op <= 0x12) return 1;
        if (op == 0x13 || op == 0x15 || op == 0x16 || op == 0x19 || op == 0x1A || op == 0x1C) {
            return 2;
        }
        if (op == 0x14 || op == 0x17 || op == 0x1B) return 3;
        if (op == 0x18) return 5;
        if (op == 0x1D || op == 0x1E || op == 0x21 || op == 0x27 || op == 0x28) return 1;
        if (op == 0x1F || op == 0x20 || op == 0x22 || op == 0x23 || op == 0x29) return 2;
        if (op == 0x24 || op == 0x25 || op == 0x26 || op == 0x2A || op == 0x2B || op == 0x2C) {
            return 3;
        }
        if (op >= 0x2D && op <= 0x3D) return 2;
        if (op >= 0x44 && op <= 0x6D) return 2;
        if ((op >= 0x6E && op <= 0x72) || (op >= 0x74 && op <= 0x78)) return 3;
        if (op >= 0x90 && op <= 0xAF) return 2;
        if (op >= 0xD0 && op <= 0xE2) return 2;
        if (op == 0xFA || op == 0xFB) return 4;
        if (op == 0xFC || op == 0xFD) return 3;
        if (op == 0xFE || op == 0xFF) return 2;
        return 1;
    }

    private static int binarySearchString(
            byte[] dex,
            int stringIdsSize,
            int stringIdsOff,
            String target
    ) {
        int lo = 0;
        int hi = stringIdsSize - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            String s = readStringById(dex, stringIdsSize, stringIdsOff, mid);
            if (s == null) {
                return -1;
            }
            int cmp = s.compareTo(target);
            if (cmp < 0) {
                lo = mid + 1;
            } else if (cmp > 0) {
                hi = mid - 1;
            } else {
                return mid;
            }
        }
        return -1;
    }

    private static String resolveTypeDescriptor(
            byte[] dex,
            int typeIdsSize,
            int typeIdsOff,
            int stringIdsSize,
            int stringIdsOff,
            int typeIdx,
            Map<Integer, String> cache
    ) {
        String cached = cache.get(typeIdx);
        if (cached != null) {
            return cached;
        }
        if (typeIdx < 0 || typeIdx >= typeIdsSize) {
            return null;
        }
        int strIdx = readU32(dex, typeIdsOff + typeIdx * 4);
        String desc = readStringById(dex, stringIdsSize, stringIdsOff, strIdx);
        if (desc != null) {
            cache.put(typeIdx, desc);
        }
        return desc;
    }

    private static String[] resolveMethodNameAndProto(
            byte[] dex,
            int methodIdsSize,
            int methodIdsOff,
            int protoIdsSize,
            int protoIdsOff,
            int typeIdsSize,
            int typeIdsOff,
            int stringIdsSize,
            int stringIdsOff,
            int methodIdx,
            Map<Integer, String> typeCache
    ) {
        if (methodIdx < 0 || methodIdx >= methodIdsSize) {
            return null;
        }
        int mOff = methodIdsOff + methodIdx * 8;
        int protoIdx = readU16(dex, mOff + 2);
        int nameIdx = readU32(dex, mOff + 4);
        if (protoIdx < 0 || protoIdx >= protoIdsSize) {
            return null;
        }
        String name = readStringById(dex, stringIdsSize, stringIdsOff, nameIdx);
        if (name == null) {
            return null;
        }
        int pOff = protoIdsOff + protoIdx * 12;
        int retTypeIdx = readU32(dex, pOff + 4);
        int paramsOff = readU32(dex, pOff + 8);
        String retType = resolveTypeDescriptor(
                dex, typeIdsSize, typeIdsOff, stringIdsSize, stringIdsOff, retTypeIdx, typeCache);
        if (retType == null) {
            return null;
        }
        StringBuilder params = new StringBuilder("(");
        if (paramsOff > 0 && paramsOff + 4 <= dex.length) {
            int count = readU32(dex, paramsOff);
            for (int i = 0; i < count && paramsOff + 4 + (i + 1) * 2 <= dex.length; i++) {
                int ptIdx = readU16(dex, paramsOff + 4 + i * 2);
                String pt = resolveTypeDescriptor(
                        dex, typeIdsSize, typeIdsOff, stringIdsSize, stringIdsOff, ptIdx, typeCache);
                if (pt != null) {
                    params.append(pt);
                }
            }
        }
        params.append(')');
        return new String[] {name, retType, params.toString()};
    }

    private static String readStringById(
            byte[] dex,
            int stringIdsSize,
            int stringIdsOff,
            int idx
    ) {
        if (idx < 0 || idx >= stringIdsSize) {
            return null;
        }
        int itemOff = stringIdsOff + idx * 4;
        if (itemOff + 4 > dex.length) {
            return null;
        }
        int dataOff = readU32(dex, itemOff);
        if (dataOff < 0 || dataOff >= dex.length) {
            return null;
        }
        int[] uleb = new int[2];
        int p = readUleb128(dex, dataOff, uleb);
        int end = p;
        while (end < dex.length && dex[end] != 0) {
            end++;
        }
        return new String(dex, p, end - p, StandardCharsets.UTF_8);
    }

    private static int readUleb128(byte[] dex, int pos, int[] out) {
        int result = 0;
        int shift = 0;
        while (pos < dex.length) {
            int b = dex[pos++] & 0xFF;
            result |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                break;
            }
            shift += 7;
        }
        out[0] = result;
        return pos;
    }

    private static int readU16(byte[] dex, int off) {
        return (dex[off] & 0xFF) | ((dex[off + 1] & 0xFF) << 8);
    }

    private static int readU32(byte[] dex, int off) {
        return (dex[off] & 0xFF)
                | ((dex[off + 1] & 0xFF) << 8)
                | ((dex[off + 2] & 0xFF) << 16)
                | ((dex[off + 3] & 0xFF) << 24);
    }

    private static String descriptorToJavaName(String desc) {
        if (desc.startsWith("L") && desc.endsWith(";")) {
            return desc.substring(1, desc.length() - 1).replace('/', '.');
        }
        return desc;
    }
}
