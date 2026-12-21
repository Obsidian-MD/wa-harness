package com.wa.harness.mods;

import android.content.Context;
import android.os.Environment;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Resolves the public mods/packs folder for this account at {@code /sdcard/WaHarness/<folder>}, where
 * {@code <folder>} is {@code WaHarness} for the base install and {@code WaHarnessN} for a clone
 * {@code com.wa.harness.cN}. The user can drop {@code .wamod}/{@code .wapack} files there by hand, or
 * install through the manager. Without All-files access it falls back to the app's private external
 * dir, so the harness still works and the manager offers to grant access.
 */
public final class WaStorage {
    private WaStorage() {}

    /** The real harness package ({@code com.wa.harness[.cN]}); the host context reports WhatsApp's. */
    public static String accountFolder(Context context) {
        String pkg = realPackage(context);
        String suffix = "";
        int dot = pkg.lastIndexOf(".c");
        if (dot > 0) {
            String tail = pkg.substring(dot + 2);
            if (!tail.isEmpty() && tail.chars().allMatch(Character::isLetterOrDigit)) {
                suffix = tail;
            }
        }
        return "WaHarness" + suffix;
    }

    /** The process package (com.wa.harness[.cN]); the host context's getOpPackageName may report WA's. */
    public static String realPackage(Context context) {
        try {
            String p = (String) Class.forName("android.app.ActivityThread")
                    .getMethod("currentPackageName").invoke(null);
            if (p != null && p.startsWith("com.wa.harness")) return p;
        } catch (Throwable ignored) {
        }
        return context.getOpPackageName();
    }

    private static volatile boolean sPublicWritable;
    private static volatile long sProbedAt;

    /**
     * Whether {@code /sdcard/WaHarness} is actually writable from here. The harness runs inside
     * WhatsApp's process, so {@code Environment.isExternalStorageManager()} reflects com.whatsapp, not
     * the real com.wa.harness package, so a real write is probed instead. A yes is kept; a no is probed
     * again after a moment, since the user can grant access while the harness runs.
     */
    public static boolean hasAllFilesAccess() {
        if (sPublicWritable) return true;
        long now = android.os.SystemClock.uptimeMillis();
        if (sProbedAt != 0 && now - sProbedAt < 2000) return false;
        sProbedAt = now;
        boolean ok = false;
        try {
            File base = publicBase();
            if (base.isDirectory() || base.mkdirs()) {
                File probe = new File(base, ".write_probe");
                try (FileOutputStream fos = new FileOutputStream(probe, false)) {
                    fos.write(0);
                }
                //noinspection ResultOfMethodCallIgnored
                probe.delete();
                ok = true;
            }
        } catch (Throwable ignored) {
        }
        sPublicWritable = ok;
        return ok;
    }

    private static File publicBase() {
        return new File(Environment.getExternalStorageDirectory(), "WaHarness");
    }

    /** {@code /sdcard/WaHarness/<folder>} when writable, else the private external dir. */
    public static File root(Context context) {
        String folder = accountFolder(context);
        if (hasAllFilesAccess()) {
            File pub = new File(publicBase(), folder);
            if (pub.isDirectory() || pub.mkdirs()) {
                return pub;
            }
        }
        File priv = privateRoot(context);
        //noinspection ResultOfMethodCallIgnored
        priv.mkdirs();
        return priv;
    }

    /** The private fallback used without all-files access: Android/data/<pkg>/files/<folder>. */
    public static File privateRoot(Context context) {
        return new File(context.getExternalFilesDir(null), accountFolder(context));
    }

    public static File modsDir(Context context) {
        File d = new File(root(context), "mods");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static File packsDir(Context context) {
        File d = new File(root(context), "packs");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }
}
