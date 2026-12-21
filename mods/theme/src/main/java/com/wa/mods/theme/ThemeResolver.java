package com.wa.mods.theme;

import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.util.SparseIntArray;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.util.List;

/**
 * Builds a {@link ThemeConfig} from the mod's {@code theme.json} overlaid by enabled {@code wa.theme}
 * packs, then resolves the WhatsApp color resource ids to override through {@link WdsTokenResolver}.
 */
final class ThemeResolver {
    private ThemeResolver() {}

    private static final class State {
        boolean enabled = true;
        int surfaceBg, surfaceElevated, toolbarBg, toolbarTitle, primaryText, secondaryText,
                accent, fabBg, outgoingBubble, incomingBubble, chatWallpaperBg, linkAndTick;
        int textScale = 100;
        String customFontPath, chatWallpaperPath;
    }

    /** @param packThemeFiles theme.json files from enabled packs, applied before the user's own. */
    static ThemeConfig resolve(File dataDir, List<File> packThemeFiles, Resources baseRes, int rootThemeResId) {
        State s = new State();
        for (File pack : packThemeFiles) {
            applyJson(s, readJson(pack), pack.getParentFile());
        }
        File userTheme = new File(dataDir, "theme.json");
        if (userTheme.isFile()) {
            applyJson(s, readJson(userTheme), dataDir);
        }

        if (!s.enabled) {
            return ThemeConfig.DISABLED;
        }
        WdsTokenResolver.ResolvedTokens tokens = WdsTokenResolver.resolve(baseRes, rootThemeResId);
        SparseIntArray overrides = WdsTokenResolver.buildColorOverrides(
                tokens, s.surfaceBg, s.surfaceElevated, s.primaryText, s.secondaryText, s.accent,
                s.outgoingBubble, s.incomingBubble, s.chatWallpaperBg, s.linkAndTick);
        Typeface font = loadTypeface(s.customFontPath);
        Bitmap wallpaper = loadWallpaper(s.chatWallpaperPath);
        return new ThemeConfig(true, s.surfaceBg, s.surfaceElevated, s.toolbarBg, s.toolbarTitle,
                s.primaryText, s.secondaryText, s.accent, s.fabBg, s.outgoingBubble, s.incomingBubble,
                s.chatWallpaperBg, s.linkAndTick, s.textScale, font, wallpaper, overrides);
    }

    private static void applyJson(State s, JSONObject j, File baseDir) {
        if (j == null) return;
        s.enabled = j.optBoolean("enabled", s.enabled);
        s.surfaceBg = color(j, "surfaceBgColor", s.surfaceBg);
        s.surfaceElevated = color(j, "surfaceElevatedColor", s.surfaceElevated);
        s.toolbarBg = color(j, "toolbarBgColor", s.toolbarBg);
        s.toolbarTitle = color(j, "toolbarTitleColor", s.toolbarTitle);
        s.primaryText = color(j, "primaryTextColor", s.primaryText);
        s.secondaryText = color(j, "secondaryTextColor", s.secondaryText);
        s.accent = color(j, "accentColor", s.accent);
        s.fabBg = color(j, "fabBgColor", s.fabBg);
        s.outgoingBubble = color(j, "outgoingBubbleColor", s.outgoingBubble);
        s.incomingBubble = color(j, "incomingBubbleColor", s.incomingBubble);
        s.chatWallpaperBg = color(j, "chatWallpaperBgColor", s.chatWallpaperBg);
        s.linkAndTick = color(j, "linkAndTickColor", s.linkAndTick);
        if (j.has("fontSizeScalePct")) s.textScale = j.optInt("fontSizeScalePct", s.textScale);
        else s.textScale = j.optInt("textScalePct", s.textScale);
        if (j.has("customFontPath")) s.customFontPath = resolvePath(baseDir, j.optString("customFontPath", ""));
        if (j.has("chatWallpaperPath")) s.chatWallpaperPath = resolvePath(baseDir, j.optString("chatWallpaperPath", ""));
    }

    private static String resolvePath(File baseDir, String raw) {
        String t = raw == null ? "" : raw.trim();
        if (t.isEmpty()) return "";
        File f = new File(t);
        return f.isAbsolute() ? t : new File(baseDir, t).getAbsolutePath();
    }

    private static int color(JSONObject j, String key, int fallback) {
        if (!j.has(key)) return fallback;
        Object raw = j.opt(key);
        if (raw instanceof Number) return ((Number) raw).intValue();
        if (raw instanceof String) {
            String hex = ((String) raw).trim();
            if (!hex.isEmpty()) {
                try {
                    return Color.parseColor(hex);
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        return fallback;
    }

    private static Typeface loadTypeface(String path) {
        if (path == null || path.isEmpty()) return null;
        File f = new File(path);
        if (!f.isFile()) return null;
        try {
            return Typeface.createFromFile(f);
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap loadWallpaper(String path) {
        if (path == null || path.isEmpty()) return null;
        File f = new File(path);
        if (!f.isFile()) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            int maxDim = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            while (maxDim / sample > 2048) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opts);
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject readJson(File file) {
        try (FileInputStream fis = new FileInputStream(file); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return new JSONObject(bos.toString("UTF-8"));
        } catch (Exception e) {
            return null;
        }
    }
}
