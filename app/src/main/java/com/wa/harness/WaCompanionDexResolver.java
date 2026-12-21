package com.wa.harness;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Resolves obfuscated WhatsApp companion-pairing anchors structurally from classes.dex
 * and caches them per WhatsApp longVersionCode so no X.xxx names or DI IDs are hardcoded.
 */
public final class WaCompanionDexResolver {
    private static final String TAG = "WaCompanionDexResolver";
    private static final String PREFS_NAME = "wa_companion_dex_cache_v1";
    private static final int ACC_INTERFACE = 0x0200;

    private static volatile Anchors cachedAnchors;

    public static final class Anchors {
        public final String diRegistryClass;
        public final String scopeManagerClass;
        public final String scopeGetterMethod;
        public final String scopeIfaceClass;
        public final String scopeSetHelperClass;
        public final String scopeSetHelperMethod;
        public final String contributorIfaceClass;
        public final String contributorMethodName;
        public final int scopeManagerId;
        public final int contributorSetId;
        public final String xmppWriterIfaceClass;
        public final String workManagerImplClass;
        public final String workManagerGetInstanceMethod;

        Anchors(
                String diRegistryClass,
                String scopeManagerClass,
                String scopeGetterMethod,
                String scopeIfaceClass,
                String scopeSetHelperClass,
                String scopeSetHelperMethod,
                String contributorIfaceClass,
                String contributorMethodName,
                int scopeManagerId,
                int contributorSetId,
                String xmppWriterIfaceClass,
                String workManagerImplClass,
                String workManagerGetInstanceMethod) {
            this.diRegistryClass = diRegistryClass;
            this.scopeManagerClass = scopeManagerClass;
            this.scopeGetterMethod = scopeGetterMethod;
            this.scopeIfaceClass = scopeIfaceClass;
            this.scopeSetHelperClass = scopeSetHelperClass;
            this.scopeSetHelperMethod = scopeSetHelperMethod;
            this.contributorIfaceClass = contributorIfaceClass;
            this.contributorMethodName = contributorMethodName;
            this.scopeManagerId = scopeManagerId;
            this.contributorSetId = contributorSetId;
            this.xmppWriterIfaceClass = xmppWriterIfaceClass;
            this.workManagerImplClass = workManagerImplClass;
            this.workManagerGetInstanceMethod = workManagerGetInstanceMethod;
        }

        boolean isValid() {
            return notEmpty(diRegistryClass)
                    && notEmpty(scopeManagerClass)
                    && notEmpty(scopeGetterMethod)
                    && notEmpty(scopeIfaceClass)
                    && notEmpty(scopeSetHelperClass)
                    && notEmpty(scopeSetHelperMethod)
                    && notEmpty(contributorIfaceClass)
                    && notEmpty(contributorMethodName)
                    && contributorSetId >= 0
                    && notEmpty(xmppWriterIfaceClass)
                    && notEmpty(workManagerImplClass)
                    && notEmpty(workManagerGetInstanceMethod);
        }

        private static boolean notEmpty(String s) {
            return s != null && !s.isEmpty();
        }

        @Override
        public String toString() {
            return "diRegistry=" + diRegistryClass
                    + ", scopeManager=" + scopeManagerClass + "#" + scopeGetterMethod
                    + "(" + scopeManagerId + ")"
                    + ", scopeIface=" + scopeIfaceClass
                    + ", scopeSetHelper=" + scopeSetHelperClass + "#" + scopeSetHelperMethod
                    + "(" + contributorSetId + ")"
                    + ", contributorIface=" + contributorIfaceClass + "#" + contributorMethodName
                    + ", xmppWriterIface=" + xmppWriterIfaceClass
                    + ", workManagerImpl=" + workManagerImplClass + "#" + workManagerGetInstanceMethod;
        }
    }

    private WaCompanionDexResolver() {}

