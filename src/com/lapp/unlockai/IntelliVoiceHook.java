package com.lapp.unlockai;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.os.Binder;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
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
    private static final String ANCHOR_CACHE_REL_PATH =
            "cache/unlockai_intellivoice_anchors.properties";
    private static final String[] SUMMARIZE_ANCHORS = {
            "ONDEVICE",
            "FT_SUMMARIZER",
            "taskType"
    };
    private static final ThreadLocal<Boolean> ALLOW_PLAYGROUND_THIS_THREAD = new ThreadLocal<>();
    private static volatile Method sCachedContextMethod;

    private IntelliVoiceHook() {
    }

    private static Context resolveBinderContext(Object binderObj) {
        if (binderObj == null) {
            return null;
        }
        Class<?> cls = binderObj.getClass();
        Method cached = sCachedContextMethod;
        if (cached != null && cached.getDeclaringClass().isAssignableFrom(cls)) {
            try {
                Object res = cached.invoke(binderObj);
                if (res instanceof Context) {
                    return (Context) res;
                }
            } catch (Throwable ignored) {
            }
        }
        for (Method m : cls.getDeclaredMethods()) {
            if (m.getParameterCount() == 0 && Context.class.isAssignableFrom(m.getReturnType())) {
                try {
                    m.setAccessible(true);
                    Object res = m.invoke(binderObj);
                    if (res instanceof Context) {
                        sCachedContextMethod = m;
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
        List<Method> matches = new ArrayList<>();
        for (Method m : verifierCls.getDeclaredMethods()) {
            Class<?>[] params = m.getParameterTypes();
            if (params.length == 1
                    && params[0] == String.class
                    && m.getReturnType() == boolean.class) {
                matches.add(m);
            }
        }
        return matches.size() == 1 ? matches.get(0) : null;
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

    private static Method resolveSummarizeOnDeviceMethod(
            Class<?> binderCls, XC_LoadPackage.LoadPackageParam lpparam) {
        Class<?> observer2Cls = XposedHelpers.findClassIfExists(CLS_OBSERVER2, lpparam.classLoader);
        List<Method> candidates = new ArrayList<>();
        for (Method m : binderCls.getDeclaredMethods()) {
            if (isSummarizeOnDeviceSignature(m, observer2Cls)) {
                candidates.add(m);
            }
        }
        if (candidates.size() == 1) {
            return candidates.get(0);
        }
        if (candidates.isEmpty()) {
            return null;
        }
        for (Method m : candidates) {
            if ("summarizeOnDevice".equals(m.getName())) {
                return m;
            }
        }
        return resolveSummarizeMethodByDexAnchors(lpparam, binderCls, candidates);
    }

    private static Method resolveSummarizeMethodByDexAnchors(
            XC_LoadPackage.LoadPackageParam lpparam,
            Class<?> binderCls,
            List<Method> candidates) {
        ApplicationInfo appInfo = lpparam.appInfo;
        if (appInfo == null || appInfo.sourceDir == null || appInfo.sourceDir.isEmpty()) {
            return null;
        }
        File apk = new File(appInfo.sourceDir);
        String apkStamp = appInfo.sourceDir + "|" + apk.lastModified() + "|" + apk.length();
        File cacheFile = (appInfo.dataDir != null && !appInfo.dataDir.isEmpty())
                ? new File(appInfo.dataDir, ANCHOR_CACHE_REL_PATH)
                : null;
        Set<String> candidateNames = new HashSet<>();
        for (Method m : candidates) {
            candidateNames.add(m.getName());
        }

        if (cacheFile != null && cacheFile.isFile()) {
            try (FileInputStream fis = new FileInputStream(cacheFile)) {
                Properties p = new Properties();
                p.load(fis);
                if ("1".equals(p.getProperty("schema_ver"))
                        && apkStamp.equals(p.getProperty("apk_stamp"))) {
                    String cachedName = p.getProperty("summarizeMethod");
                    if (cachedName != null && candidateNames.contains(cachedName.trim())) {
                        for (Method m : candidates) {
                            if (cachedName.trim().equals(m.getName())) {
                                return m;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }

        String targetDesc = "L" + binderCls.getName().replace('.', '/') + ";";
        List<String> apkPaths = new ArrayList<>();
        apkPaths.add(appInfo.sourceDir);
        if (appInfo.splitSourceDirs != null) {
            for (String s : appInfo.splitSourceDirs) {
                if (s != null && !s.isEmpty()) {
                    apkPaths.add(s);
                }
            }
        }

        String matchedName = null;
        boolean scanOk = true;
        for (String path : apkPaths) {
            try (ZipFile zip = new ZipFile(path)) {
                Enumeration<? extends ZipEntry> entries = zip.entries();
                while (entries.hasMoreElements() && matchedName == null) {
                    ZipEntry entry = entries.nextElement();
                    String name = entry.getName();
                    if (name == null || !name.startsWith("classes") || !name.endsWith(".dex")) {
                        continue;
                    }
                    byte[] dex = readZipEntryBytes(zip, entry);
                    if (dex != null) {
                        String found = findSummarizeMethodInDex(dex, targetDesc, candidateNames);
                        if (found != null) {
                            matchedName = found;
                        }
                    }
                }
            } catch (Throwable t) {
                scanOk = false;
                HookEntry.logE("IntelliVoice DEX anchor scan failed for " + path, t);
            }
            if (matchedName != null) {
                break;
            }
        }

        if (scanOk && matchedName != null && cacheFile != null) {
            try {
                File parent = cacheFile.getParentFile();
                if (parent != null && !parent.exists()) {
                    parent.mkdirs();
                }
                Properties p = new Properties();
                p.setProperty("schema_ver", "1");
                p.setProperty("apk_stamp", apkStamp);
                p.setProperty("summarizeMethod", matchedName);
                try (FileOutputStream fos = new FileOutputStream(cacheFile)) {
                    p.store(fos, "UnlockAI IntelliVoice DEX anchor cache");
                }
            } catch (Throwable ignored) {
            }
        }

        if (matchedName == null) {
            return null;
        }
        for (Method m : candidates) {
            if (matchedName.equals(m.getName())) {
                return m;
            }
        }
        return null;
    }

    private static byte[] readZipEntryBytes(ZipFile zip, ZipEntry entry) {
        long size = entry.getSize();
        int cap = (size > 0 && size <= 32_000_000L) ? (int) size : 65_536;
        try (InputStream is = zip.getInputStream(entry);
             ByteArrayOutputStream out = new ByteArrayOutputStream(cap)) {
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

    private static String findSummarizeMethodInDex(
            byte[] dex, String targetDesc, Set<String> candidateNames) {
        if (dex.length < 112
                || dex[0] != 'd'
                || dex[1] != 'e'
                || dex[2] != 'x'
                || dex[3] != '\n') {
            return null;
        }
        int stringIdsSize = dexU32(dex, 56);
        int stringIdsOff = dexU32(dex, 60);
        int typeIdsSize = dexU32(dex, 64);
        int typeIdsOff = dexU32(dex, 68);
        int methodIdsSize = dexU32(dex, 88);
        int methodIdsOff = dexU32(dex, 92);
        int classDefsSize = dexU32(dex, 96);
        int classDefsOff = dexU32(dex, 100);

        Map<Integer, String> watched = new HashMap<>();
        for (String a : SUMMARIZE_ANCHORS) {
            int idx = dexBinarySearchString(dex, stringIdsSize, stringIdsOff, a);
            if (idx >= 0) {
                watched.put(idx, a);
            }
        }
        if (watched.size() < SUMMARIZE_ANCHORS.length) {
            return null;
        }

        int[] ulebOut = new int[2];
        for (int i = 0; i < classDefsSize; i++) {
            int defOff = classDefsOff + i * 32;
            if (defOff + 32 > dex.length) {
                break;
            }
            int classIdx = dexU32(dex, defOff);
            if (classIdx < 0 || classIdx >= typeIdsSize) {
                continue;
            }
            String desc = dexReadString(dex, stringIdsSize, stringIdsOff, dexU32(dex, typeIdsOff + classIdx * 4));
            if (!targetDesc.equals(desc)) {
                continue;
            }
            int classDataOff = dexU32(dex, defOff + 24);
            if (classDataOff <= 0 || classDataOff >= dex.length) {
                return null;
            }
            int pos = classDataOff;
            pos = dexReadUleb128(dex, pos, ulebOut);
            int sf = ulebOut[0];
            pos = dexReadUleb128(dex, pos, ulebOut);
            int inf = ulebOut[0];
            pos = dexReadUleb128(dex, pos, ulebOut);
            int dm = ulebOut[0];
            pos = dexReadUleb128(dex, pos, ulebOut);
            int vm = ulebOut[0];
            for (int f = 0; f < sf + inf; f++) {
                pos = dexReadUleb128(dex, pos, ulebOut);
                pos = dexReadUleb128(dex, pos, ulebOut);
            }
            int methodIdx = 0;
            for (int m = 0; m < dm + vm; m++) {
                if (m == dm) {
                    methodIdx = 0;
                }
                pos = dexReadUleb128(dex, pos, ulebOut);
                methodIdx += ulebOut[0];
                pos = dexReadUleb128(dex, pos, ulebOut);
                pos = dexReadUleb128(dex, pos, ulebOut);
                int codeOff = ulebOut[0];
                if (codeOff <= 0 || codeOff + 16 > dex.length
                        || methodIdx < 0 || methodIdx >= methodIdsSize) {
                    continue;
                }
                String mName = dexReadString(
                        dex, stringIdsSize, stringIdsOff, dexU32(dex, methodIdsOff + methodIdx * 8 + 4));
                if (mName == null || !candidateNames.contains(mName)) {
                    continue;
                }
                Set<String> found = new HashSet<>(3);
                dexScanStrings(dex, codeOff, watched, found);
                if (found.size() == SUMMARIZE_ANCHORS.length) {
                    return mName;
                }
            }
            return null;
        }
        return null;
    }

    private static void dexScanStrings(
            byte[] dex, int codeOff, Map<Integer, String> watched, Set<String> foundOut) {
        int insnsSize = dexU32(dex, codeOff + 12);
        int insnsOff = codeOff + 16;
        if (insnsSize <= 0 || insnsOff + insnsSize * 2 > dex.length) {
            return;
        }
        int pc = 0;
        while (pc < insnsSize) {
            int unit = dexU16(dex, insnsOff + pc * 2);
            int op = unit & 0xFF;
            int step;
            if (op == 0x00) {
                if (unit == 0x0100 && pc + 2 <= insnsSize) {
                    step = 4 + dexU16(dex, insnsOff + (pc + 1) * 2) * 2;
                } else if (unit == 0x0200 && pc + 2 <= insnsSize) {
                    step = 2 + dexU16(dex, insnsOff + (pc + 1) * 2) * 4;
                } else if (unit == 0x0300 && pc + 4 <= insnsSize) {
                    int width = dexU16(dex, insnsOff + (pc + 1) * 2);
                    int count = dexU32(dex, insnsOff + (pc + 2) * 2);
                    step = 4 + ((width * count + 1) / 2);
                } else {
                    step = 1;
                }
            } else if (op == 0x1A && pc + 1 < insnsSize) {
                String s = watched.get(dexU16(dex, insnsOff + (pc + 1) * 2));
                if (s != null) {
                    foundOut.add(s);
                }
                step = 2;
            } else if (op == 0x1B && pc + 2 < insnsSize) {
                String s = watched.get(dexU32(dex, insnsOff + (pc + 1) * 2));
                if (s != null) {
                    foundOut.add(s);
                }
                step = 3;
            } else {
                step = dexOpWidth(op);
            }
            if (step <= 0) {
                break;
            }
            pc += step;
        }
    }

    private static int dexOpWidth(int op) {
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

    private static int dexBinarySearchString(byte[] dex, int size, int off, String target) {
        int lo = 0;
        int hi = size - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            String s = dexReadString(dex, size, off, mid);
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

    private static String dexReadString(byte[] dex, int size, int off, int idx) {
        if (idx < 0 || idx >= size || off + idx * 4 + 4 > dex.length) {
            return null;
        }
        int dataOff = dexU32(dex, off + idx * 4);
        if (dataOff < 0 || dataOff >= dex.length) {
            return null;
        }
        int[] uleb = new int[2];
        int p = dexReadUleb128(dex, dataOff, uleb);
        int end = p;
        while (end < dex.length && dex[end] != 0) {
            end++;
        }
        return new String(dex, p, end - p, StandardCharsets.UTF_8);
    }

    private static int dexReadUleb128(byte[] dex, int pos, int[] out) {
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

    private static int dexU16(byte[] dex, int off) {
        return (dex[off] & 0xFF) | ((dex[off + 1] & 0xFF) << 8);
    }

    private static int dexU32(byte[] dex, int off) {
        return (dex[off] & 0xFF)
                | ((dex[off + 1] & 0xFF) << 8)
                | ((dex[off + 2] & 0xFF) << 16)
                | ((dex[off + 3] & 0xFF) << 24);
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
                    HookEntry.logE("IntelliVoice AccessVerifier target method not uniquely resolved, skipping", null);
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
            Method target = resolveSummarizeOnDeviceMethod(binderCls, lpparam);
            if (target != null) {
                HookEntry.hookExactMethod(target, summarizeHook);
            } else {
                HookEntry.logE("IntelliVoice summarizeOnDevice target method not uniquely resolved, skipping", null);
            }
        } catch (Throwable t) {
            HookEntry.logE("IntelliVoice Binder hook init failed", t);
        }
    }
}
