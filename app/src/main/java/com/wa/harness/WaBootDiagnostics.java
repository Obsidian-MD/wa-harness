package com.wa.harness;

import android.content.Context;
import android.os.Build;
import android.util.Log;

import dalvik.system.PathClassLoader;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Boot diagnostics, run from the recovery panel:
 * 1. Read-only discovery of com.whatsapp (base.apk + splits)
 * 2. NativeBridge initialization
 * 3. Isolated sandbox + AssetManager/Resources + 16-DEX PathClassLoader + WaContext
 * 4. Reflection check of key WhatsApp DEX classes
 * 5. libsuperpack.so load + AssetDecompressor usability check
 * 6. Superpack decompression of libs.so + libwhatsapp.so load + getJNICodeVersion()
 * 7. /proc/self/maps inspection
 */
public final class WaBootDiagnostics {
    private static final String TAG = "WaHarness";

    public interface Listener {
        void onLine(String line);
        void onFinished(boolean success, String fullReport);
    }

    private static final String[] TARGET_CLASSES = {
            "com.whatsapp.AppShell",
            "com.whatsapp.app.shell.WaAppComponentFactory",
            "com.whatsapp.Main",
            "com.whatsapp.home.ui.HomeActivity",
            "com.whatsapp.Conversation",
            "com.whatsapp.ui.wds.components.WDSComponentInflater",
            "com.whatsapp.infra.nativelibloader.WhatsAppLibLoader",
            "com.facebook.superpack.AssetDecompressor"
    };

    private WaBootDiagnostics() {}

    public static void runAsync(Context hostContext, Listener listener) {
        Thread worker = new Thread(() -> runSync(hostContext.getApplicationContext(), listener), "wa-boot-diag");
        worker.start();
    }

