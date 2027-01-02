package com.lapp.unlockai;

import android.content.pm.ApplicationInfo;
import android.os.Process;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Resolves R8-obfuscated Photo Editor (com.sec.android.mimage.photoretouching)
 * visible AI watermark drawing method and China-build feature gates dynamically via
 * stable DEX string anchors, call structure and exact static method signatures, with
 * per-APK-build disk caching.
 * Deliberately uses NO blind hardcoded fallback so updates either adapt automatically
 * or skip safely without hijacking unrelated methods.
 */
final class NiceGalleryDexResolver {

    private static final String CACHE_REL_PATH = "cache/unlockai_nicegallery_anchors.properties";
    private static final String CLOUD_CORE_CACHE_REL_PATH =
            "cache/unlockai_cloudcore_anchors.properties";
    private static final String CLOUD_CORE_SCHEMA_VER = "4";
    private static final String ANCHOR_VCC_SERVER_LOG = "Server log:\n";
    private static final String ANCHOR_VCC_SERVER_LATENCY = "scsServerLatency";
    private static final String ANCHOR_VCC_UPLOAD_LATENCY = "dataReceivedElapsedTime";
    private static final String ANCHOR_VCC_LVM_PREF = "lvm_pref";
    private static final String ANCHOR_VCC_ENDPOINT_KEY = "LVM_SCS_ENDPOINT_ADDRESS_KEY";
    private static final String ANCHOR_VCC_TRY_GET_ENDPOINT =
            "Try to get endpoint info from config server # ";
    private static final String ANCHOR_VCC_GET_ENDPOINT =
            "Get endpoint info from config server";
    private static final String ANCHOR_VCC_NEXT_CALLABLE = "Next callable time(ms) is ";
    private static final String ANCHOR_VCC_SET_MCC = "@setMcc, sim operator: ";
    private static final String ANCHOR_VCC_MCC_KEY = "mcc";
    private static final String ANCHOR_VCC_SET_COUNTRY = "@setCountryCode, network countryISO : ";
    private static final String ANCHOR_VCC_COUNTRY_KEY = "network-country-code";
    private static final String ANCHOR_VCC_SSP_APP_ID = "ssp-app-id";
    private static final String ANCHOR_VCC_PACKAGE_NAME = "package-name";
    private static final String ANCHOR_VCC_SIGNING_KEY = "package-signing-key";
    private static final String ANCHOR_VCC_TASK_ID = "taskId";
    private static final String ANCHOR_VCC_OUTPUT_FILES = "outputPfdList";

    static final class CloudCoreAnchors {
        String replyParser = "";
        String requesterMethod = "";
        String fetchEndpointMethod = "";
        String setMccMethod = "";
        String setCountryCodeMethod = "";
        String callerMetaClass = "";
        String callerPkgField = "";
        /** The class that every incoming request is wrapped in. */
        String envelopeClass = "";
        boolean cacheHit = false;

        boolean hasEndpointHooks() {
            return !requesterMethod.isEmpty() && !fetchEndpointMethod.isEmpty();
        }

        boolean hasReplyParser() {
            return !replyParser.isEmpty();
        }

        boolean hasCallerPkgField() {
            return !callerMetaClass.isEmpty() && !callerPkgField.isEmpty();
        }

        boolean allFound() {
            return hasReplyParser()
                    && hasEndpointHooks()
                    && !setMccMethod.isEmpty()
                    && !setCountryCodeMethod.isEmpty()
                    && !envelopeClass.isEmpty()
                    && hasCallerPkgField();
        }

        Properties toProperties(String apkStamp) {
            Properties p = new Properties();
            p.setProperty(KEY_SCHEMA_VER, CLOUD_CORE_SCHEMA_VER);
            p.setProperty(KEY_APK_STAMP, apkStamp);
            p.setProperty("replyParser", replyParser);
            p.setProperty("requesterMethod", requesterMethod);
            p.setProperty("fetchEndpointMethod", fetchEndpointMethod);
            p.setProperty("setMccMethod", setMccMethod);
            p.setProperty("setCountryCodeMethod", setCountryCodeMethod);
            p.setProperty("envelopeClass", envelopeClass);
            p.setProperty("callerMetaClass", callerMetaClass);
            p.setProperty("callerPkgField", callerPkgField);
            return p;
        }

        void loadFrom(Properties p) {
            replyParser = Anchors.getOrEmpty(p, "replyParser");
            requesterMethod = Anchors.getOrEmpty(p, "requesterMethod");
            fetchEndpointMethod = Anchors.getOrEmpty(p, "fetchEndpointMethod");
            setMccMethod = Anchors.getOrEmpty(p, "setMccMethod");
            setCountryCodeMethod = Anchors.getOrEmpty(p, "setCountryCodeMethod");
            envelopeClass = Anchors.getOrEmpty(p, "envelopeClass");
            callerMetaClass = Anchors.getOrEmpty(p, "callerMetaClass");
            callerPkgField = Anchors.getOrEmpty(p, "callerPkgField");
        }

        String summary() {
            String callerPkg = hasCallerPkgField()
                    ? callerMetaClass + "." + callerPkgField
                    : "<missing>";
            return "cacheHit=" + cacheHit
                    + ", requester=" + orMissing(requesterMethod)
                    + ", fetchEndpoint=" + orMissing(fetchEndpointMethod)
                    + ", setMcc=" + orMissing(setMccMethod)
                    + ", setCountryCode=" + orMissing(setCountryCodeMethod)
                    + ", envelope=" + orMissing(envelopeClass)
                    + ", replyParser=" + orMissing(replyParser)
                    + ", callerPkg=" + callerPkg;
        }

        private static String orMissing(String value) {
            return value.isEmpty() ? "<missing>" : value;
        }
    }
    private static final String KEY_APK_STAMP = "apk_stamp";
    private static final String KEY_SCHEMA_VER = "schema_ver";
    private static final String SCHEMA_VER = "4";

    private static final String ANCHOR_GET_WATERMARK_BITMAP =
            "getWatermarkBitmap : requiredSize = ";
    private static final String ANCHOR_SAVE_WATERMARK =
            "saveWatermark : canvas shortAxis = ";

