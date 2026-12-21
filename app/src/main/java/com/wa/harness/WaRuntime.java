package com.wa.harness;

import android.app.Activity;
import android.app.Application;
import android.content.Context;

import dalvik.system.PathClassLoader;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.ref.WeakReference;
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
 * Shared runtime state for WA Harness (holds loaded WhatsApp DEX ClassLoader, AssetManager,
 * WaContext, decompressed libs.spo directory, and active AppShell instance).
 */
public final class WaRuntime {
    public interface LogSink {
        void log(String msg);
    }

    private static final WaRuntime INSTANCE = new WaRuntime();

    private volatile boolean initialized = false;
    private Context hostContext;
    private WaPackageLocator.WaPackageInfo pkgInfo;
    private WaAssetLoader assetLoader;
    private PathClassLoader waClassLoader;
    private Method guestLoadMethod;
    private WaContext waContext;
    private File sandboxRoot;
    private File libsSpoDir;
    private String librarySearchPath;
    private volatile Application appShell;
    private volatile WeakReference<Activity> currentActivity = new WeakReference<>(null);
    private final Set<String> loadedShortNames = new HashSet<>();

    private WaRuntime() {}

    public static WaRuntime get() {
        return INSTANCE;
    }

    public synchronized void ensureInitialized(Context context, LogSink sink) throws Exception {
        ensurePrepared(context, true, sink);
    }

    public synchronized void ensurePrepared(Context context, boolean preloadNativeLibs, LogSink sink) throws Exception {
        if (initialized) {
            if (sink != null) {
                sink.log("  WaRuntime ja inicializado");
            }
            return;
        }

        this.hostContext = context.getApplicationContext();
        this.pkgInfo = WaPackageLocator.locate(this.hostContext);
        if (sink != null) {
            sink.log("  Pacote: " + pkgInfo.versionName + " (" + pkgInfo.longVersionCode + ")");
        }

        this.sandboxRoot = new File(this.hostContext.getFilesDir(), "wa_sandbox");
        if (!sandboxRoot.exists() && !sandboxRoot.mkdirs()) {
            throw new IllegalStateException("Falha ao criar sandboxRoot: " + sandboxRoot);
        }

        NativeBridge.ensureLoaded();
        String ver = NativeBridge.nativeInit(
                sandboxRoot.getAbsolutePath(),
                pkgInfo.sourceDir,
                pkgInfo.splitSourceDirs
        );
        if (sink != null) {
            sink.log("  NativeBridge: " + ver);
        }

        this.assetLoader = WaAssetLoader.create(this.hostContext, pkgInfo);
        if (sink != null) {
            sink.log("  Resources: " + this.assetLoader.getMountedPaths());
        }
        this.libsSpoDir = new File(sandboxRoot, "files/decompressed/libs.spo");
        if (!libsSpoDir.exists() && !libsSpoDir.mkdirs()) {
            throw new IllegalStateException("Falha ao criar libsSpoDir: " + libsSpoDir);
        }
        invalidateStaleLibsCacheIfUpdated(libsSpoDir, new File(sandboxRoot, ".libs_spo_version_code"), pkgInfo.longVersionCode, sink);

        this.librarySearchPath = buildLibrarySearchPath(
                pkgInfo,
                libsSpoDir.getAbsolutePath(),
                this.hostContext.getApplicationInfo().nativeLibraryDir
        );

        String combinedDexPath = pkgInfo.sourceDir + File.pathSeparator + this.hostContext.getPackageCodePath();
        this.waClassLoader = new WaHybridClassLoader(
                combinedDexPath,
                librarySearchPath,
                this.hostContext.getClassLoader().getParent(),
                this.hostContext.getClassLoader()
        );

        Class<?> guestLoaderCls = Class.forName("com.wa.harness.GuestNativeLoader", true, waClassLoader);
        this.guestLoadMethod = guestLoaderCls.getDeclaredMethod("load", String.class);
        this.waContext = new WaContext(this.hostContext, pkgInfo, waClassLoader, assetLoader, sandboxRoot);

        if (preloadNativeLibs) {
            // Load libsuperpack.so & extract libs.spo if needed
            Class<?> assetDecompressorCls = Class.forName(
                    "com.facebook.superpack.AssetDecompressor", true, waClassLoader);
            String superpackTarget = resolveSuperpackZipPath(pkgInfo);
            guestLoadMethod.invoke(null, superpackTarget);

            File waSo = new File(libsSpoDir, "libwhatsapp.so");
            if (!waSo.exists() || waSo.length() == 0) {
                String libsSoZipPath = (pkgInfo.abiSplitPath != null)
                        ? pkgInfo.abiSplitPath + "!/lib/" + WaAbi.current() + "/libs.so"
                        : pkgInfo.sourceDir + "!/lib/" + WaAbi.current() + "/libs.so";
                Method decompressFromSo = assetDecompressorCls.getDeclaredMethod(
                        "decompress_from_so", String.class, String.class, String.class);
                try {
                    decompressFromSo.invoke(null, "libs.so", "spo", libsSpoDir.getAbsolutePath());
                } catch (Throwable ignored) {
                    decompressFromSo.invoke(null, libsSoZipPath, "spo", libsSpoDir.getAbsolutePath());
                }
            }

            installNativeLoaderDelegateProxy(sink);
            loadDependencyTree("whatsapp", sink);
        } else if (sink != null) {
            sink.log("  Modo AppShell nativo: deixando SoLoader/Superpack do WhatsApp carregar libs.spo");
        }

        this.initialized = true;
        if (sink != null) {
            sink.log("  WaRuntime preparado (preloadNativeLibs=" + preloadNativeLibs + ")");
        }
    }

