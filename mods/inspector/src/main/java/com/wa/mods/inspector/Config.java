package com.wa.mods.inspector;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

/** The inspector's own settings (whether the on-screen bubble shows), in data/config.json. */
final class Config {
    private Config() {}

    static boolean bubbleEnabled(File dataDir) {
        return read(dataDir).optBoolean("bubble", true);
    }

    static void setBubbleEnabled(File dataDir, boolean on) {
        JSONObject o = read(dataDir);
        try {
            o.put("bubble", on);
        } catch (Exception ignored) {
        }
        write(dataDir, o);
    }

    private static JSONObject read(File dataDir) {
        File f = new File(dataDir, "config.json");
        if (f.isFile()) {
            try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                byte[] buf = new byte[1024];
                int n;
                while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
                return new JSONObject(bos.toString("UTF-8"));
            } catch (Exception ignored) {
            }
        }
        return new JSONObject();
    }

    private static void write(File dataDir, JSONObject o) {
        try {
            //noinspection ResultOfMethodCallIgnored
            dataDir.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(new File(dataDir, "config.json"), false)) {
                fos.write(o.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }
}
