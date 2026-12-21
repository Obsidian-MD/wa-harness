package com.wa.harness.clone;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Reads the latest GitHub release's manifest.json: the harness APK and the .wamod files of the bundled mods,
 * each with its sha256. Downloads are checked against that hash; the APK also against our own signature.
 */
public final class WaUpdater {
    public static final String REPO = "Irithell/wa-harness";
    private static final String LATEST = "https://github.com/" + REPO + "/releases/latest/download/manifest.json";
    private static final String PREFS = "wa_harness_updates";
    private static final long DAY = 24L * 60 * 60 * 1000;

    public static final class Asset {
        public final String name;
        public final String sha256;
        public final long size;

        Asset(JSONObject o) {
            name = o.optString("name");
            sha256 = o.optString("sha256");
            size = o.optLong("size");
        }
    }

    public static final class ModRelease {
        public final String id;
        public final String name;
        public final String version;
        public final Asset file;

        ModRelease(JSONObject o) {
            id = o.optString("id");
            name = o.optString("name", id);
            version = o.optString("version", "0");
            JSONObject f = o.optJSONObject("file");
            file = f != null ? new Asset(f) : null;
        }
    }

    public static final class Release {
        public final String version;
        public final long versionCode;
        public final String tag;
        public final String changelog;
        public final Asset apk;
        public final List<ModRelease> mods = new ArrayList<>();

        Release(JSONObject o) {
            version = o.optString("version");
            versionCode = o.optLong("versionCode");
            tag = o.optString("tag");
            changelog = o.optString("changelog");
            JSONObject a = o.optJSONObject("apk");
            apk = a != null ? new Asset(a) : null;
            JSONArray m = o.optJSONArray("mods");
            for (int i = 0; m != null && i < m.length(); i++) mods.add(new ModRelease(m.optJSONObject(i)));
        }

        public ModRelease mod(String id) {
            for (ModRelease m : mods) if (m.id.equals(id)) return m;
            return null;
        }

        String url(Asset asset) {
            return "https://github.com/" + REPO + "/releases/download/" + tag + "/" + asset.name;
        }
    }

    private WaUpdater() {}

    /** Fetches the latest release and caches it, so screens can show it without the network. */
    public static Release fetch(Context context) throws Exception {
        String json = new String(get(LATEST), StandardCharsets.UTF_8);
        Release r = new Release(new JSONObject(json));
        prefs(context).edit().putString("manifest", json).putLong("checked", System.currentTimeMillis()).apply();
        return r;
    }

    public static Release cached(Context context) {
        String json = prefs(context).getString("manifest", null);
        try {
            return json != null ? new Release(new JSONObject(json)) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** At most one background check a day; {@code done} runs on the calling thread pool when it fetched. */
    public static void checkDaily(Context context, Runnable done) {
        if (System.currentTimeMillis() - prefs(context).getLong("checked", 0) < DAY) return;
        new Thread(() -> {
            try {
                fetch(context);
                done.run();
            } catch (Throwable t) {
                android.util.Log.w("WaUpdater", "daily check", t);
            }
        }, "wa-update-check").start();
    }

    public static boolean newer(Context context, Release r) {
        PackageInfo self = WaCloneSettingsSection.packageInfo(context, context.getOpPackageName());
        return r != null && r.apk != null && self != null && r.versionCode > self.getLongVersionCode();
    }

    /** Downloads the release APK, checks sha256 and signer, and hands it to the system installer. */
    public static void installHarness(Context context, Release r) throws Exception {
        File apk = new File(context.getCacheDir(), "update-" + r.tag + ".apk");
        download(r.url(r.apk), apk, r.apk.sha256);
        String self = context.getOpPackageName();
        PackageManager pm = context.getPackageManager();
        PackageInfo got = pm.getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        PackageInfo own = pm.getPackageInfo(self, PackageManager.GET_SIGNING_CERTIFICATES);
        if (got == null || !self.equals(got.packageName) || got.signingInfo == null || own.signingInfo == null
                || !Arrays.equals(signers(got), signers(own))) {
            apk.delete();
            throw new Exception("APK da release não tem a assinatura deste harness");
        }
        WaCloneSettingsSection.install(context, self, apk);
    }

    private static Signature[] signers(PackageInfo p) {
        return p.signingInfo.hasMultipleSigners() ? p.signingInfo.getApkContentsSigners()
                : p.signingInfo.getSigningCertificateHistory();
    }

    /** Downloads a mod's .wamod into the cache after checking its sha256. */
    public static File downloadMod(Context context, Release r, ModRelease m) throws Exception {
        if (m.file == null) throw new Exception("A release não traz o arquivo de " + m.name);
        File out = new File(context.getCacheDir(), m.file.name);
        download(r.url(m.file), out, m.file.sha256);
        return out;
    }

    /** Dotted numeric compare: "1.10.0" > "1.9.2". */
    public static boolean isNewer(String a, String b) {
        String[] pa = a.split("\\."), pb = b.split("\\.");
        for (int i = 0; i < Math.max(pa.length, pb.length); i++) {
            int x = i < pa.length ? num(pa[i]) : 0;
            int y = i < pb.length ? num(pb[i]) : 0;
            if (x != y) return x > y;
        }
        return false;
    }

    private static int num(String s) {
        String d = s.replaceAll("[^0-9].*", "");
        try {
            return d.isEmpty() ? 0 : Integer.parseInt(d);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static byte[] get(String url) throws Exception {
        HttpURLConnection c = open(url);
        try (InputStream in = c.getInputStream()) {
            return in.readAllBytes();
        } finally {
            c.disconnect();
        }
    }

    private static void download(String url, File out, String sha256) throws Exception {
        HttpURLConnection c = open(url);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = c.getInputStream(); OutputStream o = new FileOutputStream(out)) {
            byte[] buf = new byte[64 * 1024];
            for (int r; (r = in.read(buf)) > 0; ) {
                md.update(buf, 0, r);
                o.write(buf, 0, r);
            }
        } finally {
            c.disconnect();
        }
        if (!hex(md.digest()).equalsIgnoreCase(sha256)) {
            out.delete();
            throw new Exception("sha256 do download não confere");
        }
    }

    private static HttpURLConnection open(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        int code = c.getResponseCode();
        if (code != 200) {
            c.disconnect();
            throw new Exception("HTTP " + code + " em " + url);
        }
        return c;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) sb.append(String.format("%02x", x));
        return sb.toString();
    }
}
