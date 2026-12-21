package com.wa.harness.clone;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.os.Environment;
import android.os.FileObserver;
import android.os.Handler;
import android.os.HandlerThread;
import android.telephony.PhoneNumberUtils;

import com.wa.harness.HostApplication;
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
 * State of a harness: registration, number, profile name, versions and last open. Each harness writes it to its
 * public folder (masked number) and a copy also pushes it, unmasked, to the main harness's WaStatusProvider:
 * at boot, when it comes to the foreground and when WhatsApp rewrites its registration prefs.
 */
public final class WaStatus {
    private static final String FILE = "status.json";
    private static final String LIGHT = "com.whatsapp_preferences_light.xml";
    private static final String STARTUP = "startup_prefs.xml";
    private static final long OPEN_THROTTLE = 60_000;

    public final String harnessVersion;
    public final String whatsappVersion;
    public final boolean registered;
    public final String number;
    public final String name;
    public final long registeredAt;
    public final long lastOpened;

    private static Handler bg;
    private static Context host;
    private static File sandbox;
    private static String version;
    private static volatile long opened;
    private static String lastSent;
    private static FileObserver prefsObserver;
    private static final Runnable PUBLISH = WaStatus::publishNow;

    private WaStatus(JSONObject o) {
        harnessVersion = o.optString("harnessVersion", "");
        whatsappVersion = o.optString("whatsappVersion", "");
        registered = o.optBoolean("registered", false);
        number = o.optString("number", "");
        name = o.optString("name", "");
        registeredAt = o.optLong("registeredAt", 0);
        lastOpened = o.optLong("lastOpened", 0);
    }

    /** At boot: publish now, keep publishing on registration changes, and in a copy show its own icon. */
    public static void onBoot(Context hostContext, File sandboxRoot) {
        try {
            String pkg = WaStorage.realPackage(hostContext);
            android.content.pm.PackageInfo self = WaCloneSettingsSection.packageInfo(hostContext, pkg);
            synchronized (WaStatus.class) {
                if (bg == null) {
                    HandlerThread t = new HandlerThread("wa-status");
                    t.start();
                    bg = new Handler(t.getLooper());
                }
                host = hostContext;
                sandbox = sandboxRoot;
                version = self != null ? self.versionName : "";
                opened = System.currentTimeMillis();
            }
            schedule(0);
            watchPrefs(new File(sandboxRoot, "shared_prefs"));
            // A copy's launcher picture is baked into Icon01 by the cloner, so the copy keeps Icon01 enabled.
            if (WaCloneInfo.fromApk(hostContext.getPackageCodePath(), 0) != null) WaIcons.apply(hostContext, pkg, WaIcons.DEFAULT);
        } catch (Throwable t) {
            android.util.Log.w("WaStatus", "boot", t);
        }
    }

    /** Every activity resume; records the open at most once a minute. */
    public static void onResumed() {
        long now = System.currentTimeMillis();
        if (bg == null || now - opened < OPEN_THROTTLE) return;
        opened = now;
        schedule(0);
    }

    private static void schedule(long delay) {
        bg.removeCallbacks(PUBLISH);
        bg.postDelayed(PUBLISH, delay);
    }

    private static void watchPrefs(File dir) {
        if (prefsObserver != null) return;
        prefsObserver = new FileObserver(dir, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
            @Override
            public void onEvent(int event, String path) {
                if (LIGHT.equals(path) || STARTUP.equals(path)) schedule(2000);
            }
        };
        prefsObserver.startWatching();
    }

    private static void publishNow() {
        try {
            String light = readText(new File(sandbox, "shared_prefs/" + LIGHT));
            String jid = string(light, "registration_jid");
            boolean registered = !jid.isEmpty() || !string(light, "self_lid").isEmpty();
            WaRuntime rt = WaRuntime.get();
            JSONObject o = new JSONObject()
                    .put("harnessVersion", version)
                    .put("whatsappVersion", rt.getPkgInfo() != null ? rt.getPkgInfo().versionName : "")
                    .put("registered", registered)
                    .put("registeredAt", number(light, "registration_success_time_ms"))
                    .put("lastOpened", opened);
            o.put("number", format(jid)).put("name", string(readText(new File(sandbox, "shared_prefs/" + STARTUP)), "push_name"));
            String unmasked = o.toString(2);
            if (unmasked.equals(lastSent)) return;
            lastSent = unmasked;
            o.put("number", mask(jid)).remove("name");
            try (FileOutputStream out = new FileOutputStream(new File(WaStorage.root(host), FILE))) {
                out.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
            }
            push(unmasked);
        } catch (Throwable t) {
            android.util.Log.w("WaStatus", "publish", t);
        }
    }

    /** A copy sends its status to the main harness; the main one keeps its own. */
    private static void push(String json) {
        String pkg = WaStorage.realPackage(host);
        Matcher m = Pattern.compile(Pattern.quote(WaApkCloner.BASE_PACKAGE) + "\\.c(\\d+)").matcher(pkg);
        if (!m.matches()) return;
        ContentValues v = new ContentValues();
        v.put(WaStatusProvider.KEY_JSON, json);
        try {
            HostApplication.getInstance().getContentResolver().insert(WaStatusProvider.uri(Integer.parseInt(m.group(1))), v);
        } catch (Throwable t) {
            android.util.Log.w("WaStatus", "push to main harness", t);
        }
    }

    /** Status of copy N: from the main harness's provider, else the copy's public status.json; null if none. */
    public static WaStatus read(int n) {
        try (Cursor c = HostApplication.getInstance().getContentResolver().query(WaStatusProvider.uri(n), null, null, null, null)) {
            if (c != null && c.moveToFirst()) return new WaStatus(new JSONObject(c.getString(0)));
        } catch (Exception ignored) {
        }
        File f = new File(new File(Environment.getExternalStorageDirectory(), "WaHarness/WaHarness" + n), FILE);
        try {
            return new WaStatus(new JSONObject(readText(f)));
        } catch (Exception e) {
            return null;
        }
    }

    private static String readText(File f) throws java.io.IOException {
        return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
    }

    private static String string(String xml, String key) {
        Matcher m = Pattern.compile("<string name=\"" + key + "\">([^<]*)</string>").matcher(xml);
        return m.find() ? android.text.Html.fromHtml(m.group(1), 0).toString() : "";
    }

    private static long number(String xml, String key) {
        Matcher m = Pattern.compile("<long name=\"" + key + "\" value=\"(\\d+)\"").matcher(xml);
        return m.find() ? Long.parseLong(m.group(1)) : 0;
    }

    private static String digits(String jid) {
        return jid.replaceAll("@.*", "").replaceAll(":.*", "").replaceAll("\\D", "");
    }

    /** "5515991234567@s.whatsapp.net" -> "+55 15 99123-4567". */
    static String format(String jid) {
        String d = digits(jid);
        if (d.length() < 6) return "";
        String f = PhoneNumberUtils.formatNumber("+" + d, "BR");
        return f != null ? f : "+" + d;
    }

    /** "5515991234567@s.whatsapp.net" -> "+55 •• ••••-4567". */
    static String mask(String jid) {
        String d = digits(jid);
        if (d.length() < 6) return "";
        return "+" + d.substring(0, 2) + " •• ••••-" + d.substring(d.length() - 4);
    }
}
