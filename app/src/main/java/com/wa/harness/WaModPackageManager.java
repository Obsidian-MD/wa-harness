package com.wa.harness;

import android.content.Context;
import android.net.Uri;
import android.os.Environment;
import android.util.Log;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/**
 * Persistence and packaging service for shareable WA Harness theme/mod packages (.wamod / .zip).
 * Separates mod archive I/O, Zip-Slip validation, and manifest/theme JSON serialization from UI.
 */
public final class WaModPackageManager {
    private static final String TAG = "WaHarness";
    public static final int SCHEMA_VERSION = 1;

    public static final class ModEntry {
        public final String id;
        public final String name;
        public final String version;
        public final String author;
        public final String description;
        public final boolean enabled;
        public final String entrySo;
        public final String themeFile;
        public final File dir;

        public ModEntry(
                String id,
                String name,
                String version,
                String author,
                String description,
                boolean enabled,
                String entrySo,
                String themeFile,
                File dir) {
            this.id = id;
            this.name = name;
            this.version = version;
            this.author = author;
            this.description = description;
            this.enabled = enabled;
            this.entrySo = entrySo;
            this.themeFile = themeFile;
            this.dir = dir;
        }
    }

    private WaModPackageManager() {}

    public static File getModsDir(File sandboxRoot) {
        return new File(sandboxRoot, "mods");
    }

    public static File getThemeFile(File sandboxRoot) {
        return new File(getModsDir(sandboxRoot), "theme.json");
    }

    public static List<ModEntry> listInstalledMods(File sandboxRoot) {
        File modsDir = getModsDir(sandboxRoot);
        File[] children = modsDir.listFiles();
        if (children == null) {
            return Collections.emptyList();
        }
        List<ModEntry> result = new ArrayList<>();
        for (File dir : children) {
            if (!dir.isDirectory() || dir.getName().startsWith(".")) {
                continue;
            }
            File manifestFile = new File(dir, "manifest.json");
            if (!manifestFile.isFile()) {
                continue;
            }
            try {
                JSONObject json = new JSONObject(readUtf8(manifestFile));
                String id = json.optString("id", dir.getName());
                String name = json.optString("name", id);
                String version = json.optString("version", "1.0.0");
                String author = json.optString("author", "Comunidade");
                String desc = json.optString("description", "");
                boolean enabled = json.optBoolean("enabled", true);
                String entrySo = json.optString("entrySo", "");
                String themeFile = json.optString("themeFile", "");
                if (themeFile.isEmpty() && new File(dir, "theme.json").isFile()) {
                    themeFile = "theme.json";
                }
                result.add(new ModEntry(id, name, version, author, desc, enabled, entrySo, themeFile, dir));
            } catch (Exception e) {
                Log.w(TAG, "[ModPkg] manifesto invalido em " + dir.getName() + ": " + e.getMessage());
            }
        }
        Collections.sort(result, Comparator.comparing(m -> m.name.toLowerCase(Locale.US)));
        return result;
    }

    public static void setModEnabled(ModEntry mod, boolean enabled) throws IOException, JSONException {
        File manifestFile = new File(mod.dir, "manifest.json");
        JSONObject json = manifestFile.isFile() ? new JSONObject(readUtf8(manifestFile)) : new JSONObject();
        json.put("enabled", enabled);
        writeUtf8(manifestFile, json.toString(2) + "\n");
    }

    public static JSONObject loadThemeJson(File sandboxRoot) {
        File themeFile = getThemeFile(sandboxRoot);
        if (!themeFile.isFile()) {
            return new JSONObject();
        }
        try {
            return new JSONObject(readUtf8(themeFile));
        } catch (Exception e) {
            Log.w(TAG, "[ModPkg] falha ao ler theme.json: " + e.getMessage());
            return new JSONObject();
        }
    }

    public static void saveThemeJson(File sandboxRoot, JSONObject themeJson) throws IOException, JSONException {
        File modsDir = getModsDir(sandboxRoot);
        ensureDir(modsDir);
        writeUtf8(getThemeFile(sandboxRoot), themeJson.toString(2) + "\n");
    }