    public static synchronized Anchors resolve(ClassLoader waCl, WaRuntime.LogSink sink) {
        if (cachedAnchors != null && cachedAnchors.isValid()) {
            return cachedAnchors;
        }

        WaPackageLocator.WaPackageInfo pkgInfo = WaRuntime.get().getPkgInfo();
        Context hostCtx = WaRuntime.get().getHostContext();
        long versionCode = pkgInfo != null ? pkgInfo.longVersionCode : 0L;

        if (hostCtx != null && versionCode > 0L) {
            Anchors fromPrefs = loadFromPrefs(hostCtx, versionCode);
            if (fromPrefs != null && fromPrefs.isValid()) {
                cachedAnchors = fromPrefs;
                Log.i(TAG, "Loaded cached DEX anchors v=" + versionCode + ": " + fromPrefs);
                return fromPrefs;
            }
        }

        if (pkgInfo == null || pkgInfo.sourceDir == null) {
            Log.w(TAG, "Cannot resolve DEX anchors: pkgInfo/sourceDir missing");
            return null;
        }

        long startMs = System.currentTimeMillis();
        try {
            byte[] dexBytes = readEntryBytes(pkgInfo.sourceDir, "classes.dex");
            Anchors resolved = parseAndResolve(dexBytes, waCl);
            if (resolved == null || !resolved.isValid()) {
                Log.w(TAG, "Incomplete DEX anchor resolution: " + resolved);
                return null;
            }
            cachedAnchors = resolved;
            if (hostCtx != null && versionCode > 0L) {
                saveToPrefs(hostCtx, versionCode, resolved);
            }
            long elapsed = System.currentTimeMillis() - startMs;
            String msg = "Resolved DEX anchors in " + elapsed + "ms: " + resolved;
            Log.i(TAG, msg);
            if (sink != null) {
                sink.log("  " + msg);
            }
            return resolved;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to resolve DEX anchors", t);
            if (sink != null) {
                sink.log("  AVISO WaCompanionDexResolver falhou: " + t);
            }
            return null;
        }
    }

