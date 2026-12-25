package com.lapp.unlockai;

import android.content.pm.ApplicationInfo;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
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
 * Fallback DEX anchor resolver for Samsung Internet (com.sec.android.app.sbrowser).
 * Only invoked when the direct un-obfuscated class/method lookup fails after an app upgrade.
 * Uses strict string anchors and static method signatures with per-APK-build disk caching.
 */
final class SBrowserDexResolver {

    private static final String CACHE_REL_PATH = "cache/unlockai_sbrowser_anchors.properties";
    private static final String KEY_APK_STAMP = "apk_stamp";
    private static final String KEY_SCHEMA_VER = "schema_ver";
    private static final String SCHEMA_VER = "1";

    private static final String ANCHOR_WEB_AGENT_FEATURE = "WebAgentFeature";
    private static final String ANCHOR_WEB_AGENT_AI_VERSION = "webAgentAiVersion";

    private static final String ANCHOR_COUNTRY_CN = "CN";
    private static final String ANCHOR_COUNTRY_KP = "KP";
    private static final String ANCHOR_COUNTRY_IR = "IR";
    private static final String ANCHOR_COUNTRY_SY = "SY";
    private static final String ANCHOR_COUNTRY_PREF = "pref_preconfigured_country_code";

    private static final String[] WATCHED_STRINGS = {
            ANCHOR_WEB_AGENT_FEATURE,
            ANCHOR_WEB_AGENT_AI_VERSION,
            ANCHOR_COUNTRY_CN,
            ANCHOR_COUNTRY_KP,
            ANCHOR_COUNTRY_IR,
            ANCHOR_COUNTRY_SY,
            ANCHOR_COUNTRY_PREF
    };

    static final class Anchors {
        String webAgentVersionClass = "";
        String webAgentVersionMethod = "";

        String countryExcludeClass = "";
        String countryExcludeMethod = "";

        boolean cacheHit = false;
        long resolveElapsedMs = 0L;

        boolean hasWebAgentVersion() {
            return !webAgentVersionClass.isEmpty() && !webAgentVersionMethod.isEmpty();
        }

        boolean hasCountryExclude() {
            return !countryExcludeClass.isEmpty() && !countryExcludeMethod.isEmpty();
        }

        Properties toProperties(String apkStamp) {
            Properties p = new Properties();
            p.setProperty(KEY_SCHEMA_VER, SCHEMA_VER);
            p.setProperty(KEY_APK_STAMP, apkStamp);
            p.setProperty("webAgentVersionClass", webAgentVersionClass);
            p.setProperty("webAgentVersionMethod", webAgentVersionMethod);
            p.setProperty("countryExcludeClass", countryExcludeClass);
            p.setProperty("countryExcludeMethod", countryExcludeMethod);
            return p;
        }

        void loadFrom(Properties p) {
            webAgentVersionClass = getOrEmpty(p, "webAgentVersionClass");
            webAgentVersionMethod = getOrEmpty(p, "webAgentVersionMethod");
            countryExcludeClass = getOrEmpty(p, "countryExcludeClass");
            countryExcludeMethod = getOrEmpty(p, "countryExcludeMethod");
        }

        private static String getOrEmpty(Properties p, String key) {
            String val = p.getProperty(key);
            return val != null ? val.trim() : "";
        }

        String summary() {
            String verDesc = hasWebAgentVersion()
                    ? (webAgentVersionClass + "." + webAgentVersionMethod)
                    : "<missing>";
            String ctryDesc = hasCountryExclude()
                    ? (countryExcludeClass + "." + countryExcludeMethod)
                    : "<missing>";
            return "cacheHit=" + cacheHit
                    + ", elapsed=" + resolveElapsedMs + "ms"
                    + ", webAgentVersion=" + verDesc
                    + ", countryExclude=" + ctryDesc;
        }
    }

    private static final class ScanAccumulator {
        String webAgentVersionClass;
        String webAgentVersionMethod;
        String countryExcludeClass;
        String countryExcludeMethod;
    }

