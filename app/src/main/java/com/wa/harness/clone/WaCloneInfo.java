package com.wa.harness.clone;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** assets/clone.json, written by the cloner into each copy: number, name, icon, creation time, source version. */
public final class WaCloneInfo {
    public static final String ASSET = "assets/clone.json";
    /** The gallery picture of a copy with icon CUSTOM, kept so a rebuild can carry it over. */
    public static final String ICON_ASSET = "assets/clone_icon.png";

    public final int number;
    public final String name;
    public final int icon;
    public final long created;
    public final String sourceVersion;

    public WaCloneInfo(int number, String name, int icon, long created, String sourceVersion) {
        this.number = number;
        this.name = name;
        this.icon = icon;
        this.created = created;
        this.sourceVersion = sourceVersion;
    }

    public byte[] toJson() throws Exception {
        return new JSONObject()
                .put("number", number)
                .put("name", name)
                .put("icon", icon)
                .put("created", created)
                .put("sourceVersion", sourceVersion)
                .toString(2).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    static WaCloneInfo parse(byte[] json, int fallbackNumber) throws Exception {
        JSONObject o = new JSONObject(new String(json, java.nio.charset.StandardCharsets.UTF_8));
        int n = o.optInt("number", fallbackNumber);
        return new WaCloneInfo(n, o.optString("name", WaApkCloner.labelFor(n)),
                o.optInt("icon", WaIcons.DEFAULT), o.optLong("created", 0), o.optString("sourceVersion", ""));
    }

    /** The gallery picture of installed copy N, or null. */
    public static byte[] customIcon(Context context, int n) {
        try (ZipFile zip = new ZipFile(new File(context.getPackageManager().getApplicationInfo(WaApkCloner.packageFor(n), 0).sourceDir))) {
            ZipEntry e = zip.getEntry(ICON_ASSET);
            if (e == null) return null;
            try (InputStream in = zip.getInputStream(e)) {
                return in.readAllBytes();
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** Reads clone.json from an installed APK (APKs under /data/app are world-readable); null for old copies. */
    public static WaCloneInfo fromApk(String apkPath, int fallbackNumber) {
        try (ZipFile zip = new ZipFile(new File(apkPath))) {
            ZipEntry e = zip.getEntry(ASSET);
            if (e == null) return null;
            try (InputStream in = zip.getInputStream(e)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                for (int r; (r = in.read(buf)) > 0; ) out.write(buf, 0, r);
                return parse(out.toByteArray(), fallbackNumber);
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** The info of the installed copy N, or a default one for copies made before clone.json existed. */
    public static WaCloneInfo of(Context context, int n) {
        try {
            String apk = context.getPackageManager().getApplicationInfo(WaApkCloner.packageFor(n), 0).sourceDir;
            WaCloneInfo info = fromApk(apk, n);
            if (info != null) return info;
        } catch (Exception ignored) {
        }
        return new WaCloneInfo(n, WaApkCloner.labelFor(n), WaIcons.DEFAULT, 0, "");
    }
}
