package com.wa.harness;

import android.content.Context;
import android.content.res.Resources;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Loads the built-in anonymous native mods (probe, trace) and user .so mods, and verifies their
 * /proc/self/maps invisibility.
 */
public final class WaModManager {
    private static final String TAG = "WaHarness";

    private static volatile boolean sInitialized = false;

    private WaModManager() {}

    public static synchronized void initializeOnBackground(
            Context hostContext,
            File sandboxRoot,
            Resources baseWaRes,
            WaRuntime.LogSink sink) {
        if (sInitialized) {
            return;
        }
        sInitialized = true;

        try {
            NativeBridge.ensureLoaded();
            File modsDir = new File(sandboxRoot, "mods");
            if (!modsDir.exists() && !modsDir.mkdirs()) {
                logWarning(sink, "  [WaModManager] falha ao criar diretorio: " + modsDir.getAbsolutePath());
                return;
            }

            StringBuilder report = new StringBuilder();
            report.append("=== WA Harness — mods nativos ===\n");

            File probeSo = resolveBuiltInProbeSo(hostContext, modsDir, sink);
            if (probeSo != null && probeSo.isFile()) {
                int rc = NativeBridge.nativeLoadAnonymousMod(probeSo.getAbsolutePath());
                String line = "  [mods] wa_mod_probe load rc=" + rc + " path=" + probeSo.getAbsolutePath();
                logWarning(sink, line);
                report.append(line).append('\n');
            } else {
                String line = "  [mods] AVISO libwa_mod_probe.so nao encontrado no APK/nativeLibraryDir";
                logWarning(sink, line);
                report.append(line).append('\n');
            }

            loadExternalUserMods(modsDir, report, sink);

            String probeMaps = NativeBridge.nativeScanMaps("wa_mod_probe");
            String summary = NativeBridge.nativeGetLoadedModsSummary();
            report.append("\n[Mods Anonimos Carregados]\n").append(summary).append('\n');
            report.append("\n[Verificacao /proc/self/maps filter='wa_mod_probe']\n").append(probeMaps).append('\n');

            boolean mapClean = probeMaps != null && probeMaps.contains("matched=0");
            logWarning(sink, "  [mods] /proc/self/maps('wa_mod_probe') clean=" + mapClean);
            if (!summary.isEmpty()) {
                logWarning(sink, "  [mods] mods: " + summary.replace('\n', ';'));
            }

            writeReportFile(new File(sandboxRoot, "files/mods_report.txt"), report.toString());
        } catch (Throwable t) {
            logWarning(sink, "  [WaModManager] erro na inicializacao: " + t);
        }
    }

    private static void loadExternalUserMods(
            File modsDir,
            StringBuilder report,
            WaRuntime.LogSink sink) {
        File[] entries = modsDir.listFiles();
        if (entries == null) {
            return;
        }
        for (File entry : entries) {
            if (!entry.isDirectory()) {
                continue;
            }
            File manifest = new File(entry, "manifest.json");
            if (!manifest.isFile()) {
                continue;
            }
            try {
                JSONObject json = new JSONObject(WaModPackageManager.readUtf8(manifest));
                boolean enabled = json.optBoolean("enabled", true);
                String modId = json.optString("id", entry.getName());
                String entrySo = json.optString("entrySo", "");
                if (!enabled || entrySo.isEmpty()) {
                    continue;
                }
                File soFile = new File(entry, entrySo);
                if (!soFile.isFile()) {
                    String warn = "  [ModLoader] .so ausente para mod=" + modId + ": " + soFile.getAbsolutePath();
                    logWarning(sink, warn);
                    report.append(warn).append('\n');
                    continue;
                }
                int rc = NativeBridge.nativeLoadAnonymousMod(soFile.getAbsolutePath());
                String msg = "  [ModLoader] mod=" + modId + " load rc=" + rc;
                logWarning(sink, msg);
                report.append(msg).append('\n');
            } catch (Exception e) {
                String err = "  [ModLoader] manifesto invalido em " + manifest.getName() + ": " + e.getMessage();
                logWarning(sink, err);
                report.append(err).append('\n');
            }
        }
    }

    private static File resolveBuiltInProbeSo(
            Context hostContext,
            File modsDir,
            WaRuntime.LogSink sink) {
        String nativeLibDir = hostContext.getApplicationInfo().nativeLibraryDir;
        if (nativeLibDir != null) {
            File direct = new File(nativeLibDir, "libwa_mod_probe.so");
            if (direct.isFile()) {
                return direct;
            }
        }
        // When extractNativeLibs=false, Android keeps .so files inside base.apk.
        // Extract libwa_mod_probe.so to sandbox/mods/.builtin so wa_loader_load_ex can mmap it anonymously.
        String sourceApk = hostContext.getApplicationInfo().sourceDir;
        if (sourceApk == null) {
            return null;
        }
        File outFile = new File(modsDir, ".builtin/libwa_mod_probe.so");
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return null;
        }
        try (ZipFile zip = new ZipFile(sourceApk)) {
            ZipEntry entry = zip.getEntry("lib/" + WaAbi.current() + "/libwa_mod_probe.so");
            if (entry == null) {
                return null;
            }
            if (outFile.isFile() && outFile.length() == entry.getSize()) {
                return outFile;
            }
            try (java.io.InputStream in = zip.getInputStream(entry);
                 FileOutputStream fos = new FileOutputStream(outFile, false)) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
            }
            return outFile;
        } catch (IOException e) {
            logWarning(sink, "  [WaModManager] falha ao extrair libwa_mod_probe.so do APK: " + e.getMessage());
            return null;
        }
    }

    private static void writeReportFile(File outFile, String content) {
        File parent = outFile.getParentFile();
        if (parent != null && !parent.exists()) {
            //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        }
        try (FileOutputStream fos = new FileOutputStream(outFile, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "  [WaModManager] falha ao gravar mods_report.txt: " + e.getMessage());
        }
    }

    private static void logWarning(WaRuntime.LogSink sink, String msg) {
        if (sink != null) {
            sink.log(msg);
        } else {
            Log.w(TAG, msg);
        }
    }
}
