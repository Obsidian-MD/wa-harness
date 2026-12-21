package com.wa.harness.mods;

import android.content.Context;
import android.util.Log;

import com.wa.harness.WaRuntime;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;

/**
 * One-time copy of the pre-mod data into the new storage: the legacy {@code wa_sandbox/mods/theme.json}
 * becomes {@code mods/wa.theme/data/theme.json} (with its wallpaper/font) and its {@code dynamicRules}
 * become {@code mods/wa.inspector/data/rules.json}. The originals are kept while the legacy theme and
 * inspector still read them; the theme/inspector mods remove them once they own the data.
 *
 * <p>Copy only: the theme and inspector mods delete the originals once they own the data.
 */
final class WaMigration {
    private static final String TAG = "WaHarness";

    private WaMigration() {}

    static void runOnce(Context host) throws Exception {
        File root = WaStorage.root(host);
        File marker = new File(root, ".migrated_v1");
        if (marker.exists()) return;

        File legacyMods = new File(WaRuntime.get().getSandboxRoot(), "mods");
        File legacyTheme = new File(legacyMods, "theme.json");
        if (legacyTheme.isFile()) {
            JSONObject theme = new JSONObject(ModZip.readUtf8(legacyTheme));

            File themeData = new File(root, "mods/wa.theme/data");
            ModZip.ensureDir(themeData);
            copyAsset(legacyMods, themeData, theme, "chatWallpaperPath");
            copyAsset(legacyMods, themeData, theme, "customFontPath");
            ModZip.writeUtf8(new File(themeData, "theme.json"), theme.toString(2));

            JSONArray rules = theme.optJSONArray("dynamicRules");
            if (rules != null && rules.length() > 0) {
                File inspData = new File(root, "mods/wa.inspector/data");
                ModZip.ensureDir(inspData);
                JSONObject wrap = new JSONObject();
                wrap.put("rules", rules);
                ModZip.writeUtf8(new File(inspData, "rules.json"), wrap.toString(2));
            }
            Log.w(TAG, "[Migration] copiado tema e regras para o novo armazenamento");
        }

        ModZip.writeUtf8(marker, "1");
    }

    private static void copyAsset(File fromDir, File toDir, JSONObject theme, String key) {
        String raw = theme.optString(key, "");
        if (raw.isEmpty()) return;
        File src = new File(raw);
        if (!src.isAbsolute()) src = new File(fromDir, raw);
        if (!src.isFile()) return;
        try {
            File dst = new File(toDir, src.getName());
            ModZip.copyRecursive(src, dst);
            theme.put(key, src.getName());
        } catch (Exception e) {
            Log.w(TAG, "[Migration] asset " + key + ": " + e.getMessage());
        }
    }
}