    public static File copyDocumentToModsFile(Context context, Uri uri, File destFile) throws IOException {
        ensureDir(destFile.getParentFile());
        try (InputStream in = context.getContentResolver().openInputStream(uri);
             FileOutputStream out = new FileOutputStream(destFile, false)) {
            if (in == null) {
                throw new IOException("Nao foi possivel abrir URI selecionada");
            }
            copyStream(in, out);
        }
        return destFile;
    }

    public static ModEntry importModArchive(Context context, Uri uri, File sandboxRoot)
            throws IOException, JSONException {
        File modsDir = getModsDir(sandboxRoot);
        ensureDir(modsDir);

        File stagingDir = new File(modsDir, ".import_tmp_" + System.currentTimeMillis());
        ensureDir(stagingDir);
        try {
            unzipSafe(context, uri, stagingDir);

            // Support zips containing a single top-level folder (e.g. my_mod/manifest.json).
            File contentRoot = resolveContentRoot(stagingDir);
            File manifestFile = new File(contentRoot, "manifest.json");
            File themeFile = new File(contentRoot, "theme.json");
            if (!manifestFile.isFile() && !themeFile.isFile()) {
                throw new IOException("Pacote sem manifest.json nem theme.json");
            }

            JSONObject manifestJson;
            if (manifestFile.isFile()) {
                manifestJson = new JSONObject(readUtf8(manifestFile));
            } else {
                manifestJson = new JSONObject();
                manifestJson.put("schemaVersion", SCHEMA_VERSION);
                manifestJson.put("id", "mod_" + System.currentTimeMillis());
                manifestJson.put("name", "Tema Importado");
                manifestJson.put("version", "1.0.0");
                manifestJson.put("author", "Comunidade");
                manifestJson.put("enabled", true);
                manifestJson.put("themeFile", "theme.json");
            }

            String rawId = manifestJson.optString("id", "").trim();
            String safeId = sanitizeSlug(rawId.isEmpty() ? manifestJson.optString("name", "mod") : rawId);
            if (safeId.isEmpty()) {
                safeId = "mod_" + System.currentTimeMillis();
            }
            manifestJson.put("id", safeId);
            if (!manifestJson.has("enabled")) {
                manifestJson.put("enabled", true);
            }
            if (!manifestJson.has("themeFile") && themeFile.isFile()) {
                manifestJson.put("themeFile", "theme.json");
            }
            writeUtf8(manifestFile, manifestJson.toString(2) + "\n");

            File targetDir = new File(modsDir, safeId);
            if (targetDir.exists()) {
                deleteRecursive(targetDir);
            }
            copyRecursive(contentRoot, targetDir);

            for (ModEntry entry : listInstalledMods(sandboxRoot)) {
                if (safeId.equals(entry.id)) {
                    return entry;
                }
            }
            throw new IOException("Falha ao registrar mod importado: " + safeId);
        } finally {
            deleteRecursive(stagingDir);
        }
    }