    private static Anchors parseAndResolve(byte[] data, ClassLoader waCl) {
        DexReader dex = new DexReader(data);

        String diRegistryDesc = null;
        String workManagerDesc = null;
        String workManagerGetMethod = null;
        String xmppWriterDesc = null;

        // First pass: collect Protobuf Builder subclasses and resolve unique top-level anchors.
        Map<String, Boolean> protoBuilders = new HashMap<>();
        Map<String, String> builderToMessageDesc = new HashMap<>();
        int[] contributorDefIndices = null;

        for (int ci = 0; ci < dex.classCount; ci++) {
            int cIdx = dex.classTypeIdx(ci);
            int acc = dex.classAccess(ci);
            int supIdx = dex.classSuperIdx(ci);
            int cdataOff = dex.classDataOff(ci);
            String desc = dex.types[cIdx];
            String supDesc = supIdx != -1 ? dex.types[supIdx] : "";

            if ("Lcom/google/protobuf/GeneratedMessageLite$Builder;".equals(supDesc)) {
                protoBuilders.put(desc, Boolean.TRUE);
            }
            if (cdataOff == 0) {
                continue;
            }

            ClassData cd = dex.readClassData(cdataOff);
            if ("Lcom/google/protobuf/GeneratedMessageLite$Builder;".equals(supDesc) && cd.directMethodCount > 0) {
                // Capture builder's <init> target message type if easy, fallback via runtime if needed.
                builderToMessageDesc.put(desc, supDesc);
            }

            if (diRegistryDesc == null && matchesDiRegistry(dex, cd)) {
                diRegistryDesc = desc;
            }

            if (workManagerDesc == null) {
                String wmMethod = matchWorkManagerImpl(dex, desc, cd);
                if (wmMethod != null) {
                    workManagerDesc = desc;
                    workManagerGetMethod = wmMethod;
                }
            }

            if (xmppWriterDesc == null && (acc & ACC_INTERFACE) != 0 && matchesXmppWriterIface(dex, cd)) {
                xmppWriterDesc = desc;
            }
        }

        if (diRegistryDesc == null || xmppWriterDesc == null || workManagerDesc == null) {
            Log.w(TAG, "Primary anchor miss: di=" + diRegistryDesc
                    + " xmpp=" + xmppWriterDesc + " wm=" + workManagerDesc);
            return null;
        }

        // Second pass: find single-method ClientPayload contributor interface.
        String contributorIfaceDesc = null;
        String contributorMethodName = null;
        int contributorMethodIdx = -1;

        for (int ci = 0; ci < dex.classCount; ci++) {
            int acc = dex.classAccess(ci);
            int cdataOff = dex.classDataOff(ci);
            if ((acc & ACC_INTERFACE) == 0 || cdataOff == 0) {
                continue;
            }
            ClassData cd = dex.readClassData(cdataOff);
            if (cd.virtualMethodCount != 1) {
                continue;
            }
            int mid = cd.virtualMethods[0];
            String[] params = dex.protoParams(dex.methodProtoIdx[mid]);
            String ret = dex.protoReturn(dex.methodProtoIdx[mid]);
            if (!"V".equals(ret) || params.length != 2) {
                continue;
            }
            if (!protoBuilders.containsKey(params[1])) {
                continue;
            }
            if (isClientPayloadBuilder(waCl, params[1])) {
                contributorIfaceDesc = dex.types[dex.classTypeIdx(ci)];
                contributorMethodName = dex.methodName(mid);
                contributorMethodIdx = mid;
                break;
            }
        }

        if (contributorIfaceDesc == null || contributorMethodIdx < 0) {
            Log.w(TAG, "Contributor interface not found");
            return null;
        }

        // Third pass: find ClientPayloadBuilder class calling contributorIface#contributorMethod,
        // and inspect its <init> + build method bytecode for scopeManager, scopeSetHelper, and IDs.
        String scopeManagerDesc = null;
        String scopeGetterMethod = null;
        String scopeIfaceDesc = null;
        String scopeSetHelperDesc = null;
        String scopeSetHelperMethod = null;
        int scopeManagerId = -1;
        int contributorSetId = -1;

        for (int ci = 0; ci < dex.classCount; ci++) {
            int cdataOff = dex.classDataOff(ci);
            if (cdataOff == 0) {
                continue;
            }
            ClassData cd = dex.readClassData(cdataOff);
            int buildCodeOff = 0;
            for (int i = 0; i < cd.virtualMethodCount; i++) {
                int codeOff = cd.virtualCodeOffs[i];
                if (codeOff != 0 && dex.codeInvokesMethod(codeOff, contributorMethodIdx)) {
                    buildCodeOff = codeOff;
                    break;
                }
            }
            if (buildCodeOff == 0) {
                continue;
            }

            BuildBytecodeResult buildInfo = inspectBuildMethod(dex, buildCodeOff);
            scopeSetHelperDesc = buildInfo.scopeSetHelperDesc;
            scopeSetHelperMethod = buildInfo.scopeSetHelperMethod;
            scopeIfaceDesc = buildInfo.scopeIfaceDesc;
            contributorSetId = buildInfo.contributorSetId;
            scopeManagerDesc = buildInfo.scopeManagerDesc;
            scopeGetterMethod = buildInfo.scopeGetterMethod;

            // Inspect <init> methods in this builder class to find diRegistry.getObject(scopeManagerId).
            for (int i = 0; i < cd.directMethodCount; i++) {
                int mid = cd.directMethods[i];
                if ("<init>".equals(dex.methodName(mid)) && cd.directCodeOffs[i] != 0) {
                    int foundId = inspectInitForScopeManagerId(dex, cd.directCodeOffs[i], diRegistryDesc);
                    if (foundId >= 0) {
                        scopeManagerId = foundId;
                        break;
                    }
                }
            }
            break;
        }

        // Fallback if <init> didn't inline the ID directly (probe happens at runtime if -1,
        // but we also check field access if needed).
        return new Anchors(
                descToJavaName(diRegistryDesc),
                descToJavaName(scopeManagerDesc),
                scopeGetterMethod,
                descToJavaName(scopeIfaceDesc),
                descToJavaName(scopeSetHelperDesc),
                scopeSetHelperMethod,
                descToJavaName(contributorIfaceDesc),
                contributorMethodName,
                scopeManagerId,
                contributorSetId,
                descToJavaName(xmppWriterDesc),
                descToJavaName(workManagerDesc),
                workManagerGetMethod);
    }

    private static boolean matchesDiRegistry(DexReader dex, ClassData cd) {
        boolean hasStaticChm = false;
        boolean hasIntToObj = false;
        boolean hasIntToSet = false;

        for (int f : cd.staticFields) {
            if ("Ljava/util/concurrent/ConcurrentHashMap;".equals(dex.fieldType(f))) {
                hasStaticChm = true;
                break;
            }
        }
        if (!hasStaticChm) {
            return false;
        }

        for (int m : cd.directMethods) {
            String[] params = dex.protoParams(dex.methodProtoIdx[m]);
            String ret = dex.protoReturn(dex.methodProtoIdx[m]);
            if (params.length == 1 && "I".equals(params[0])) {
                if ("Ljava/lang/Object;".equals(ret)) {
                    hasIntToObj = true;
                } else if ("Ljava/util/Set;".equals(ret)) {
                    hasIntToSet = true;
                }
            }
        }
        return hasIntToObj && hasIntToSet;
    }