    private static void emit(File reportFile, StringBuilder report, Listener listener, String msg) {
        Log.w(TAG, msg);
        report.append(msg).append('\n');
        if (reportFile != null) {
            try (FileOutputStream fos = new FileOutputStream(reportFile, true)) {
                fos.write((msg + "\n").getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
        if (listener != null) {
            listener.onLine(msg);
        }
    }

    private static String stackTraceOf(Throwable t) {
        StringWriter sw = new StringWriter();
        t.printStackTrace(new PrintWriter(sw));
        return sw.toString();
    }

    private static void runSync(Context hostContext, Listener listener) {
        StringBuilder report = new StringBuilder();
        File reportFile = new File(hostContext.getFilesDir(), "boot_diagnostics.txt");
        if (reportFile.exists()) {
            // Reset the report file at the start of each run.
            //noinspection ResultOfMethodCallIgnored
            reportFile.delete();
        }
        boolean overallSuccess = true;

        emit(reportFile, report, listener, "=== WA Harness — diagnóstico de boot ===");
        emit(reportFile, report, listener, "Device: " + Build.MANUFACTURER + " " + Build.MODEL
                + " | Android " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
        emit(reportFile, report, listener, "Host pkg: " + hostContext.getPackageName());

        try {
            // Step 1: Package discovery
            emit(reportFile, report, listener, "\n[1/7] Descoberta de com.whatsapp via PackageManager...");
            WaPackageLocator.WaPackageInfo pkgInfo = WaPackageLocator.locate(hostContext);
            emit(reportFile, report, listener, "  versionName=" + pkgInfo.versionName
                    + " versionCode=" + pkgInfo.longVersionCode
                    + " flags=0x" + Integer.toHexString(pkgInfo.flags));
            emit(reportFile, report, listener, "  sourceDir=" + pkgInfo.sourceDir
                    + " readable=" + new File(pkgInfo.sourceDir).canRead());
            emit(reportFile, report, listener, "  abiSplit=" + pkgInfo.abiSplitPath
                    + (pkgInfo.abiSplitPath != null ? " readable=" + new File(pkgInfo.abiSplitPath).canRead() : ""));
            emit(reportFile, report, listener, "  densitySplit=" + pkgInfo.densitySplitPath);
            emit(reportFile, report, listener, "  i18nSplits=" + pkgInfo.i18nSplitPaths);

            // Step 2: Native bridge init
            emit(reportFile, report, listener, "\n[2/7] Inicializando libwa_harness.so...");
            File sandboxRoot = new File(hostContext.getFilesDir(), "wa_sandbox");
            if (!sandboxRoot.exists() && !sandboxRoot.mkdirs()) {
                throw new IllegalStateException("Nao foi possivel criar sandbox: " + sandboxRoot);
            }
            NativeBridge.ensureLoaded();
            String harnessVer = NativeBridge.nativeInit(
                    sandboxRoot.getAbsolutePath(),
                    pkgInfo.sourceDir,
                    pkgInfo.splitSourceDirs
            );
            emit(reportFile, report, listener, "  NativeBridge OK: " + harnessVer);

            // Step 3: Assets + 16 DEXs PathClassLoader + bridgeLoader + WaContext
            emit(reportFile, report, listener, "\n[3/7] Montando AssetManager, PathClassLoader (16 DEXs) e WaContext...");
            WaAssetLoader assetLoader = WaAssetLoader.create(hostContext, pkgInfo);
            for (String m : assetLoader.getMountedPaths()) {
                emit(reportFile, report, listener, "  asset mounted: " + m);
            }
            WaAssetLoader.AssetHead depsHead = assetLoader.readAssetTextHead("native_deps.txt", 3);
            emit(reportFile, report, listener, "  assets/native_deps.txt lines=" + depsHead.totalLines
                    + " sample=" + depsHead.sampleLines);

            File libsSpoDir = new File(sandboxRoot, "files/decompressed/libs.spo");
            if (!libsSpoDir.exists() && !libsSpoDir.mkdirs()) {
                throw new IllegalStateException("Nao foi possivel criar libs.spo dir: " + libsSpoDir);
            }

            String libSearchPath = buildLibrarySearchPath(
                    pkgInfo,
                    libsSpoDir.getAbsolutePath(),
                    hostContext.getApplicationInfo().nativeLibraryDir
            );
            emit(reportFile, report, listener, "  librarySearchPath=" + libSearchPath);

            // Load WhatsApp APKs + Host APK in the same PathClassLoader so GuestNativeLoader
            // shares the exact defining ClassLoader and linker namespace with AssetDecompressor
            // and WhatsAppLibLoader (required for exported Java_* JNI symbols).
            String combinedDexPath = pkgInfo.sourceDir + File.pathSeparator + hostContext.getPackageCodePath();
            PathClassLoader waClassLoader = new PathClassLoader(
                    combinedDexPath,
                    libSearchPath,
                    hostContext.getClassLoader().getParent()
            );
            Class<?> guestNativeLoaderCls = Class.forName(
                    "com.wa.harness.GuestNativeLoader", true, waClassLoader);
            Method guestLoadMethod = guestNativeLoaderCls.getDeclaredMethod("load", String.class);

            WaContext waContext = new WaContext(hostContext, pkgInfo, waClassLoader, assetLoader, sandboxRoot);
            emit(reportFile, report, listener, "  WaContext pronto: pkg=" + waContext.getPackageName()
                    + " dataDir=" + waContext.getDataDir().getAbsolutePath());

            // Step 4: DEX class resolution
            emit(reportFile, report, listener, "\n[4/7] Validando classes nos 16 DEXs...");
            int resolvedCount = 0;
            for (String className : TARGET_CLASSES) {
                try {
                    Class<?> cls = Class.forName(className, false, waClassLoader);
                    resolvedCount++;
                    emit(reportFile, report, listener, "  OK  " + cls.getName());
                } catch (Throwable t) {
                    overallSuccess = false;
                    emit(reportFile, report, listener, "  ERR " + className + " -> " + t);
                }
            }
            emit(reportFile, report, listener, "  Classes resolvidas: " + resolvedCount + "/" + TARGET_CLASSES.length);

            // Step 5: Load libsuperpack.so & test AssetDecompressor
            emit(reportFile, report, listener, "\n[5/7] Carregando libsuperpack.so e validando AssetDecompressor...");
            Class<?> assetDecompressorCls = Class.forName("com.facebook.superpack.AssetDecompressor", true, waClassLoader);
            String superpackTarget = resolveSuperpackZipPath(pkgInfo);
            emit(reportFile, report, listener, "  superpackTarget=" + superpackTarget);

            boolean superpackLoaded = loadNativeLibViaBridge(guestLoadMethod, superpackTarget, reportFile, report, listener);
            if (superpackLoaded) {
                Method getArch = assetDecompressorCls.getDeclaredMethod("get_architecture");
                int arch = (Integer) getArch.invoke(null);
                Method testUsable = assetDecompressorCls.getDeclaredMethod("testDecompressorLibraryUsable", byte[].class);
                byte[] magic = new byte[3];
                testUsable.invoke(null, (Object) magic);
                emit(reportFile, report, listener, "  AssetDecompressor OK: arch=" + arch
                        + " magic={" + magic[0] + "," + magic[1] + "," + magic[2] + "} ("
                        + new String(magic, StandardCharsets.US_ASCII) + ")");
            } else {
                overallSuccess = false;
            }

            // Step 6: Decompress libs.so & load libwhatsapp.so
            emit(reportFile, report, listener, "\n[6/7] Descomprimindo libs.so (Superpack) e testando libwhatsapp.so...");
            if (superpackLoaded) {
                boolean decompressed = tryDecompressSuperpackLibs(
                        pkgInfo, libsSpoDir, assetDecompressorCls, reportFile, report, listener);
                if (decompressed) {
                    boolean waLoaded = tryLoadLibWhatsApp(
                            assetLoader, libsSpoDir, waClassLoader, guestLoadMethod, reportFile, report, listener);
                    if (!waLoaded) {
                        overallSuccess = false;
                    }
                } else {
                    overallSuccess = false;
                }
            }

            // Step 7: /proc/self/maps snapshot
            emit(reportFile, report, listener, "\n[7/7] Snapshot /proc/self/maps (filtro='lib')...");
            String maps = NativeBridge.nativeScanMaps("lib");
            String[] lines = maps.split("\n");
            int shown = 0;
            for (String l : lines) {
                if (l.contains("wa_harness") || l.contains("superpack") || l.contains("whatsapp")
                        || l.contains("libs.spo") || l.startsWith("[maps summary]")) {
                    emit(reportFile, report, listener, "  " + l);
                    shown++;
                }
            }
            emit(reportFile, report, listener, "  (Total de linhas filtradas exibidas: " + shown + " / " + lines.length + ")");

        } catch (Throwable t) {
            overallSuccess = false;
            emit(reportFile, report, listener, "\nFALHA FATAL NO DIAGNÓSTICO:\n" + stackTraceOf(t));
        }

        emit(reportFile, report, listener, "\n=== FIM DIAGNÓSTICO (status=" + (overallSuccess ? "PASS" : "CHECK_LOGS") + ") ===");
        String finalReport = report.toString();
        if (listener != null) {
            listener.onFinished(overallSuccess, finalReport);
        }
    }

    private static String buildLibrarySearchPath(
            WaPackageLocator.WaPackageInfo pkgInfo,
            String libsSpoPath,
            String hostNativeLibDir) {
        List<String> dirs = new ArrayList<>();
        if (pkgInfo.abiSplitPath != null) {
            dirs.add(pkgInfo.abiSplitPath + "!/lib/" + WaAbi.current());
        }
        if (pkgInfo.sourceDir != null) {
            dirs.add(pkgInfo.sourceDir + "!/lib/" + WaAbi.current());
        }
        dirs.add(libsSpoPath);
        if (pkgInfo.nativeLibraryDir != null) {
            dirs.add(pkgInfo.nativeLibraryDir);
        }
        if (hostNativeLibDir != null) {
            dirs.add(hostNativeLibDir);
        }
        return String.join(File.pathSeparator, dirs);
    }

    private static String resolveSuperpackZipPath(WaPackageLocator.WaPackageInfo pkgInfo) {
        if (pkgInfo.abiSplitPath != null) {
            return pkgInfo.abiSplitPath + "!/lib/" + WaAbi.current() + "/libsuperpack.so";
        }
        if (pkgInfo.nativeLibraryDir != null) {
            File direct = new File(pkgInfo.nativeLibraryDir, "libsuperpack.so");
            if (direct.exists()) {
                return direct.getAbsolutePath();
            }
        }
        return pkgInfo.sourceDir + "!/lib/" + WaAbi.current() + "/libsuperpack.so";
    }

    private static boolean loadNativeLibViaBridge(
            Method guestLoadMethod,
            String path,
            File reportFile,
            StringBuilder report,
            Listener listener) {
        try {
            guestLoadMethod.invoke(null, path);
            emit(reportFile, report, listener, "  System.load (bridge) OK: " + path);
            return true;
        } catch (Throwable t) {
            emit(reportFile, report, listener, "  System.load (bridge) FALHOU para " + path + ": " + t.getCause());
            return false;
        }
    }

    private static boolean tryDecompressSuperpackLibs(
            WaPackageLocator.WaPackageInfo pkgInfo,
            File libsSpoDir,
            Class<?> assetDecompressorCls,
            File reportFile,
            StringBuilder report,
            Listener listener) {
        File waSo = new File(libsSpoDir, "libwhatsapp.so");
        if (waSo.exists() && waSo.length() > 0) {
            emit(reportFile, report, listener, "  Cache libs.spo ja existe (libwhatsapp.so=" + waSo.length() + " B)");
            return true;
        }

        String libsSoZipPath = (pkgInfo.abiSplitPath != null)
                ? pkgInfo.abiSplitPath + "!/lib/" + WaAbi.current() + "/libs.so"
                : pkgInfo.sourceDir + "!/lib/" + WaAbi.current() + "/libs.so";

        String[] candidates = new String[] {"libs.so", libsSoZipPath};
        for (String targetSo : candidates) {
            try {
                Method decompressFromSo = assetDecompressorCls.getDeclaredMethod(
                        "decompress_from_so", String.class, String.class, String.class);
                String[] extracted = (String[]) decompressFromSo.invoke(
                        null, targetSo, "spo", libsSpoDir.getAbsolutePath());
                emit(reportFile, report, listener, "  decompress_from_so(" + targetSo + ") extraiu "
                        + (extracted != null ? extracted.length : 0) + " arquivos");
                if (waSo.exists()) {
                    return true;
                }
            } catch (Throwable err) {
                emit(reportFile, report, listener, "  decompress_from_so(" + targetSo + ") falhou: "
                        + (err.getCause() != null ? err.getCause() : err));
            }
        }

        try {
            Method decompressRange = assetDecompressorCls.getDeclaredMethod(
                    "decompress_range_from_so",
                    String.class, String.class, String.class, int.class, int.class);
            String[] extracted = (String[]) decompressRange.invoke(
                    null, "libs.so", "spo", libsSpoDir.getAbsolutePath(), 0, 84);
            emit(reportFile, report, listener, "  decompress_range_from_so extraiu "
                    + (extracted != null ? extracted.length : 0) + " arquivos");
            return waSo.exists();
        } catch (Throwable err) {
            emit(reportFile, report, listener, "  ERRO decompress Superpack:\n" + stackTraceOf(err));
            return false;
        }
    }

    private static boolean tryLoadLibWhatsApp(
            WaAssetLoader assetLoader,
            File libsSpoDir,
            ClassLoader waClassLoader,
            Method guestLoadMethod,
            File reportFile,
            StringBuilder report,
            Listener listener) {
        try {
            List<String> loadOrder = resolveDependencyOrder(assetLoader, "whatsapp");
            emit(reportFile, report, listener, "  Ordem de carga para whatsapp (" + loadOrder.size() + " libs): " + loadOrder);

            Set<String> loadedShortNames = new HashSet<>();
            installNativeLoaderDelegateProxy(
                    waClassLoader, libsSpoDir, guestLoadMethod, loadedShortNames, reportFile, report, listener);

            for (String shortName : loadOrder) {
                File soFile = new File(libsSpoDir, "lib" + shortName + ".so");
                if (soFile.exists()) {
                    // Mark before calling System.load so re-entrant NativeLoader.loadLibrary() inside JNI_OnLoad returns true.
                    loadedShortNames.add(shortName);
                    guestLoadMethod.invoke(null, soFile.getAbsolutePath());
                    emit(reportFile, report, listener, "    loaded " + soFile.getName());
                } else {
                    emit(reportFile, report, listener, "    skip (sistema ou ausente em libs.spo): lib" + shortName + ".so");
                }
            }

            Class<?> libLoaderCls = Class.forName(
                    "com.whatsapp.infra.nativelibloader.WhatsAppLibLoader", true, waClassLoader);
            Method getJniVer = libLoaderCls.getDeclaredMethod("getJNICodeVersion");
            getJniVer.setAccessible(true);
            String jniVersion = (String) getJniVer.invoke(null);

            Method testLib = libLoaderCls.getDeclaredMethod("testLibraryUsable", byte[].class);
            testLib.setAccessible(true);
            byte[] magic = new byte[3];
            testLib.invoke(null, (Object) magic);

            emit(reportFile, report, listener, "  WhatsAppLibLoader.getJNICodeVersion() = \"" + jniVersion + "\"");
            emit(reportFile, report, listener, "  WhatsAppLibLoader.testLibraryUsable() = {"
                    + magic[0] + "," + magic[1] + "," + magic[2] + "}");
            return true;
        } catch (Throwable t) {
            emit(reportFile, report, listener, "  ERRO ao carregar libwhatsapp.so:\n" + stackTraceOf(t));
            return false;
        }
    }

    private static void installNativeLoaderDelegateProxy(
            ClassLoader waClassLoader,
            File libsSpoDir,
            Method guestLoadMethod,
            Set<String> loadedShortNames,
            File reportFile,
            StringBuilder report,
            Listener listener) {
        try {
            Class<?> nativeLoaderCls = Class.forName("X.0CS", true, waClassLoader);
            Class<?> delegateIface = Class.forName("X.0CQ", true, waClassLoader);
            Field delegateField = nativeLoaderCls.getDeclaredField("A00");
            delegateField.setAccessible(true);
            if (delegateField.get(null) != null) {
                emit(reportFile, report, listener, "  NativeLoader (X.0CS) ja inicializado");
                return;
            }

            Object proxy = Proxy.newProxyInstance(
                    waClassLoader,
                    new Class<?>[] { delegateIface },
                    (p, method, args) -> {
                        String mName = method.getName();
                        if ("BBG".equals(mName)) {
                            return 1;
                        }
                        if ("BbJ".equals(mName) && args != null && args.length == 1 && args[0] instanceof String) {
                            String shortName = (String) args[0];
                            if (loadedShortNames.contains(shortName)) {
                                return true;
                            }
                            File soFile = new File(libsSpoDir, "lib" + shortName + ".so");
                            if (soFile.exists()) {
                                loadedShortNames.add(shortName);
                                guestLoadMethod.invoke(null, soFile.getAbsolutePath());
                                emit(reportFile, report, listener, "    [NativeLoader] loaded " + soFile.getName());
                                return true;
                            }
                            return false;
                        }
                        return null;
                    }
            );
            delegateField.set(null, proxy);
            emit(reportFile, report, listener, "  NativeLoader delegate proxy instalado em X.0CS");
        } catch (Throwable t) {
            emit(reportFile, report, listener, "  AVISO: falha ao instalar proxy em X.0CS: " + t);
        }
    }

    private static List<String> resolveDependencyOrder(WaAssetLoader assetLoader, String targetName)
            throws IOException {
        List<String> names = new ArrayList<>();
        List<int[]> deps = new ArrayList<>();
        Map<String, Integer> indexByName = new HashMap<>();

        try (InputStream is = assetLoader.getAssetManager().open("native_deps.txt");
             BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String countLine = reader.readLine();
            if (countLine == null) {
                return List.of(targetName);
            }
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (line.isEmpty()) {
                    continue;
                }
                String[] parts = line.split("\\s+");
                int idx = names.size();
                names.add(parts[0]);
                indexByName.put(parts[0], idx);
                int[] depIndices = new int[Math.max(0, parts.length - 1)];
                for (int i = 1; i < parts.length; i++) {
                    depIndices[i - 1] = Integer.parseInt(parts[i]);
                }
                deps.add(depIndices);
            }
        }

        Integer targetIdx = indexByName.get(targetName);
        if (targetIdx == null) {
            return List.of(targetName);
        }

        List<String> result = new ArrayList<>();
        Set<Integer> visited = new HashSet<>();
        dfsDeps(targetIdx, names, deps, visited, result);
        return result;
    }

    private static void dfsDeps(
            int idx,
            List<String> names,
            List<int[]> deps,
            Set<Integer> visited,
            List<String> out) {
        if (!visited.add(idx)) {
            return;
        }
        for (int depIdx : deps.get(idx)) {
            if (depIdx >= 0 && depIdx < names.size()) {
                dfsDeps(depIdx, names, deps, visited, out);
            }
        }
        out.add(names.get(idx));
    }
}