    /** Build.PRODUCT suffixes checked together only by the "is China build" gate. */
    private static final String[] CHINA_PRODUCT_SUFFIXES = {"zc", "zm", "zcx", "zcw", "ctcx"};
    private static final String ANCHOR_PORTRAIT_GENERATOR = "runGenStyleStudio type : ";
    private static final String ANCHOR_CHINA_PORTRAIT_ID = "chn_mt_hsch";
    private static final String ANCHOR_GLOBAL_PORTRAIT_MENU = "k_pop_star";
    private static final String ANCHOR_CHINA_PORTRAIT_MENU = "modern_cartoon";
    private static final String SPEC_SEPARATOR = "|";
    /** ART inlines up to 32 code units by default. The margin allows for vendor tuning. */
    private static final int MAX_INLINE_UNITS = 64;

    static final class Anchors {
        String visibleWatermarkClass = "";
        String visibleWatermarkMethod = "";

        /** Class holding the ()Z feature gates, and the gate names inside it. */
        String gateClass = "";
        String isChinaMethod = "";
        String isNotChinaMethod = "";
        String sketchMethod = "";
        /** Method specs in the form class#name(params)return. */
        String portraitGenerator = "";
        String portraitMenu = "";
        String portraitIdAssigner = "";
        /** Fills the menu of either edition, which depends on a value in its object. */
        String portraitMenuFiller = "";
        List<String> isChinaCallers = Collections.emptyList();
        List<String> isNotChinaCallers = Collections.emptyList();
        /** Every method that may have a hooked gate inlined into its compiled code. */
        List<String> deoptimizeTargets = Collections.emptyList();
        /** Why each feature was rejected. Empty when it resolved. */
        String creativeProblem = "";
        String styleProblem = "";
        String chinaPortraitProblem = "";

        boolean cacheHit = false;
        long resolveElapsedMs = 0L;

        boolean hasVisibleWatermark() {
            return !visibleWatermarkClass.isEmpty() && !visibleWatermarkMethod.isEmpty();
        }

        private boolean hasCommonGates() {
            return !gateClass.isEmpty()
                    && !isChinaMethod.isEmpty()
                    && !isNotChinaMethod.isEmpty()
                    && isNotChinaCallers.contains(portraitGenerator);
        }

        /** Sketch input and regeneration. */
        boolean hasCreativeGates() {
            return hasCommonGates() && !sketchMethod.isEmpty();
        }

        /** Global portrait, photo and pet styles. */
        boolean hasStyleGates() {
            return hasCommonGates()
                    && !portraitIdAssigner.isEmpty()
                    && isChinaCallers.contains(portraitMenu);
        }

        /** Portrait styles from China at the end of the global menu. */
        boolean hasChinaPortraits() {
            return hasStyleGates() && !portraitMenuFiller.isEmpty();
        }

        Properties toProperties(String apkStamp) {
            Properties p = new Properties();
            p.setProperty(KEY_SCHEMA_VER, SCHEMA_VER);
            p.setProperty(KEY_APK_STAMP, apkStamp);
            p.setProperty("visibleWatermarkClass", visibleWatermarkClass);
            p.setProperty("visibleWatermarkMethod", visibleWatermarkMethod);
            p.setProperty("gateClass", gateClass);
            p.setProperty("isChinaMethod", isChinaMethod);
            p.setProperty("isNotChinaMethod", isNotChinaMethod);
            p.setProperty("sketchMethod", sketchMethod);
            p.setProperty("portraitGenerator", portraitGenerator);
            p.setProperty("portraitMenu", portraitMenu);
            p.setProperty("portraitIdAssigner", portraitIdAssigner);
            p.setProperty("portraitMenuFiller", portraitMenuFiller);
            p.setProperty("isChinaCallers", String.join(SPEC_SEPARATOR, isChinaCallers));
            p.setProperty("isNotChinaCallers", String.join(SPEC_SEPARATOR, isNotChinaCallers));
            p.setProperty("deoptimizeTargets", String.join(SPEC_SEPARATOR, deoptimizeTargets));
            p.setProperty("creativeProblem", creativeProblem);
            p.setProperty("styleProblem", styleProblem);
            p.setProperty("chinaPortraitProblem", chinaPortraitProblem);
            return p;
        }

        void loadFrom(Properties p) {
            visibleWatermarkClass = getOrEmpty(p, "visibleWatermarkClass");
            visibleWatermarkMethod = getOrEmpty(p, "visibleWatermarkMethod");
            gateClass = getOrEmpty(p, "gateClass");
            isChinaMethod = getOrEmpty(p, "isChinaMethod");
            isNotChinaMethod = getOrEmpty(p, "isNotChinaMethod");
            sketchMethod = getOrEmpty(p, "sketchMethod");
            portraitGenerator = getOrEmpty(p, "portraitGenerator");
            portraitMenu = getOrEmpty(p, "portraitMenu");
            portraitIdAssigner = getOrEmpty(p, "portraitIdAssigner");
            portraitMenuFiller = getOrEmpty(p, "portraitMenuFiller");
            isChinaCallers = splitSpecs(getOrEmpty(p, "isChinaCallers"));
            isNotChinaCallers = splitSpecs(getOrEmpty(p, "isNotChinaCallers"));
            deoptimizeTargets = splitSpecs(getOrEmpty(p, "deoptimizeTargets"));
            creativeProblem = getOrEmpty(p, "creativeProblem");
            styleProblem = getOrEmpty(p, "styleProblem");
            chinaPortraitProblem = getOrEmpty(p, "chinaPortraitProblem");
        }

        private static List<String> splitSpecs(String joined) {
            List<String> specs = new ArrayList<>();
            for (String spec : joined.split(Pattern.quote(SPEC_SEPARATOR))) {
                if (!spec.isEmpty()) {
                    specs.add(spec);
                }
            }
            return specs;
        }

        private static String getOrEmpty(Properties p, String key) {
            String val = p.getProperty(key);
            return val != null ? val.trim() : "";
        }