    public static File exportCurrentThemeAsMod(File sandboxRoot, String modName)
            throws IOException, JSONException {
        File modsDir = getModsDir(sandboxRoot);
        ensureDir(modsDir);

        String displayName = (modName != null && !modName.trim().isEmpty())
                ? modName.trim()
                : "Meu Tema WA";
        String slug = sanitizeSlug(displayName);
        if (slug.isEmpty()) {
            slug = "custom_theme";
        }
        String fileName = "wa_theme_" + slug + ".wamod";

        File outFile = resolveExportDestination(sandboxRoot, fileName);
        ensureDir(outFile.getParentFile());

        JSONObject themeJson = loadThemeJson(sandboxRoot);
        JSONObject exportTheme = new JSONObject(themeJson.toString());

        File wallFile = resolveOptionalAssetFile(modsDir, exportTheme.optString("chatWallpaperPath", ""));
        if (wallFile != null) {
            exportTheme.put("chatWallpaperPath", wallFile.getName());
        }
        File fontFile = resolveOptionalAssetFile(modsDir, exportTheme.optString("customFontPath", ""));
        if (fontFile != null) {
            exportTheme.put("customFontPath", fontFile.getName());
        }

        JSONObject manifest = new JSONObject();
        manifest.put("schemaVersion", SCHEMA_VERSION);
        manifest.put("id", slug);
        manifest.put("name", displayName);
        manifest.put("version", "1.0.0");
        manifest.put("author", "WA Harness User");
        manifest.put("description", "Tema exportado pelo WA Harness");
        manifest.put("enabled", true);
        manifest.put("themeFile", "theme.json");

        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(outFile, false))) {
            writeZipTextEntry(zos, "manifest.json", manifest.toString(2) + "\n");
            writeZipTextEntry(zos, "theme.json", exportTheme.toString(2) + "\n");
            if (wallFile != null) {
                writeZipFileEntry(zos, wallFile.getName(), wallFile);
            }
            if (fontFile != null && (wallFile == null || !fontFile.equals(wallFile))) {
                writeZipFileEntry(zos, fontFile.getName(), fontFile);
            }
        }
        return outFile;
    }

    private static File resolveExportDestination(File sandboxRoot, String fileName) {
        try {
            File downloads = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
            if (downloads != null && (downloads.isDirectory() || downloads.mkdirs())) {
                File candidate = new File(downloads, fileName);
                // Probe writability before choosing public Downloads.
                try (FileOutputStream test = new FileOutputStream(candidate, false)) {
                    test.write(0);
                }
                return candidate;
            }
        } catch (Throwable ignored) {
        }
        return new File(sandboxRoot, "files/exports/" + fileName);
    }

    private static File resolveOptionalAssetFile(File modsDir, String path) {
        if (path == null || path.trim().isEmpty()) {
            return null;
        }
        File f = new File(path.trim());
        if (!f.isAbsolute()) {
            f = new File(modsDir, path.trim());
        }
        return f.isFile() ? f : null;
    }

    private static void unzipSafe(Context context, Uri uri, File targetDir) throws IOException {
        String canonicalTarget = targetDir.getCanonicalPath() + File.separator;
        try (InputStream rawIn = context.getContentResolver().openInputStream(uri)) {
            if (rawIn == null) {
                throw new IOException("Nao foi possivel abrir o arquivo .wamod/.zip");
            }
            try (ZipInputStream zis = new ZipInputStream(rawIn)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) {
                        zis.closeEntry();
                        continue;
                    }
                    File destFile = new File(targetDir, entry.getName());
                    String canonicalDest = destFile.getCanonicalPath();
                    if (!canonicalDest.startsWith(canonicalTarget)) {
                        throw new SecurityException("Entrada ZIP invalida (Zip-Slip): " + entry.getName());
                    }
                    ensureDir(destFile.getParentFile());
                    try (FileOutputStream fos = new FileOutputStream(destFile, false)) {
                        copyStream(zis, fos);
                    }
                    zis.closeEntry();
                }
            }
        }
    }

    private static File resolveContentRoot(File stagingDir) {
        if (new File(stagingDir, "manifest.json").isFile() || new File(stagingDir, "theme.json").isFile()) {
            return stagingDir;
        }
        File[] children = stagingDir.listFiles();
        if (children != null && children.length == 1 && children[0].isDirectory()) {
            return children[0];
        }
        return stagingDir;
    }

    private static String sanitizeSlug(String raw) {
        return raw.toLowerCase(Locale.US)
                .replaceAll("[^a-z0-9_-]+", "_")
                .replaceAll("^_+|_+$", "");
    }

    private static void writeZipTextEntry(ZipOutputStream zos, String name, String content) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static void writeZipFileEntry(ZipOutputStream zos, String name, File file) throws IOException {
        ZipEntry entry = new ZipEntry(name);
        zos.putNextEntry(entry);
        try (FileInputStream fis = new FileInputStream(file)) {
            copyStream(fis, zos);
        }
        zos.closeEntry();
    }

    private static void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            ensureDir(dst);
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) {
                    copyRecursive(child, new File(dst, child.getName()));
                }
            }
        } else {
            ensureDir(dst.getParentFile());
            try (FileInputStream fis = new FileInputStream(src);
                 FileOutputStream fos = new FileOutputStream(dst, false)) {
                copyStream(fis, fos);
            }
        }
    }

    private static void deleteRecursive(File target) {
        if (target == null || !target.exists()) {
            return;
        }
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    deleteRecursive(child);
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        target.delete();
    }

    private static void copyStream(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
    }

    private static void ensureDir(File dir) throws IOException {
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IOException("Falha ao criar diretorio: " + dir.getAbsolutePath());
        }
    }

    public static String readUtf8(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static void writeUtf8(File file, String content) throws IOException {
        ensureDir(file.getParentFile());
        try (FileOutputStream fos = new FileOutputStream(file, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }
}