    private SBrowserDexResolver() {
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

        boolean scanOk = true;
        try {
            List<String> apkPaths = collectApkPaths(appInfo);
            ScanAccumulator acc = new ScanAccumulator();
            for (String path : apkPaths) {
                if (!scanApk(path, acc)) {
                    scanOk = false;
                }
            }
            if (acc.webAgentVersionClass != null && acc.webAgentVersionMethod != null) {
                anchors.webAgentVersionClass = acc.webAgentVersionClass;
                anchors.webAgentVersionMethod = acc.webAgentVersionMethod;
            }
            if (acc.countryExcludeClass != null && acc.countryExcludeMethod != null) {
                anchors.countryExcludeClass = acc.countryExcludeClass;
                anchors.countryExcludeMethod = acc.countryExcludeMethod;
            }
            if (scanOk && cacheFile != null && !apkStamp.isEmpty()) {
                writeCacheQuietly(cacheFile, apkStamp, anchors);
            }
        } catch (Throwable t) {
            HookEntry.logE("SBrowserDexResolver: DEX scan failed, skipping fallback hooks", t);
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
            try (FileOutputStream fos = new FileOutputStream(cacheFile)) {
                anchors.toProperties(apkStamp).store(fos, "UnlockAI SBrowser DEX anchor cache");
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

    private static boolean scanApk(String apkPath, ScanAccumulator acc) {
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
            return true;
        } catch (Throwable t) {
            HookEntry.logE("SBrowserDexResolver: scanApk failed for " + apkPath, t);
            return false;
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
        if (dex.length < 112
                || dex[0] != 'd'
                || dex[1] != 'e'
                || dex[2] != 'x'
                || dex[3] != '\n') {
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

        Map<Integer, String> typeCache = new HashMap<>();
        int[] ulebOut = new int[2];

        for (int i = 0; i < classDefsSize; i++) {
            int defOff = classDefsOff + i * 32;
            if (defOff + 32 > dex.length) {
                break;
            }
            int classIdx = readU32(dex, defOff);
            int classDataOff = readU32(dex, defOff + 24);
            if (classDataOff == 0 || classDataOff >= dex.length) {
                continue;
            }

            String classDesc = resolveTypeDescriptor(
                    dex, typeIdsSize, typeIdsOff, stringIdsSize, stringIdsOff, classIdx, typeCache);
            if (classDesc == null) {
                continue;
            }
            String className = descriptorToJavaName(classDesc);

            int pos = classDataOff;
            pos = readUleb128(dex, pos, ulebOut);
            int staticFieldCount = ulebOut[0];
            pos = readUleb128(dex, pos, ulebOut);
            int instanceFieldCount = ulebOut[0];
            pos = readUleb128(dex, pos, ulebOut);
            int directMethodCount = ulebOut[0];
            pos = readUleb128(dex, pos, ulebOut);
            int virtualMethodCount = ulebOut[0];

            for (int f = 0; f < staticFieldCount + instanceFieldCount; f++) {
                pos = readUleb128(dex, pos, ulebOut);
                pos = readUleb128(dex, pos, ulebOut);
            }

            Set<String> classStrings = new HashSet<>(8);
            List<String> boolZeroArgMethods = new ArrayList<>();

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

                Set<String> foundStrings = new HashSet<>(4);
                scanMethodBytecode(dex, codeOff, watchedIdxToStr, foundStrings);
                if (!foundStrings.isEmpty()) {
                    classStrings.addAll(foundStrings);
                }

                boolean isStatic = (accessFlags & 0x0008) != 0;
                if (!isStatic) {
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

                if ("(Landroid/content/Context;)".equals(paramsJoined)
                        && "I".equals(returnType)
                        && foundStrings.contains(ANCHOR_WEB_AGENT_FEATURE)
                        && foundStrings.contains(ANCHOR_WEB_AGENT_AI_VERSION)) {
                    acc.webAgentVersionClass = className;
                    acc.webAgentVersionMethod = methodName;
                }

                if ("()".equals(paramsJoined) && "Z".equals(returnType)) {
                    boolZeroArgMethods.add(methodName);
                }
            }

            if (acc.countryExcludeClass == null
                    && classStrings.contains(ANCHOR_COUNTRY_CN)
                    && classStrings.contains(ANCHOR_COUNTRY_KP)
                    && classStrings.contains(ANCHOR_COUNTRY_IR)
                    && classStrings.contains(ANCHOR_COUNTRY_SY)
                    && classStrings.contains(ANCHOR_COUNTRY_PREF)) {
                String picked = pickCountryExcludeMethod(boolZeroArgMethods);
                if (picked != null) {
                    acc.countryExcludeClass = className;
                    acc.countryExcludeMethod = picked;
                }
            }
        }
    }

    private static String pickCountryExcludeMethod(List<String> boolZeroArgMethods) {
        if (boolZeroArgMethods.isEmpty()) {
            return null;
        }
        for (String name : boolZeroArgMethods) {
            if ("shouldExcludeAIEngine".equals(name)) {
                return name;
            }
        }
        List<String> excludeOrAi = new ArrayList<>();
        for (String name : boolZeroArgMethods) {
            if (name.contains("Exclude") || name.contains("AI")) {
                excludeOrAi.add(name);
            }
        }
        if (excludeOrAi.size() == 1) {
            return excludeOrAi.get(0);
        }
        if (boolZeroArgMethods.size() == 1) {
            return boolZeroArgMethods.get(0);
        }
        return null;
    }

    private static void scanMethodBytecode(
            byte[] dex,
            int codeOff,
            Map<Integer, String> watchedIdxToStr,
            Set<String> foundStringsOut
    ) {
        int insnsSize = readU32(dex, codeOff + 12);
        int insnsOff = codeOff + 16;
        if (insnsSize <= 0 || insnsOff + insnsSize * 2 > dex.length) {
            return;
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
                    foundStringsOut.add(s);
                }
                step = 2;
            } else if (op == 0x1B && pc + 2 < insnsSize) {
                int strIdx = readU32(dex, insnsOff + (pc + 1) * 2);
                String s = watchedIdxToStr.get(strIdx);
                if (s != null) {
                    foundStringsOut.add(s);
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
