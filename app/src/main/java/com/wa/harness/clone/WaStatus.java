package com.wa.harness.clone;

import android.content.Context;
import android.os.Environment;

import com.wa.harness.WaRuntime;
import com.wa.harness.mods.WaStorage;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * status.json in each harness's public folder (/sdcard/WaHarness/WaHarness[N]). Copies cannot read each
 * other's private data, so every harness publishes its own state at boot and the main one reads them.
 */
public final class WaStatus {
    private static final String FILE = "status.json";
    private static final Pattern JID = Pattern.compile("<string name=\"registration_jid\">([^<]*)</string>");
    private static final Pattern LID = Pattern.compile("<string name=\"self_lid\">([^<]*)</string>");

    public final String harnessVersion;
    public final String whatsappVersion;
    public final boolean registered;
    public final String number;
    public final long lastOpened;

    private WaStatus(JSONObject o) {
        harnessVersion = o.optString("harnessVersion", "");
        whatsappVersion = o.optString("whatsappVersion", "");
        registered = o.optBoolean("registered", false);
        number = o.optString("number", "");
        lastOpened = o.optLong("lastOpened", 0);
    }

    /** At boot: publish status.json and, in a copy, switch to the icon its clone.json asks for. */
    public static void onBoot(Context host, File sandbox) {
        try {
            String pkg = WaStorage.realPackage(host);
            android.content.pm.PackageInfo self = WaCloneSettingsSection.packageInfo(host, pkg);
            publish(host, sandbox, self != null ? self.versionName : "");
            WaCloneInfo info = WaCloneInfo.fromApk(host.getPackageCodePath(), 0);
            if (info != null) WaIcons.apply(host, pkg, info.icon);
        } catch (Throwable t) {
            android.util.Log.w("WaStatus", "boot", t);
        }
    }

    /** Writes this harness's status.json. Only the masked number leaves the sandbox. */
    public static void publish(Context host, File sandbox, String harnessVersion) {
        try {
            String prefs = "";
            File f = new File(sandbox, "shared_prefs/com.whatsapp_preferences_light.xml");
            if (f.isFile()) prefs = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
            String jid = group(JID, prefs);
            boolean registered = !jid.isEmpty() || !group(LID, prefs).isEmpty();
            WaRuntime rt = WaRuntime.get();
            String wa = rt.getPkgInfo() != null ? rt.getPkgInfo().versionName : "";
            JSONObject o = new JSONObject()
                    .put("harnessVersion", harnessVersion)
                    .put("whatsappVersion", wa)
                    .put("registered", registered)
                    .put("number", mask(jid))
                    .put("lastOpened", System.currentTimeMillis());
            try (FileOutputStream out = new FileOutputStream(new File(WaStorage.root(host), FILE))) {
                out.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            android.util.Log.w("WaStatus", "publish", t);
        }
    }

    /** status.json of copy N, or null when it never opened or the public folder is not readable. */
    public static WaStatus read(int n) {
        File f = new File(new File(Environment.getExternalStorageDirectory(), "WaHarness/WaHarness" + n), FILE);
        try {
            return new WaStatus(new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
    }

    private static String group(Pattern p, String s) {
        Matcher m = p.matcher(s);
        return m.find() ? m.group(1) : "";
    }

    /** "5515991234567@s.whatsapp.net" -> "+55 •• ••••-4567". */
    static String mask(String jid) {
        String digits = jid.replaceAll("@.*", "").replaceAll("\\D", "");
        if (digits.length() < 6) return "";
        return "+" + digits.substring(0, 2) + " •• ••••-" + digits.substring(digits.length() - 4);
    }
}