        String summary() {
            String wmDesc = hasVisibleWatermark()
                    ? (visibleWatermarkClass + "." + visibleWatermarkMethod)
                    : "<missing>";
            String gateDesc = hasCommonGates()
                    ? (gateClass + "[isChina=" + isChinaMethod
                            + ", isNotChina=" + isNotChinaMethod
                            + ", sketch=" + sketchMethod
                            + "], callers=" + isChinaCallers.size()
                            + "/" + isNotChinaCallers.size()
                            + "/" + deoptimizeTargets.size())
                    : "<missing>";
            return "cacheHit=" + cacheHit
                    + ", elapsed=" + resolveElapsedMs + "ms"
                    + ", visibleWatermark=" + wmDesc
                    + ", gates=" + gateDesc
                    + ", creative=" + (hasCreativeGates() ? "ok" : "<" + creativeProblem + ">")
                    + ", styles=" + (hasStyleGates()
                            ? "ok[" + callerKey(portraitGenerator)
                                    + ", " + callerKey(portraitMenu)
                                    + ", " + callerKey(portraitIdAssigner) + "]"
                            : "<" + styleProblem + ">")
                    + ", chinaPortraits=" + (hasChinaPortraits()
                            ? callerKey(portraitMenuFiller)
                            : "<" + chinaPortraitProblem + ">");
        }
    }

    private static final class ScanAccumulator {
        String visibleWatermarkClass;
        String visibleWatermarkMethod;
    }