    private static String matchWorkManagerImpl(DexReader dex, String desc, ClassData cd) {
        boolean hasWorkDb = false;
        boolean hasList = false;
        for (int f : cd.instanceFields) {
            String ft = dex.fieldType(f);
            if ("Landroidx/work/impl/WorkDatabase;".equals(ft)) {
                hasWorkDb = true;
            } else if ("Ljava/util/List;".equals(ft)) {
                hasList = true;
            }
        }
        if (!hasWorkDb || !hasList) {
            return null;
        }
        for (int m : cd.directMethods) {
            String[] params = dex.protoParams(dex.methodProtoIdx[m]);
            String ret = dex.protoReturn(dex.methodProtoIdx[m]);
            if (params.length == 1 && "Landroid/content/Context;".equals(params[0]) && desc.equals(ret)) {
                return dex.methodName(m);
            }
        }
        return null;
    }

    private static boolean matchesXmppWriterIface(DexReader dex, ClassData cd) {
        boolean hasMessageVoid = false;
        boolean hasNetworkVoid = false;
        for (int m : cd.virtualMethods) {
            String ret = dex.protoReturn(dex.methodProtoIdx[m]);
            if (!"V".equals(ret)) {
                continue;
            }
            String[] params = dex.protoParams(dex.methodProtoIdx[m]);
            if (params.length == 1) {
                if ("Landroid/os/Message;".equals(params[0])) {
                    hasMessageVoid = true;
                } else if ("Landroid/net/Network;".equals(params[0])) {
                    hasNetworkVoid = true;
                }
            }
        }
        return hasMessageVoid && hasNetworkVoid;
    }

