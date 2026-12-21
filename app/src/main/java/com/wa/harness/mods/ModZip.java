package com.wa.harness.mods;

import android.content.Context;
import android.net.Uri;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Zip-slip-safe archive I/O for mods and packs. Format-agnostic: it moves files, nothing more. */
final class ModZip {
    private ModZip() {}

    static String sanitizeSlug(String raw) {
        String s = raw.toLowerCase(Locale.US).replaceAll("[^a-z0-9_.-]+", "_").replaceAll("^[_.]+|_+$", "");
        return s.isEmpty() ? "mod_" + System.currentTimeMillis() : s;
    }

    /** Unzip a content Uri into {@code targetDir}, rejecting entries that escape it. */
    static void unzip(Context ctx, Uri uri, File targetDir) throws IOException {
        ensureDir(targetDir);
        String canonicalTarget = targetDir.getCanonicalPath() + File.separator;
        try (InputStream rawIn = ctx.getContentResolver().openInputStream(uri)) {
            if (rawIn == null) throw new IOException("Nao foi possivel abrir o arquivo");
            try (ZipInputStream zis = new ZipInputStream(rawIn)) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (entry.isDirectory()) { zis.closeEntry(); continue; }
                    File dest = new File(targetDir, entry.getName());
                    if (!dest.getCanonicalPath().startsWith(canonicalTarget)) {
                        throw new SecurityException("Zip-Slip: " + entry.getName());
                    }
                    ensureDir(dest.getParentFile());
                    try (FileOutputStream fos = new FileOutputStream(dest, false)) {
                        copy(zis, fos);
                    }
                    zis.closeEntry();
                }
            }
        }
    }

    /** When a zip wraps its content in a single top-level folder, descend into it. */
    static File contentRoot(File staging) {
        if (new File(staging, "manifest.json").isFile()) return staging;
        File[] kids = staging.listFiles();
        if (kids != null && kids.length == 1 && kids[0].isDirectory()) return kids[0];
        return staging;
    }

    static File zipDir(File dir, File outFile) throws IOException {
        ensureDir(outFile.getParentFile());
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(outFile, false))) {
            addToZip(zos, dir, "");
        }
        return outFile;
    }

    private static void addToZip(ZipOutputStream zos, File file, String prefix) throws IOException {
        File[] kids = file.listFiles();
        if (kids == null) return;
        for (File child : kids) {
            String name = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            if (child.isDirectory()) {
                addToZip(zos, child, name);
            } else {
                zos.putNextEntry(new ZipEntry(name));
                try (FileInputStream fis = new FileInputStream(child)) {
                    copy(fis, zos);
                }
                zos.closeEntry();
            }
        }
    }

    static void copyRecursive(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            ensureDir(dst);
            File[] kids = src.listFiles();
            if (kids != null) for (File c : kids) copyRecursive(c, new File(dst, c.getName()));
        } else {
            ensureDir(dst.getParentFile());
            try (FileInputStream fis = new FileInputStream(src); FileOutputStream fos = new FileOutputStream(dst, false)) {
                copy(fis, fos);
            }
        }
    }

    static void deleteRecursive(File target) {
        if (target == null || !target.exists()) return;
        if (target.isDirectory()) {
            File[] kids = target.listFiles();
            if (kids != null) for (File c : kids) deleteRecursive(c);
        }
        //noinspection ResultOfMethodCallIgnored
        target.delete();
    }

    static String readUtf8(File file) throws IOException {
        try (FileInputStream fis = new FileInputStream(file); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            copy(fis, bos);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static void writeUtf8(File file, String content) throws IOException {
        ensureDir(file.getParentFile());
        try (FileOutputStream fos = new FileOutputStream(file, false)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }
    }

    static void ensureDir(File dir) throws IOException {
        if (dir != null && !dir.exists() && !dir.mkdirs()) {
            throw new IOException("Falha ao criar diretorio: " + dir.getAbsolutePath());
        }
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
