package com.wa.mods.inspector;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** The inspector's saved and recent swatches (data/colors.json and data/recents.json). */
final class SavedColors {
    private static final int RECENT_CAP = 10;

    private SavedColors() {}

    static List<Integer> list(File dataDir) {
        return read(dataDir, "colors.json");
    }

    static List<Integer> recent(File dataDir) {
        return read(dataDir, "recents.json");
    }

    static void add(File dataDir, int argb) {
        List<Integer> cur = list(dataDir);
        if (cur.contains(argb)) return;
        cur.add(argb);
        write(dataDir, "colors.json", cur);
    }

    static void remove(File dataDir, int argb) {
        List<Integer> cur = list(dataDir);
        cur.remove((Integer) argb);
        write(dataDir, "colors.json", cur);
    }

    static void addRecent(File dataDir, int argb) {
        List<Integer> cur = recent(dataDir);
        cur.remove((Integer) argb);
        cur.add(0, argb);
        while (cur.size() > RECENT_CAP) cur.remove(cur.size() - 1);
        write(dataDir, "recents.json", cur);
    }

    private static List<Integer> read(File dataDir, String name) {
        List<Integer> out = new ArrayList<>();
        File f = new File(dataDir, name);
        if (!f.isFile()) return out;
        try (FileInputStream fis = new FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[1024];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            JSONArray arr = new JSONArray(bos.toString("UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                int c = ColorPickerView.parseArgb(arr.optString(i));
                if (c != 0) out.add(c);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static void write(File dataDir, String name, List<Integer> cols) {
        JSONArray arr = new JSONArray();
        for (Integer c : cols) arr.put(ColorPickerView.argbHex(c));
        try {
            //noinspection ResultOfMethodCallIgnored
            dataDir.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(new File(dataDir, name), false)) {
                fos.write(arr.toString().getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }
}