    public void loadDependencyTree(String targetShortName, LogSink sink) throws Exception {
        List<String> order = resolveDependencyOrder(assetLoader, targetShortName);
        for (String shortName : order) {
            if (loadedShortNames.contains(shortName)) {
                continue;
            }
            File soFile = new File(libsSpoDir, "lib" + shortName + ".so");
            if (soFile.exists()) {
                loadedShortNames.add(shortName);
                guestLoadMethod.invoke(null, soFile.getAbsolutePath());
            }
        }
        if (sink != null) {
            sink.log("  Dependencias carregadas para " + targetShortName + " (" + order.size() + " entradas)");
        }
    }

    private void installNativeLoaderDelegateProxy(LogSink sink) {
        try {
            Class<?> nativeLoaderCls = Class.forName("X.0CS", true, waClassLoader);
            Class<?> delegateIface = Class.forName("X.0CQ", true, waClassLoader);
            Field delegateField = nativeLoaderCls.getDeclaredField("A00");
            delegateField.setAccessible(true);
            if (delegateField.get(null) != null) {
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
                                if (sink != null) {
                                    sink.log("    [NativeLoader] loaded " + soFile.getName());
                                }
                                return true;
                            }
                            return false;
                        }
                        return null;
                    }
            );
            delegateField.set(null, proxy);
        } catch (Throwable t) {
            if (sink != null) {
                sink.log("  AVISO proxy X.0CS: " + t);
            }
        }
    }

    public int getAppThemeResId() {
        return pkgInfo != null ? pkgInfo.appThemeResId : 0;
    }

    public static int resolveThemeIdForActivity(String activityClassName) {
        WaPackageLocator.WaPackageInfo info = INSTANCE.pkgInfo;
        if (info == null) {
            return 0;
        }
        if (activityClassName != null) {
            Integer theme = info.activityThemes.get(activityClassName);
            if (theme != null && theme != 0) {
                return theme;
            }
            if (activityClassName.startsWith(".")) {
                Integer expanded = info.activityThemes.get(WaPackageLocator.TARGET_PACKAGE + activityClassName);
                if (expanded != null && expanded != 0) {
                    return expanded;
                }
            }
        }
        return info.appThemeResId;
    }

    private static void invalidateStaleLibsCacheIfUpdated(
            File libsSpoDir,
            File verFile,
            long currentVersionCode,
            LogSink sink) {
        // Superpack wipes decompressed/ of files it does not know, so the marker lives at the sandbox root
        new File(libsSpoDir, ".wa_version_code").delete();
        String expected = String.valueOf(currentVersionCode);
        String stored = null;
        if (verFile.isFile()) {
            try (BufferedReader br = new BufferedReader(new FileReader(verFile))) {
                stored = br.readLine();
                if (stored != null) {
                    stored = stored.trim();
                }
            } catch (IOException ignored) {
            }
        }
        // files without .superpack_version are an extraction the process died in; loading them crashes natively
        String[] present = libsSpoDir.list();
        boolean interrupted = present != null && present.length > 0
                && !new File(libsSpoDir, ".superpack_version").isFile();
        if (!expected.equals(stored) || interrupted) {
            int deleted = clearDirectoryContents(libsSpoDir);
            if (sink != null && (stored != null || deleted > 0)) {
                sink.log("  Cache libs.spo invalidado (" + stored + " -> " + expected
                        + ", removidos=" + deleted + ")");
            }
            try (FileOutputStream fos = new FileOutputStream(verFile, false)) {
                fos.write(expected.getBytes(StandardCharsets.UTF_8));
            } catch (IOException ignored) {
            }
        }
    }

    private static int clearDirectoryContents(File dir) {
        File[] children = dir.listFiles();
        if (children == null) {
            return 0;
        }
        int deleted = 0;
        for (File child : children) {
            if (child.isDirectory()) {
                deleted += clearDirectoryContents(child);
            }
            if (child.delete()) {
                deleted++;
            }
        }
        return deleted;
    }

    public boolean isInitialized() {
        return initialized;
    }

    public Context getHostContext() {
        return hostContext;
    }

    public WaPackageLocator.WaPackageInfo getPkgInfo() {
        return pkgInfo;
    }

    public WaAssetLoader getAssetLoader() {
        return assetLoader;
    }

    public PathClassLoader getWaClassLoader() {
        return waClassLoader;
    }

    public Method getGuestLoadMethod() {
        return guestLoadMethod;
    }

    public WaContext getWaContext() {
        return waContext;
    }

    public File getSandboxRoot() {
        return sandboxRoot;
    }

    public File getLibsSpoDir() {
        return libsSpoDir;
    }

    public Application getAppShell() {
        return appShell;
    }

    public void setAppShell(Application appShell) {
        this.appShell = appShell;
    }

    public Activity getCurrentActivity() {
        return currentActivity.get();
    }

    public void setCurrentActivity(Activity activity) {
        this.currentActivity = new WeakReference<>(activity);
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

    /**
     * Shares hostClassLoader for all com.wa.harness.* classes (single WaRuntime/Bridge state
     * even after LoadedApk.mClassLoader is swapped during headless boot) while keeping
     * GuestNativeLoader isolated inside waClassLoader's ART native library namespace.
     */
    private static final class WaHybridClassLoader extends PathClassLoader {
        private final ClassLoader hostLoader;

        WaHybridClassLoader(
                String dexPath,
                String librarySearchPath,
                ClassLoader bootParent,
                ClassLoader hostLoader) {
            super(dexPath, librarySearchPath, bootParent);
            this.hostLoader = hostLoader;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name != null
                    && name.startsWith("com.wa.harness.")
                    && !"com.wa.harness.GuestNativeLoader".equals(name)) {
                return hostLoader.loadClass(name);
            }
            return super.loadClass(name, resolve);
        }
    }
}