    private NiceGalleryDexResolver() {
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
            List<DexTables> dexes = readDexes(apkPaths);
            ScanAccumulator acc = new ScanAccumulator();
            for (DexTables t : dexes) {
                scanVisibleWatermark(t, acc);
                if (acc.visibleWatermarkClass != null && acc.visibleWatermarkMethod != null) {
                    break;
                }
            }
            if (acc.visibleWatermarkClass != null && acc.visibleWatermarkMethod != null) {
                anchors.visibleWatermarkClass = acc.visibleWatermarkClass;
                anchors.visibleWatermarkMethod = acc.visibleWatermarkMethod;
            }
            resolveGates(dexes, anchors);
            if (cacheFile != null
                    && !apkStamp.isEmpty()
                    && (anchors.hasVisibleWatermark()
                            || anchors.hasCreativeGates()
                            || anchors.hasStyleGates())) {
                writeCacheQuietly(cacheFile, apkStamp, anchors);
            }
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryDexResolver: DEX scan failed, skipping obfuscated hooks", t);
        }
        anchors.resolveElapsedMs = Math.max(0L, System.currentTimeMillis() - startMs);
        return anchors;
    }

    static CloudCoreAnchors resolveCloudCoreAnchors(XC_LoadPackage.LoadPackageParam lpparam) {
        CloudCoreAnchors out = new CloudCoreAnchors();
        if (lpparam == null || lpparam.appInfo == null) {
            return out;
        }
        ApplicationInfo appInfo = lpparam.appInfo;
        String apkStamp = buildApkStamp(appInfo);
        File cacheFile = appInfo.dataDir == null || appInfo.dataDir.isEmpty()
                ? null
                : new File(appInfo.dataDir, CLOUD_CORE_CACHE_REL_PATH);
        if (cacheFile != null && !apkStamp.isEmpty() && cacheFile.isFile()) {
            try (FileInputStream fis = new FileInputStream(cacheFile)) {
                Properties p = new Properties();
                p.load(fis);
                if (CLOUD_CORE_SCHEMA_VER.equals(p.getProperty(KEY_SCHEMA_VER))
                        && apkStamp.equals(p.getProperty(KEY_APK_STAMP))) {
                    out.loadFrom(p);
                    if (out.hasEndpointHooks() || out.hasReplyParser()) {
                        out.cacheHit = true;
                        return out;
                    }
                }
            } catch (Throwable ignored) {
                // Fall through to fresh scan.
            }
        }
        if (appInfo.sourceDir == null || appInfo.sourceDir.isEmpty()) {
            return out;
        }
        try (ZipFile zip = new ZipFile(appInfo.sourceDir)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements() && !out.allFound()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                if (name == null || !name.startsWith("classes") || !name.endsWith(".dex")) {
                    continue;
                }
                byte[] dex = readEntryBytes(zip, entry);
                if (dex == null) {
                    continue;
                }
                DexTables t = new DexTables(dex);
                int idxServerLog = out.replyParser.isEmpty() ? t.findString(ANCHOR_VCC_SERVER_LOG) : -1;
                int idxServerLatency = out.replyParser.isEmpty() ? t.findString(ANCHOR_VCC_SERVER_LATENCY) : -1;
                int idxUploadLatency = out.replyParser.isEmpty() ? t.findString(ANCHOR_VCC_UPLOAD_LATENCY) : -1;
                int idxLvmPref = out.requesterMethod.isEmpty() ? t.findString(ANCHOR_VCC_LVM_PREF) : -1;
                int idxEndpointKey = out.requesterMethod.isEmpty() ? t.findString(ANCHOR_VCC_ENDPOINT_KEY) : -1;
                int idxTryGet = out.requesterMethod.isEmpty() ? t.findString(ANCHOR_VCC_TRY_GET_ENDPOINT) : -1;
                int idxGetEndpoint = out.fetchEndpointMethod.isEmpty() ? t.findString(ANCHOR_VCC_GET_ENDPOINT) : -1;
                int idxNextCallable = out.fetchEndpointMethod.isEmpty() ? t.findString(ANCHOR_VCC_NEXT_CALLABLE) : -1;
                int idxSetMcc = out.setMccMethod.isEmpty() ? t.findString(ANCHOR_VCC_SET_MCC) : -1;
                int idxMccKey = out.setMccMethod.isEmpty() ? t.findString(ANCHOR_VCC_MCC_KEY) : -1;
                int idxSetCountry = out.setCountryCodeMethod.isEmpty() ? t.findString(ANCHOR_VCC_SET_COUNTRY) : -1;
                int idxCountryKey = out.setCountryCodeMethod.isEmpty() ? t.findString(ANCHOR_VCC_COUNTRY_KEY) : -1;
                int idxSspAppId = !out.hasCallerPkgField() ? t.findString(ANCHOR_VCC_SSP_APP_ID) : -1;
                int idxPkgName = !out.hasCallerPkgField() ? t.findString(ANCHOR_VCC_PACKAGE_NAME) : -1;
                int idxSigningKey = !out.hasCallerPkgField() ? t.findString(ANCHOR_VCC_SIGNING_KEY) : -1;
                int idxTaskId = out.envelopeClass.isEmpty() ? t.findString(ANCHOR_VCC_TASK_ID) : -1;
                int idxOutputFiles = out.envelopeClass.isEmpty() ? t.findString(ANCHOR_VCC_OUTPUT_FILES) : -1;

                boolean lookReply = idxServerLog >= 0 && idxServerLatency >= 0 && idxUploadLatency >= 0;
                boolean lookRequester = idxLvmPref >= 0 && idxEndpointKey >= 0 && idxTryGet >= 0;
                boolean lookFetch = idxGetEndpoint >= 0 && idxNextCallable >= 0;
                boolean lookMcc = idxSetMcc >= 0 && idxMccKey >= 0;
                boolean lookCountry = idxSetCountry >= 0 && idxCountryKey >= 0;
                boolean lookCallerPkg = idxSspAppId >= 0 && idxPkgName >= 0 && idxSigningKey >= 0;
                boolean lookEnvelope = idxTaskId >= 0 && idxOutputFiles >= 0;
                if (!lookReply && !lookRequester && !lookFetch && !lookMcc && !lookCountry
                        && !lookCallerPkg && !lookEnvelope) {
                    continue;
                }

                Set<Integer> strings = new HashSet<>();
                forEachMethod(t, null, (classDesc, methodIdx, isStatic, codeOff) -> {
                    if (out.allFound()) {
                        return;
                    }
                    String[] sig = t.signature(methodIdx);
                    if (sig == null) {
                        return;
                    }
                    boolean wantReply = lookReply
                            && out.replyParser.isEmpty()
                            && !isStatic
                            && "(Ljava/lang/Object;)".equals(sig[2])
                            && "Ljava/lang/Object;".equals(sig[1]);
                    boolean wantRequester = lookRequester
                            && out.requesterMethod.isEmpty()
                            && !isStatic
                            && sig[2].startsWith("(Landroid/content/Context;")
                            && "Ljava/lang/Object;".equals(sig[1])
                            && countParams(sig[2]) == 3;
                    boolean wantFetch = lookFetch
                            && out.fetchEndpointMethod.isEmpty()
                            && !isStatic
                            && sig[2].startsWith("(Landroid/content/Context;")
                            && !"V".equals(sig[1])
                            && countParams(sig[2]) == 2;
                    boolean wantMcc = lookMcc
                            && out.setMccMethod.isEmpty()
                            && isStatic
                            && "(Landroid/content/Context;Ljava/util/Map;)".equals(sig[2])
                            && "Ljava/util/Map;".equals(sig[1]);
                    boolean wantCountry = lookCountry
                            && out.setCountryCodeMethod.isEmpty()
                            && isStatic
                            && "(Landroid/content/Context;Ljava/util/Map;)".equals(sig[2])
                            && "Ljava/util/Map;".equals(sig[1]);
                    boolean wantCallerPkg = lookCallerPkg && !out.hasCallerPkgField();
                    boolean wantEnvelope = lookEnvelope
                            && out.envelopeClass.isEmpty()
                            && "<init>".equals(sig[0])
                            && "(Landroid/os/Bundle;)".equals(sig[2]);
                    if (!wantReply && !wantRequester && !wantFetch && !wantMcc && !wantCountry
                            && !wantCallerPkg && !wantEnvelope) {
                        return;
                    }
                    strings.clear();
                    readBody(t.dex, codeOff, strings, null, null);
                    String spec = descriptorToJavaName(classDesc) + "#" + sig[0];
                    if (wantReply
                            && strings.contains(idxServerLog)
                            && strings.contains(idxServerLatency)
                            && strings.contains(idxUploadLatency)) {
                        out.replyParser = spec;
                    }
                    if (wantRequester
                            && strings.contains(idxLvmPref)
                            && strings.contains(idxEndpointKey)
                            && strings.contains(idxTryGet)) {
                        out.requesterMethod = spec;
                    }
                    if (wantFetch
                            && strings.contains(idxGetEndpoint)
                            && strings.contains(idxNextCallable)) {
                        out.fetchEndpointMethod = spec;
                    }
                    if (wantMcc
                            && strings.contains(idxSetMcc)
                            && strings.contains(idxMccKey)) {
                        out.setMccMethod = spec;
                    }
                    if (wantCountry
                            && strings.contains(idxSetCountry)
                            && strings.contains(idxCountryKey)) {
                        out.setCountryCodeMethod = spec;
                    }
                    if (wantCallerPkg
                            && strings.contains(idxSspAppId)
                            && strings.contains(idxPkgName)
                            && strings.contains(idxSigningKey)) {
                        findCallerPkgField(t, codeOff, idxPkgName, out);
                    }
                    if (wantEnvelope
                            && strings.contains(idxTaskId)
                            && strings.contains(idxOutputFiles)) {
                        out.envelopeClass = descriptorToJavaName(classDesc);
                    }
                });
            }
        } catch (Throwable t) {
            HookEntry.logE(
                    "NiceGalleryDexResolver: VisualCloudCore anchor scan failed", t);
            return out;
        }
        if (cacheFile != null && !apkStamp.isEmpty()
                && (out.hasEndpointHooks() || out.hasReplyParser())) {
            writeCloudCoreCacheAtomic(cacheFile, apkStamp, out);
        }
        return out;
    }

    private static void findCallerPkgField(
            DexTables t, int codeOff, int idxPkgName, CloudCoreAnchors out) {
        byte[] dex = t.dex;
        int size = readU32(dex, codeOff + 12);
        int base = codeOff + 16;
        int pc = 0;
        int pkgKeyReg = -1;
        boolean awaitingGetStringResult = false;
        int pkgValReg = -1;
        while (pc < size) {
            int unit = readU16(dex, base + pc * 2);
            int op = unit & 0xFF;
            if (unit == 0x0100) {
                pc += 4 + readU16(dex, base + (pc + 1) * 2) * 2;
                continue;
            }
            if (unit == 0x0200) {
                pc += 2 + readU16(dex, base + (pc + 1) * 2) * 4;
                continue;
            }
            if (unit == 0x0300) {
                int width = readU16(dex, base + (pc + 1) * 2);
                int count = readU32(dex, base + (pc + 2) * 2);
                pc += 4 + (width * count + 1) / 2;
                continue;
            }
            if (op == 0x1A || op == 0x1B) {
                int reg = (unit >> 8) & 0xFF;
                int strIdx = op == 0x1A
                        ? readU16(dex, base + (pc + 1) * 2)
                        : readU32(dex, base + (pc + 1) * 2);
                if (strIdx == idxPkgName) {
                    pkgKeyReg = reg;
                    awaitingGetStringResult = false;
                } else {
                    if (reg == pkgKeyReg) {
                        pkgKeyReg = -1;
                        awaitingGetStringResult = false;
                    }
                    if (reg == pkgValReg) {
                        pkgValReg = -1;
                    }
                }
            } else if ((op >= 0x6E && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
                if (pkgKeyReg >= 0 && !awaitingGetStringResult) {
                    String[] sig = t.signature(readU16(dex, base + (pc + 1) * 2));
                    if (sig != null
                            && "getString".equals(sig[0])
                            && "Ljava/lang/String;".equals(sig[1])) {
                        awaitingGetStringResult = true;
                        pkgKeyReg = -1;
                    }
                }
            } else if (op == 0x0C) {
                int reg = (unit >> 8) & 0xFF;
                if (awaitingGetStringResult) {
                    pkgValReg = reg;
                    awaitingGetStringResult = false;
                } else if (reg == pkgValReg) {
                    pkgValReg = -1;
                }
                if (reg == pkgKeyReg) {
                    pkgKeyReg = -1;
                }
            } else if (op == 0x5B && pkgValReg >= 0) {
                int srcReg = (unit >> 8) & 0x0F;
                if (srcReg == pkgValReg) {
                    String[] f = t.field(readU16(dex, base + (pc + 1) * 2));
                    if (f != null
                            && "Ljava/lang/String;".equals(f[2])
                            && !f[0].startsWith("Landroid/")) {
                        out.callerMetaClass = descriptorToJavaName(f[0]);
                        out.callerPkgField = f[1];
                        return;
                    }
                }
            } else if ((op >= 0x52 && op <= 0x58) || (op >= 0x60 && op <= 0x66)) {
                int dstReg = (unit >> 8) & 0x0F;
                if (dstReg == pkgValReg) {
                    pkgValReg = -1;
                }
                if (dstReg == pkgKeyReg) {
                    pkgKeyReg = -1;
                }
            }
            pc += dalvikOpWidth(op);
        }
    }

    private static int countParams(String paramsDesc) {
        int count = 0;
        int i = 1;
        while (i < paramsDesc.length() && paramsDesc.charAt(i) != ')') {
            char c = paramsDesc.charAt(i);
            if (c == 'L') {
                int semi = paramsDesc.indexOf(';', i);
                if (semi < 0) {
                    break;
                }
                i = semi + 1;
                count++;
            } else if (c == '[') {
                i++;
            } else {
                i++;
                count++;
            }
        }
        return count;
    }

    private static void writeCloudCoreCacheAtomic(
            File cacheFile,
            String apkStamp,
            CloudCoreAnchors anchors
    ) {
        try {
            File parent = cacheFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            File tmp = new File(parent, cacheFile.getName() + ".tmp." + Process.myPid());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                anchors.toProperties(apkStamp)
                        .store(fos, "UnlockAI VisualCloudCore DEX anchor cache");
            }
            if (!tmp.renameTo(cacheFile)) {
                tmp.delete();
            }
        } catch (Throwable ignored) {
        }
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
            if (!SCHEMA_VER.equals(p.getProperty(KEY_SCHEMA_VER))
                    || !apkStamp.equals(p.getProperty(KEY_APK_STAMP))) {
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
            File tmp = new File(parent, cacheFile.getName() + ".tmp." + Process.myPid());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                anchors.toProperties(apkStamp).store(fos, "UnlockAI NiceGallery DEX anchor cache");
            }
            if (!tmp.renameTo(cacheFile)) {
                tmp.delete();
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

    private static byte[] readEntryBytes(ZipFile zip, ZipEntry entry)
            throws java.io.IOException {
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
        }
    }

    private static void scanVisibleWatermark(DexTables t, ScanAccumulator acc) {
        int idxGetWm = t.findString(ANCHOR_GET_WATERMARK_BITMAP);
        int idxSaveWm = t.findString(ANCHOR_SAVE_WATERMARK);
        if (idxGetWm < 0 || idxSaveWm < 0) {
            return;
        }
        Set<Integer> strings = new HashSet<>();
        forEachMethod(t, null, (classDesc, methodIdx, isStatic, codeOff) -> {
            if (acc.visibleWatermarkClass != null || !isStatic) {
                return;
            }
            String[] sig = t.signature(methodIdx);
            if (sig == null
                    || !"(Landroid/graphics/Canvas;Landroid/content/Context;)".equals(sig[2])
                    || !"V".equals(sig[1])) {
                return;
            }
            strings.clear();
            readBody(t.dex, codeOff, strings, null, null);
            if (strings.contains(idxGetWm) && strings.contains(idxSaveWm)) {
                acc.visibleWatermarkClass = descriptorToJavaName(classDesc);
                acc.visibleWatermarkMethod = sig[0];
            }
        });
    }

    /** Strips the parameters and return type from a method spec. */
    static String callerKey(String spec) {
        int open = spec.indexOf('(');
        return open < 0 ? spec : spec.substring(0, open);
    }

    /**
     * Resolves the feature gates. The first pass finds the gate class from the China product
     * suffixes, then classifies its short ()Z methods by call structure. Later passes collect
     * the callers, which the hook deoptimizes because these gates are easily inlined.
     */
    static void resolveGates(List<DexTables> dexes, Anchors out) {
        GateScan scan = new GateScan();
        for (DexTables dex : dexes) {
            scanGates(dex, scan);
        }
        String common = firstProblem(
                notSingle("isChina", scan.isChinaMethods),
                notSingle("isNotChina", scan.isNotChinaMethods),
                notSingle("portraitGenerator", scan.portraitGenerators));
        if (!common.isEmpty()) {
            out.creativeProblem = common;
            out.styleProblem = common;
            return;
        }

        String gateClass = descriptorToJavaName(scan.gateClassDescs.get(0));
        String isChina = gateClass + "#" + scan.isChinaMethods.get(0) + "()Z";
        String isNotChina = gateClass + "#" + scan.isNotChinaMethods.get(0) + "()Z";
        String portraitGenerator = scan.portraitGenerators.get(0);
        Set<String> isNotChinaCallers = new LinkedHashSet<>();
        Set<String> deoptimizeTargets = new LinkedHashSet<>(
                inliningCallers(dexes, isNotChina, isNotChinaCallers));
        if (!isOnlyCallerOfItsName(portraitGenerator, isNotChinaCallers)) {
            out.creativeProblem = "portraitGenerator is not a distinct isNotChina caller";
            out.styleProblem = out.creativeProblem;
            return;
        }
        out.gateClass = gateClass;
        out.isChinaMethod = scan.isChinaMethods.get(0);
        out.isNotChinaMethod = scan.isNotChinaMethods.get(0);
        out.portraitGenerator = portraitGenerator;
        out.isNotChinaCallers = new ArrayList<>(isNotChinaCallers);

        out.creativeProblem = notSingle("sketch", scan.sketchMethods);
        if (out.creativeProblem.isEmpty()) {
            out.sketchMethod = scan.sketchMethods.get(0);
            deoptimizeTargets.addAll(inliningCallers(
                    dexes, gateClass + "#" + out.sketchMethod + "()Z", new LinkedHashSet<>()));
        }

        Set<String> isChinaCallers = callersOf(
                dexes, Collections.singleton(isChina), new LinkedHashSet<>());
        List<String> menus = findPortraitMenus(dexes, isChina, scan.globalMenuClasses);
        out.styleProblem = firstProblem(
                notSingle("portraitIdAssigner", scan.portraitIdAssigners),
                notSingle("portraitMenu", menus),
                menus.size() != 1 || isOnlyCallerOfItsName(menus.get(0), isChinaCallers)
                        ? "" : "portraitMenu is overloaded");
        if (out.styleProblem.isEmpty()) {
            out.portraitIdAssigner = scan.portraitIdAssigners.get(0);
            out.portraitMenu = menus.get(0);
            out.chinaPortraitProblem =
                    notSingle("portraitMenuFiller", scan.portraitMenuFillers);
            if (out.chinaPortraitProblem.isEmpty()) {
                out.portraitMenuFiller = scan.portraitMenuFillers.get(0);
            }
            out.isChinaCallers = new ArrayList<>(isChinaCallers);
            deoptimizeTargets.add(out.portraitMenu);
        }
        out.deoptimizeTargets = new ArrayList<>(deoptimizeTargets);
    }

    private static final class GateScan {
        final List<String> gateClassDescs = new ArrayList<>();
        final List<String> isChinaMethods = new ArrayList<>();
        final List<String> isNotChinaMethods = new ArrayList<>();
        final List<String> sketchMethods = new ArrayList<>();
        final List<String> portraitGenerators = new ArrayList<>();
        final List<String> portraitIdAssigners = new ArrayList<>();
        final List<String> portraitMenuFillers = new ArrayList<>();
        final Set<String> globalMenuClasses = new HashSet<>();
    }

    /** A stack trace names no parameters, so overloads that also ask the gate look the same. */
    private static boolean isOnlyCallerOfItsName(String spec, Set<String> callers) {
        int sameName = 0;
        for (String caller : callers) {
            if (callerKey(caller).equals(callerKey(spec))) {
                sameName++;
            }
        }
        return sameName == 1 && callers.contains(spec);
    }

    private static String notSingle(String name, List<String> matches) {
        return matches.size() == 1 ? "" : name + " matches=" + matches.size();
    }

    private static String firstProblem(String... problems) {
        for (String problem : problems) {
            if (!problem.isEmpty()) {
                return problem;
            }
        }
        return "";
    }

    private interface MethodVisitor {
        void visit(String classDesc, int methodIdx, boolean isStatic, int codeOff);
    }

    /** Header offsets of one DEX file, so scans do not pass ten table arguments around. */
    private static final class DexTables {
        final byte[] dex;
        final int stringIdsSize;
        final int stringIdsOff;
        final int typeIdsSize;
        final int typeIdsOff;
        final int protoIdsSize;
        final int protoIdsOff;
        final int fieldIdsSize;
        final int fieldIdsOff;
        final int methodIdsSize;
        final int methodIdsOff;
        final int classDefsSize;
        final int classDefsOff;
        final Map<Integer, String> typeCache = new HashMap<>();

        DexTables(byte[] dex) {
            this.dex = dex;
            stringIdsSize = readU32(dex, 56);
            stringIdsOff = readU32(dex, 60);
            typeIdsSize = readU32(dex, 64);
            typeIdsOff = readU32(dex, 68);
            protoIdsSize = readU32(dex, 72);
            protoIdsOff = readU32(dex, 76);
            fieldIdsSize = readU32(dex, 80);
            fieldIdsOff = readU32(dex, 84);
            methodIdsSize = readU32(dex, 88);
            methodIdsOff = readU32(dex, 92);
            classDefsSize = readU32(dex, 96);
            classDefsOff = readU32(dex, 100);
        }

        /** Returns {class descriptor, field name, field type descriptor}. */
        String[] field(int fieldIdx) {
            if (fieldIdx < 0 || fieldIdx >= fieldIdsSize) {
                return null;
            }
            int off = fieldIdsOff + fieldIdx * 8;
            if (off + 8 > dex.length) {
                return null;
            }
            String cls = type(readU16(dex, off));
            String fieldType = type(readU16(dex, off + 2));
            String name = readStringById(dex, stringIdsSize, stringIdsOff, readU32(dex, off + 4));
            if (cls == null || fieldType == null || name == null) {
                return null;
            }
            return new String[] {cls, name, fieldType};
        }

        int findString(String value) {
            return binarySearchString(dex, stringIdsSize, stringIdsOff, value);
        }

        String type(int typeIdx) {
            return resolveTypeDescriptor(dex, typeIdsSize, typeIdsOff,
                    stringIdsSize, stringIdsOff, typeIdx, typeCache);
        }

        /** Returns {name, return type, (params)}. */
        String[] signature(int methodIdx) {
            return resolveMethodNameAndProto(dex, methodIdsSize, methodIdsOff,
                    protoIdsSize, protoIdsOff, typeIdsSize, typeIdsOff,
                    stringIdsSize, stringIdsOff, methodIdx, typeCache);
        }

        /** Indexes under which this DEX refers to any of the given method specs. */
        Set<Integer> findMethods(Set<String> specs) {
            Set<String> classNames = new HashSet<>();
            for (String spec : specs) {
                classNames.add(spec.substring(0, spec.indexOf('#')));
            }
            Set<Integer> typeIdx = new HashSet<>();
            for (int i = 0; i < typeIdsSize; i++) {
                String desc = type(i);
                if (desc != null && classNames.contains(descriptorToJavaName(desc))) {
                    typeIdx.add(i);
                }
            }
            Set<Integer> found = new HashSet<>();
            for (int i = 0; i < methodIdsSize && !typeIdx.isEmpty(); i++) {
                int classIdx = readU16(dex, methodIdsOff + i * 8);
                if (typeIdx.contains(classIdx)
                        && specs.contains(methodSpec(type(classIdx), signature(i)))) {
                    found.add(i);
                }
            }
            return found;
        }
    }

    private static boolean isBooleanGetter(String[] sig) {
        return "Z".equals(sig[1]) && "()".equals(sig[2]);
    }

    /** Keeps the DEX files in memory for the few passes made here, once per app update. */
    private static List<DexTables> readDexes(List<String> apkPaths) {
        List<DexTables> dexes = new ArrayList<>();
        for (String path : apkPaths) {
            try (ZipFile zip = new ZipFile(path)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements()) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name == null || !name.startsWith("classes") || !name.endsWith(".dex")) {
                        continue;
                    }
                    byte[] dex = readEntryBytes(zip, entry);
                    if (dex != null && dex.length >= 112
                            && dex[0] == 'd' && dex[1] == 'e' && dex[2] == 'x' && dex[3] == '\n') {
                        dexes.add(new DexTables(dex));
                    }
                }
            } catch (java.io.IOException e) {
                // An unread DEX could hide a second match or a caller, so give up entirely.
                throw new java.io.UncheckedIOException(e);
            }
        }
        return dexes;
    }

    private static void scanGates(DexTables t, GateScan out) {
        int portraitString = t.findString(ANCHOR_PORTRAIT_GENERATOR);
        int chinaIdString = t.findString(ANCHOR_CHINA_PORTRAIT_ID);
        int globalMenuString = t.findString(ANCHOR_GLOBAL_PORTRAIT_MENU);
        int chinaMenuString = t.findString(ANCHOR_CHINA_PORTRAIT_MENU);
        Set<Integer> suffixes = new HashSet<>();
        for (String suffix : CHINA_PRODUCT_SUFFIXES) {
            int idx = t.findString(suffix);
            if (idx >= 0) {
                suffixes.add(idx);
            }
        }
        boolean mayHoldGate = suffixes.size() == CHINA_PRODUCT_SUFFIXES.length;
        if (portraitString < 0 && chinaIdString < 0 && globalMenuString < 0 && !mayHoldGate) {
            return;
        }

        List<int[]> chinaGates = new ArrayList<>();
        forEachMethod(t, null, (classDesc, methodIdx, isStatic, codeOff) -> {
            Set<Integer> strings = new HashSet<>();
            readBody(t.dex, codeOff, strings, null, null);
            if (strings.isEmpty()) {
                return;
            }
            if (strings.contains(portraitString)) {
                out.portraitGenerators.add(methodSpec(classDesc, t.signature(methodIdx)));
            }
            if (strings.contains(globalMenuString)) {
                out.globalMenuClasses.add(classDesc);
                String[] sig = t.signature(methodIdx);
                if (!isStatic && strings.contains(chinaMenuString)
                        && "V".equals(sig[1]) && "()".equals(sig[2])) {
                    out.portraitMenuFillers.add(methodSpec(classDesc, sig));
                }
            }
            if (isStatic && strings.contains(chinaIdString)) {
                String[] sig = t.signature(methodIdx);
                if ("V".equals(sig[1]) && "()".equals(sig[2]) && !"<clinit>".equals(sig[0])) {
                    out.portraitIdAssigners.add(methodSpec(classDesc, sig));
                }
            }
            if (mayHoldGate && isStatic && strings.containsAll(suffixes)) {
                String[] sig = t.signature(methodIdx);
                if (sig != null && isBooleanGetter(sig)) {
                    out.gateClassDescs.add(classDesc);
                    out.isChinaMethods.add(sig[0]);
                    chinaGates.add(new int[] {methodIdx});
                }
            }
        });
        if (chinaGates.size() != 1) {
            return;
        }

        int isChinaIdx = chinaGates.get(0)[0];
        String gateDesc = out.gateClassDescs.get(out.gateClassDescs.size() - 1);
        forEachMethod(t, gateDesc, (classDesc, methodIdx, isStatic, codeOff) -> {
            String[] sig = t.signature(methodIdx);
            if (!isStatic || methodIdx == isChinaIdx || sig == null || !isBooleanGetter(sig)) {
                return;
            }
            List<Integer> calls = new ArrayList<>();
            boolean readsField = readBody(t.dex, codeOff, null, calls, null);
            if (calls.size() == 1 && calls.get(0) == isChinaIdx) {
                out.isNotChinaMethods.add(sig[0]);
            } else if (calls.size() == 2 && calls.get(1) == isChinaIdx && !readsField) {
                out.sketchMethods.add(sig[0]);
            }
        });
    }

    /**
     * Finds the methods whose compiled code may contain a gate. ART can inline a short caller
     * together with the gate inside it, so the callers of short callers are followed as well.
     */
    private static Set<String> inliningCallers(
            List<DexTables> dexes, String gate, Set<String> directOut) {
        Set<String> shortCallers = new LinkedHashSet<>();
        directOut.addAll(callersOf(dexes, Collections.singleton(gate), shortCallers));
        Set<String> all = new LinkedHashSet<>(directOut);
        while (!shortCallers.isEmpty()) {
            Set<String> next = new LinkedHashSet<>();
            Set<String> found = callersOf(dexes, shortCallers, next);
            next.removeAll(all);
            all.addAll(found);
            shortCallers = next;
        }
        return all;
    }

    /** Returns the direct callers of the targets, and adds those short enough to be inlined. */
    private static Set<String> callersOf(
            List<DexTables> dexes, Set<String> targets, Set<String> shortOut) {
        Set<String> callers = new LinkedHashSet<>();
        for (DexTables t : dexes) {
            Set<Integer> targetIdx = t.findMethods(targets);
            if (targetIdx.isEmpty()) {
                continue;
            }
            List<Integer> calls = new ArrayList<>();
            forEachMethod(t, null, (classDesc, methodIdx, isStatic, codeOff) -> {
                calls.clear();
                readBody(t.dex, codeOff, null, calls, null);
                if (Collections.disjoint(calls, targetIdx)) {
                    return;
                }
                String spec = methodSpec(classDesc, t.signature(methodIdx));
                callers.add(spec);
                if (readU32(t.dex, codeOff + 12) <= MAX_INLINE_UNITS) {
                    shortOut.add(spec);
                }
            });
        }
        return callers;
    }

    /** Finds constructors that ask isChina and create the class listing the global styles. */
    private static List<String> findPortraitMenus(
            List<DexTables> dexes, String isChina, Set<String> globalMenuClasses) {
        List<String> menus = new ArrayList<>();
        for (DexTables t : dexes) {
            Set<Integer> isChinaIdx = t.findMethods(Collections.singleton(isChina));
            if (isChinaIdx.isEmpty()) {
                continue;
            }
            forEachMethod(t, null, (classDesc, methodIdx, isStatic, codeOff) -> {
                List<Integer> calls = new ArrayList<>();
                Set<Integer> created = new HashSet<>();
                readBody(t.dex, codeOff, null, calls, created);
                if (isStatic || Collections.disjoint(calls, isChinaIdx)) {
                    return;
                }
                String[] sig = t.signature(methodIdx);
                if (!"<init>".equals(sig[0])) {
                    return;
                }
                for (int typeIdx : created) {
                    if (globalMenuClasses.contains(t.type(typeIdx))) {
                        menus.add(methodSpec(classDesc, sig));
                        return;
                    }
                }
            });
        }
        return menus;
    }

    private static String methodSpec(String classDesc, String[] sig) {
        return descriptorToJavaName(classDesc) + "#" + sig[0] + sig[2] + sig[1];
    }

    /** Visits every method with a body, limited to one class when onlyClassDesc is not null. */
    private static void forEachMethod(DexTables t, String onlyClassDesc, MethodVisitor visitor) {
        byte[] dex = t.dex;
        int[] uleb = new int[2];
        for (int i = 0; i < t.classDefsSize; i++) {
            int defOff = t.classDefsOff + i * 32;
            int classDataOff = readU32(dex, defOff + 24);
            if (classDataOff == 0) {
                continue;
            }
            String classDesc = t.type(readU32(dex, defOff));
            if (classDesc == null
                    || (onlyClassDesc != null && !onlyClassDesc.equals(classDesc))) {
                continue;
            }
            int pos = readUleb128(dex, classDataOff, uleb);
            int fieldCount = uleb[0];
            pos = readUleb128(dex, pos, uleb);
            fieldCount += uleb[0];
            pos = readUleb128(dex, pos, uleb);
            int directCount = uleb[0];
            pos = readUleb128(dex, pos, uleb);
            int methodCount = directCount + uleb[0];
            for (int f = 0; f < fieldCount * 2; f++) {
                pos = readUleb128(dex, pos, uleb);
            }
            int methodIdx = 0;
            for (int m = 0; m < methodCount; m++) {
                if (m == directCount) {
                    methodIdx = 0;
                }
                pos = readUleb128(dex, pos, uleb);
                methodIdx += uleb[0];
                pos = readUleb128(dex, pos, uleb);
                boolean isStatic = (uleb[0] & 0x0008) != 0;
                pos = readUleb128(dex, pos, uleb);
                if (uleb[0] != 0) {
                    visitor.visit(classDesc, methodIdx, isStatic, uleb[0]);
                }
            }
        }
    }

    /**
     * Collects the strings, called methods and created types of one method body, as indexes in
     * bytecode order. Any output may be null.
     * Returns whether the body reads a field.
     */
    private static boolean readBody(
            byte[] dex,
            int codeOff,
            Set<Integer> stringsOut,
            List<Integer> callsOut,
            Set<Integer> createdOut
    ) {
        boolean readsField = false;
        int size = readU32(dex, codeOff + 12);
        int base = codeOff + 16;
        int pc = 0;
        while (pc < size) {
            int unit = readU16(dex, base + pc * 2);
            int op = unit & 0xFF;
            if (unit == 0x0100) {
                pc += 4 + readU16(dex, base + (pc + 1) * 2) * 2;
                continue;
            }
            if (unit == 0x0200) {
                pc += 2 + readU16(dex, base + (pc + 1) * 2) * 4;
                continue;
            }
            if (unit == 0x0300) {
                int width = readU16(dex, base + (pc + 1) * 2);
                int count = readU32(dex, base + (pc + 2) * 2);
                pc += 4 + (width * count + 1) / 2;
                continue;
            }
            if (op == 0x1A && stringsOut != null) {
                stringsOut.add(readU16(dex, base + (pc + 1) * 2));
            } else if (op == 0x1B && stringsOut != null) {
                stringsOut.add(readU32(dex, base + (pc + 1) * 2));
            } else if ((op >= 0x6E && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
                if (callsOut != null) {
                    callsOut.add(readU16(dex, base + (pc + 1) * 2));
                }
            } else if (op == 0x22 && createdOut != null) {
                createdOut.add(readU16(dex, base + (pc + 1) * 2));
            } else if ((op >= 0x52 && op <= 0x58) || (op >= 0x60 && op <= 0x66)) {
                readsField = true;
            }
            pc += dalvikOpWidth(op);
        }
        return readsField;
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