    private static boolean isClientPayloadBuilder(ClassLoader waCl, String builderDesc) {
        if (waCl == null) {
            return true;
        }
        try {
            Class<?> builderCls = Class.forName(descToJavaName(builderDesc), false, waCl);
            for (java.lang.reflect.Constructor<?> c : builderCls.getDeclaredConstructors()) {
                // Usually GeneratedMessageLite$Builder zero-arg constructor builds against DEFAULT_INSTANCE.
                if (c.getParameterTypes().length == 0) {
                    c.setAccessible(true);
                    Object inst = c.newInstance();
                    java.lang.reflect.Field fInst = inst.getClass().getField("instance");
                    Object msg = fInst.get(inst);
                    if (msg != null) {
                        msg.getClass().getDeclaredField("devicePairingData_");
                        msg.getClass().getDeclaredField("userAgent_");
                        msg.getClass().getDeclaredField("webInfo_");
                        msg.getClass().getDeclaredField("oc_");
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static final class BuildBytecodeResult {
        String scopeSetHelperDesc;
        String scopeSetHelperMethod;
        String scopeIfaceDesc;
        int contributorSetId = -1;
        String scopeManagerDesc;
        String scopeGetterMethod;
    }

    private static BuildBytecodeResult inspectBuildMethod(DexReader dex, int codeOff) {
        BuildBytecodeResult out = new BuildBytecodeResult();
        short[] insns = dex.readInsns(codeOff);
        int[] regs = new int[32];
        boolean[] hasConst = new boolean[32];

        for (int pc = 0; pc < insns.length; ) {
            int word = insns[pc] & 0xFFFF;
            int op = word & 0xFF;
            int step = insnLength(insns, pc);

            if (op == 0x12) { // const/4 vA, #+B
                int vA = (word >> 8) & 0x0F;
                int val = (word >> 12) & 0x0F;
                if (val >= 8) {
                    val -= 16;
                }
                if (vA < regs.length) {
                    regs[vA] = val;
                    hasConst[vA] = true;
                }
            } else if (op == 0x13 && pc + 1 < insns.length) { // const/16 vAA, #+BBBB
                int vA = (word >> 8) & 0xFF;
                int val = insns[pc + 1]; // sign-extended short
                if (vA < regs.length) {
                    regs[vA] = val;
                    hasConst[vA] = true;
                }
            } else if (op == 0x14 && pc + 2 < insns.length) { // const vAA, #+BBBBBBBB
                int vA = (word >> 8) & 0xFF;
                int val = (insns[pc + 1] & 0xFFFF) | ((insns[pc + 2] & 0xFFFF) << 16);
                if (vA < regs.length) {
                    regs[vA] = val;
                    hasConst[vA] = true;
                }
            } else if (op == 0x01) { // move vA, vB
                int vA = (word >> 8) & 0x0F;
                int vB = (word >> 12) & 0x0F;
                if (vA < regs.length && vB < regs.length) {
                    regs[vA] = regs[vB];
                    hasConst[vA] = hasConst[vB];
                }
            } else if ((op == 0x71 || op == 0x77) && pc + 2 < insns.length) {
                // invoke-static or invoke-static/range
                int mid = insns[pc + 1] & 0xFFFF;
                String[] params = dex.protoParams(dex.methodProtoIdx[mid]);
                String ret = dex.protoReturn(dex.methodProtoIdx[mid]);
                if ("Ljava/util/Set;".equals(ret)
                        && params.length == 2
                        && params[0].startsWith("LX/")
                        && "I".equals(params[1])) {
                    out.scopeSetHelperDesc = dex.methodClass(mid);
                    out.scopeSetHelperMethod = dex.methodName(mid);
                    out.scopeIfaceDesc = params[0];
                    if (op == 0x71) {
                        int argCount = (word >> 12) & 0x0F;
                        if (argCount >= 2) {
                            int regD = (insns[pc + 2] >> 4) & 0x0F;
                            if (regD < regs.length && hasConst[regD]) {
                                out.contributorSetId = regs[regD];
                            }
                        }
                    } else {
                        int firstReg = insns[pc + 2] & 0xFFFF;
                        int reg2 = firstReg + 1;
                        if (reg2 < regs.length && hasConst[reg2]) {
                            out.contributorSetId = regs[reg2];
                        }
                    }
                }
            }

            pc += step;
        }

        // Second walk once scopeIfaceDesc is known to find the zero-arg getter returning scopeIfaceDesc.
        if (out.scopeIfaceDesc != null) {
            for (int pc = 0; pc < insns.length; ) {
                int word = insns[pc] & 0xFFFF;
                int op = word & 0xFF;
                int step = insnLength(insns, pc);
                if ((op == 0x6e || op == 0x72 || op == 0x74 || op == 0x78) && pc + 1 < insns.length) {
                    int mid = insns[pc + 1] & 0xFFFF;
                    String[] params = dex.protoParams(dex.methodProtoIdx[mid]);
                    String ret = dex.protoReturn(dex.methodProtoIdx[mid]);
                    if (params.length == 0 && out.scopeIfaceDesc.equals(ret)) {
                        out.scopeManagerDesc = dex.methodClass(mid);
                        out.scopeGetterMethod = dex.methodName(mid);
                        break;
                    }
                }
                pc += step;
            }
        }
        return out;
    }

    private static int inspectInitForScopeManagerId(DexReader dex, int codeOff, String diRegistryDesc) {
        short[] insns = dex.readInsns(codeOff);
        int[] regs = new int[32];
        boolean[] hasConst = new boolean[32];

        for (int pc = 0; pc < insns.length; ) {
            int word = insns[pc] & 0xFFFF;
            int op = word & 0xFF;
            int step = insnLength(insns, pc);

            if (op == 0x12) {
                int vA = (word >> 8) & 0x0F;
                int val = (word >> 12) & 0x0F;
                if (val >= 8) {
                    val -= 16;
                }
                if (vA < regs.length) {
                    regs[vA] = val;
                    hasConst[vA] = true;
                }
            } else if (op == 0x13 && pc + 1 < insns.length) {
                int vA = (word >> 8) & 0xFF;
                int val = insns[pc + 1];
                if (vA < regs.length) {
                    regs[vA] = val;
                    hasConst[vA] = true;
                }
            } else if (op == 0x14 && pc + 2 < insns.length) {
                int vA = (word >> 8) & 0xFF;
                int val = (insns[pc + 1] & 0xFFFF) | ((insns[pc + 2] & 0xFFFF) << 16);
                if (vA < regs.length) {
                    regs[vA] = val;
                    hasConst[vA] = true;
                }
            } else if (op == 0x01) {
                int vA = (word >> 8) & 0x0F;
                int vB = (word >> 12) & 0x0F;
                if (vA < regs.length && vB < regs.length) {
                    regs[vA] = regs[vB];
                    hasConst[vA] = hasConst[vB];
                }
            } else if ((op == 0x71 || op == 0x77) && pc + 2 < insns.length) {
                int mid = insns[pc + 1] & 0xFFFF;
                if (diRegistryDesc.equals(dex.methodClass(mid))) {
                    String[] params = dex.protoParams(dex.methodProtoIdx[mid]);
                    String ret = dex.protoReturn(dex.methodProtoIdx[mid]);
                    if (params.length == 1 && "I".equals(params[0]) && !"Ljava/util/Set;".equals(ret)) {
                        int argReg = (op == 0x71)
                                ? (insns[pc + 2] & 0x0F)
                                : (insns[pc + 2] & 0xFFFF);
                        if (argReg < regs.length && hasConst[argReg]) {
                            return regs[argReg];
                        }
                    }
                }
            }

            pc += step;
        }
        return -1;
    }

    /**
     * Exact Dalvik instruction unit (16-bit code-unit) length lookup.
     */
    private static int insnLength(short[] insns, int pc) {
        int word = insns[pc] & 0xFFFF;
        int op = word & 0xFF;
        // Handle data payloads encoded under opcode 0x00.
        if (word == 0x0100 && pc + 1 < insns.length) { // packed-switch-payload
            int size = insns[pc + 1] & 0xFFFF;
            return 4 + size * 2;
        }
        if (word == 0x0200 && pc + 1 < insns.length) { // sparse-switch-payload
            int size = insns[pc + 1] & 0xFFFF;
            return 2 + size * 4;
        }
        if (word == 0x0300 && pc + 3 < insns.length) { // fill-array-data-payload
            int elemWidth = insns[pc + 1] & 0xFFFF;
            int size = (insns[pc + 2] & 0xFFFF) | ((insns[pc + 3] & 0xFFFF) << 16);
            return 4 + (size * elemWidth + 1) / 2;
        }

        if (op == 0x00 || op == 0x01 || op == 0x04 || op == 0x07
                || (op >= 0x0a && op <= 0x12)
                || op == 0x1d || op == 0x1e || op == 0x21
                || op == 0x27 || op == 0x28
                || (op >= 0x3e && op <= 0x43)
                || (op >= 0x73 && op <= 0x73)
                || (op >= 0x7b && op <= 0x8f)
                || (op >= 0xb0 && op <= 0xcf)) {
            return 1;
        }
        if (op == 0x02 || op == 0x05 || op == 0x08 || op == 0x13 || op == 0x15
                || op == 0x16 || op == 0x19 || op == 0x1a || op == 0x1c
                || op == 0x1f || op == 0x20 || op == 0x22 || op == 0x23
                || op == 0x29 || (op >= 0x2d && op <= 0x3d)
                || (op >= 0x44 && op <= 0x6d)
                || (op >= 0x90 && op <= 0xaf)
                || (op >= 0xd0 && op <= 0xe2)) {
            return 2;
        }
        if (op == 0x03 || op == 0x06 || op == 0x09 || op == 0x14 || op == 0x17
                || op == 0x1b || op == 0x24 || op == 0x25 || op == 0x26
                || (op >= 0x2a && op <= 0x2c)
                || (op >= 0x6e && op <= 0x72)
                || (op >= 0x74 && op <= 0x78)
                || (op >= 0xfa && op <= 0xfb)) {
            return 3;
        }
        if (op == 0xfc || op == 0xfd) { // invoke-custom / invoke-custom/range
            return 3;
        }
        if (op == 0x18) { // const-wide vAA, #+64bit
            return 5;
        }
        if (op >= 0xfe) {
            return 2;
        }
        return 1;
    }

    private static String descToJavaName(String desc) {
        if (desc == null || desc.length() < 3 || desc.charAt(0) != 'L' || desc.charAt(desc.length() - 1) != ';') {
            return desc;
        }
        return desc.substring(1, desc.length() - 1).replace('/', '.');
    }

    private static byte[] readEntryBytes(String apkPath, String entryName) throws IOException {
        try (ZipFile zip = new ZipFile(apkPath)) {
            ZipEntry entry = zip.getEntry(entryName);
            if (entry == null) {
                throw new IOException("Missing " + entryName + " in " + apkPath);
            }
            try (InputStream is = zip.getInputStream(entry);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(entry.getSize(), 65536))) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = is.read(buf)) != -1) {
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        }
    }

    private static Anchors loadFromPrefs(Context ctx, long versionCode) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            if (sp.getLong("version_code", -1L) != versionCode) {
                return null;
            }
            return new Anchors(
                    sp.getString("diRegistryClass", null),
                    sp.getString("scopeManagerClass", null),
                    sp.getString("scopeGetterMethod", null),
                    sp.getString("scopeIfaceClass", null),
                    sp.getString("scopeSetHelperClass", null),
                    sp.getString("scopeSetHelperMethod", null),
                    sp.getString("contributorIfaceClass", null),
                    sp.getString("contributorMethodName", null),
                    sp.getInt("scopeManagerId", -1),
                    sp.getInt("contributorSetId", -1),
                    sp.getString("xmppWriterIfaceClass", null),
                    sp.getString("workManagerImplClass", null),
                    sp.getString("workManagerGetInstanceMethod", null));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void saveToPrefs(Context ctx, long versionCode, Anchors a) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
            sp.edit()
                    .putLong("version_code", versionCode)
                    .putString("diRegistryClass", a.diRegistryClass)
                    .putString("scopeManagerClass", a.scopeManagerClass)
                    .putString("scopeGetterMethod", a.scopeGetterMethod)
                    .putString("scopeIfaceClass", a.scopeIfaceClass)
                    .putString("scopeSetHelperClass", a.scopeSetHelperClass)
                    .putString("scopeSetHelperMethod", a.scopeSetHelperMethod)
                    .putString("contributorIfaceClass", a.contributorIfaceClass)
                    .putString("contributorMethodName", a.contributorMethodName)
                    .putInt("scopeManagerId", a.scopeManagerId)
                    .putInt("contributorSetId", a.contributorSetId)
                    .putString("xmppWriterIfaceClass", a.xmppWriterIfaceClass)
                    .putString("workManagerImplClass", a.workManagerImplClass)
                    .putString("workManagerGetInstanceMethod", a.workManagerGetInstanceMethod)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    private static final class ClassData {
        final int[] staticFields;
        final int[] instanceFields;
        final int[] directMethods;
        final int[] directCodeOffs;
        final int[] virtualMethods;
        final int[] virtualCodeOffs;
        final int directMethodCount;
        final int virtualMethodCount;

        ClassData(
                int[] staticFields,
                int[] instanceFields,
                int[] directMethods,
                int[] directCodeOffs,
                int[] virtualMethods,
                int[] virtualCodeOffs) {
            this.staticFields = staticFields;
            this.instanceFields = instanceFields;
            this.directMethods = directMethods;
            this.directCodeOffs = directCodeOffs;
            this.virtualMethods = virtualMethods;
            this.virtualCodeOffs = virtualCodeOffs;
            this.directMethodCount = directMethods.length;
            this.virtualMethodCount = virtualMethods.length;
        }
    }

    /**
     * Minimal zero-dependency little-endian DEX structural reader.
     */
    private static final class DexReader {
        private final byte[] data;
        private final ByteBuffer bb;
        final String[] strings;
        final String[] types;
        final int[] protoReturnIdx;
        final int[] protoParamsOff;
        final int[] fieldTypeIdx;
        final int[] methodClassIdx;
        final int[] methodProtoIdx;
        final int[] methodNameIdx;
        final int classCount;
        final int classDefsOff;

        DexReader(byte[] data) {
            this.data = data;
            this.bb = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);

            int strCount = bb.getInt(56);
            int strOff = bb.getInt(60);
            int typeCount = bb.getInt(64);
            int typeOff = bb.getInt(68);
            int protoCount = bb.getInt(72);
            int protoOff = bb.getInt(76);
            int fieldCount = bb.getInt(80);
            int fieldOff = bb.getInt(84);
            int methodCount = bb.getInt(88);
            int methodOff = bb.getInt(92);
            this.classCount = bb.getInt(96);
            this.classDefsOff = bb.getInt(100);

            this.strings = new String[strCount];
            for (int i = 0; i < strCount; i++) {
                int sOff = bb.getInt(strOff + i * 4);
                int p = skipUleb(sOff);
                int end = p;
                while (end < data.length && data[end] != 0) {
                    end++;
                }
                strings[i] = new String(data, p, end - p, StandardCharsets.UTF_8);
            }

            this.types = new String[typeCount];
            for (int i = 0; i < typeCount; i++) {
                types[i] = strings[bb.getInt(typeOff + i * 4)];
            }

            this.protoReturnIdx = new int[protoCount];
            this.protoParamsOff = new int[protoCount];
            for (int i = 0; i < protoCount; i++) {
                int base = protoOff + i * 12;
                protoReturnIdx[i] = bb.getInt(base + 4);
                protoParamsOff[i] = bb.getInt(base + 8);
            }

            this.fieldTypeIdx = new int[fieldCount];
            for (int i = 0; i < fieldCount; i++) {
                fieldTypeIdx[i] = bb.getShort(fieldOff + i * 8 + 2) & 0xFFFF;
            }

            this.methodClassIdx = new int[methodCount];
            this.methodProtoIdx = new int[methodCount];
            this.methodNameIdx = new int[methodCount];
            for (int i = 0; i < methodCount; i++) {
                int base = methodOff + i * 8;
                methodClassIdx[i] = bb.getShort(base) & 0xFFFF;
                methodProtoIdx[i] = bb.getShort(base + 2) & 0xFFFF;
                methodNameIdx[i] = bb.getInt(base + 4);
            }
        }

        int classTypeIdx(int ci) {
            return bb.getInt(classDefsOff + ci * 32);
        }

        int classAccess(int ci) {
            return bb.getInt(classDefsOff + ci * 32 + 4);
        }

        int classSuperIdx(int ci) {
            return bb.getInt(classDefsOff + ci * 32 + 8);
        }

        int classDataOff(int ci) {
            return bb.getInt(classDefsOff + ci * 32 + 24);
        }

        String fieldType(int fid) {
            return types[fieldTypeIdx[fid]];
        }

        String methodClass(int mid) {
            return types[methodClassIdx[mid]];
        }

        String methodName(int mid) {
            return strings[methodNameIdx[mid]];
        }

        String protoReturn(int pid) {
            return types[protoReturnIdx[pid]];
        }

        String[] protoParams(int pid) {
            int pOff = protoParamsOff[pid];
            if (pOff == 0) {
                return new String[0];
            }
            int count = bb.getInt(pOff);
            String[] res = new String[count];
            for (int i = 0; i < count; i++) {
                res[i] = types[bb.getShort(pOff + 4 + i * 2) & 0xFFFF];
            }
            return res;
        }

        ClassData readClassData(int off) {
            int[] pos = new int[]{off};
            int sfCount = readUleb(pos);
            int ifCount = readUleb(pos);
            int dmCount = readUleb(pos);
            int vmCount = readUleb(pos);

            int[] sFields = new int[sfCount];
            int idx = 0;
            for (int i = 0; i < sfCount; i++) {
                idx += readUleb(pos);
                readUleb(pos);
                sFields[i] = idx;
            }

            int[] iFields = new int[ifCount];
            idx = 0;
            for (int i = 0; i < ifCount; i++) {
                idx += readUleb(pos);
                readUleb(pos);
                iFields[i] = idx;
            }

            int[] dMethods = new int[dmCount];
            int[] dCodes = new int[dmCount];
            idx = 0;
            for (int i = 0; i < dmCount; i++) {
                idx += readUleb(pos);
                readUleb(pos);
                int codeOff = readUleb(pos);
                dMethods[i] = idx;
                dCodes[i] = codeOff;
            }

            int[] vMethods = new int[vmCount];
            int[] vCodes = new int[vmCount];
            idx = 0;
            for (int i = 0; i < vmCount; i++) {
                idx += readUleb(pos);
                readUleb(pos);
                int codeOff = readUleb(pos);
                vMethods[i] = idx;
                vCodes[i] = codeOff;
            }

            return new ClassData(sFields, iFields, dMethods, dCodes, vMethods, vCodes);
        }

        short[] readInsns(int codeOff) {
            int size = bb.getInt(codeOff + 12);
            short[] insns = new short[size];
            int base = codeOff + 16;
            for (int i = 0; i < size; i++) {
                insns[i] = bb.getShort(base + i * 2);
            }
            return insns;
        }

        boolean codeInvokesMethod(int codeOff, int targetMethodIdx) {
            short[] insns = readInsns(codeOff);
            for (int pc = 0; pc < insns.length; ) {
                int op = insns[pc] & 0xFF;
                int step = insnLength(insns, pc);
                if ((op == 0x72 || op == 0x78) && pc + 1 < insns.length) {
                    if ((insns[pc + 1] & 0xFFFF) == targetMethodIdx) {
                        return true;
                    }
                }
                pc += step;
            }
            return false;
        }

        private int skipUleb(int p) {
            while ((data[p++] & 0x80) != 0) {
                // Consume ULEB128 string length prefix.
            }
            return p;
        }

        private int readUleb(int[] pos) {
            int p = pos[0];
            int result = 0;
            int shift = 0;
            while (true) {
                int b = data[p++] & 0xFF;
                result |= (b & 0x7F) << shift;
                if ((b & 0x80) == 0) {
                    pos[0] = p;
                    return result;
                }
                shift += 7;
            }
        }
    }
}
