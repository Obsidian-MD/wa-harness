package com.wa.mods.theme;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import com.wa.mods.api.Row;
import com.wa.mods.api.Screen;
import com.wa.mods.api.ScreenUi;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** The Aparência screen, contributed by the theme mod. Edits {@code theme.json} and reapplies live. */
final class ThemeSettings implements Screen {
    private static final String[][] BASE_COLORS = {
            {"outgoingBubbleColor", "Balão enviado"},
            {"incomingBubbleColor", "Balão recebido"},
            {"toolbarBgColor", "Barra superior"},
            {"fabBgColor", "Botão e acento"},
            {"chatWallpaperBgColor", "Fundo do chat"},
            {"linkAndTickColor", "Links e ticks"},
            {"toolbarTitleColor", "Texto da barra"},
    };

    private final Main mod;

    ThemeSettings(Main mod) {
        this.mod = mod;
    }

    @Override
    public void build(ScreenUi ui, String sub) {
        if (sub != null && sub.startsWith("color:")) {
            colorScreen(ui, sub.substring("color:".length()));
            return;
        }
        if ("font".equals(sub)) {
            fontScaleScreen(ui);
            return;
        }
        root(ui);
    }

    private void root(ScreenUi ui) {
        JSONObject theme = read();
        ui.row("palette", "Usar personalização").toggle(theme.optBoolean("enabled", true), on -> {
            put(theme, "enabled", on);
            save(theme);
            ui.rebuild();
        }).add();
        ui.row("download", "Exportar tema").value(".wapack").onClick(() -> exportTheme(ui)).add();
        ui.row("upload", "Importar tema").value(".wapack").onClick(() -> importTheme(ui)).add();

        ui.divider();
        ui.scope("Fonte");
        int scale = clampScale(theme.optInt("fontSizeScalePct", 100));
        ui.row("size", "Tamanho").value(scale + "%").onClick(() -> ui.open("font")).add();
        String font = theme.optString("customFontPath", "").trim();
        ui.row("font", "Arquivo").value(font.isEmpty() ? "Padrão" : new File(font).getName())
                .onClick(() -> pickInto(ui, "customFontPath", "custom_font.ttf", "*/*")).add();
        if (!font.isEmpty()) {
            ui.row("delete", "Remover fonte").danger().onClick(() -> clearKey(ui, "customFontPath")).add();
        }

        ui.divider();
        ui.scope("Wallpaper");
        String wall = theme.optString("chatWallpaperPath", "").trim();
        ui.row("wallpaper", "Imagem").value(wall.isEmpty() ? "Cor sólida" : new File(wall).getName())
                .onClick(() -> pickInto(ui, "chatWallpaperPath", "custom_wallpaper.img", "image/*")).add();
        if (!wall.isEmpty()) {
            ui.row("delete", "Remover wallpaper").danger().onClick(() -> clearKey(ui, "chatWallpaperPath")).add();
        }

        ui.divider();
        ui.scope("Cores base");
        for (String[] c : BASE_COLORS) {
            String hex = theme.optString(c[0], "").trim();
            Row row = ui.row("palette", c[1]);
            Integer parsed = parseColor(hex);
            if (parsed != null) row.swatch(parsed);
            else row.value("Padrão");
            row.onClick(() -> ui.open("color:" + c[0])).add();
        }
    }

    private void fontScaleScreen(ScreenUi ui) {
        JSONObject theme = read();
        int current = clampScale(theme.optInt("fontSizeScalePct", 100));
        Context c = ui.context();
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(c, 24);
        box.setPadding(pad, dp(c, 16), pad, dp(c, 8));
        TextView label = new TextView(c);
        label.setText(current + "%");
        label.setTextColor(ui.dark() ? 0xFFE9EDEF : 0xFF111B21);
        label.setTextSize(16f);
        SeekBar bar = new SeekBar(c);
        bar.setMax(60);
        bar.setProgress(current - 80);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int p, boolean u) { label.setText((80 + p) + "%"); }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        box.addView(label);
        box.addView(bar);
        ui.custom(box);
        ui.row("ok", "Aplicar").onClick(() -> {
            put(theme, "fontSizeScalePct", 80 + bar.getProgress());
            save(theme);
            ui.back();
        }).add();
    }

    private void colorScreen(ScreenUi ui, String key) {
        JSONObject theme = read();
        String current = theme.optString(key, "").trim();
        Context c = ui.context();
        EditText input = new EditText(c);
        input.setHint("#RRGGBB ou #AARRGGBB");
        input.setText(current);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        input.setTextColor(ui.dark() ? 0xFFE9EDEF : 0xFF111B21);
        input.setHintTextColor(0xFF8696A0);
        int pad = dp(c, 24);
        input.setPadding(pad, dp(c, 12), pad, dp(c, 12));
        ui.custom(input);
        ui.row("ok", "Aplicar").onClick(() -> {
            Integer parsed = parseColor(input.getText().toString().trim());
            if (parsed == null) return;
            put(theme, key, String.format("#%08X", parsed));
            if ("fabBgColor".equals(key)) put(theme, "accentColor", String.format("#%08X", parsed));
            save(theme);
            ui.back();
        }).add();
        ui.row("delete", "Padrão").danger().onClick(() -> {
            theme.remove(key);
            if ("fabBgColor".equals(key)) theme.remove("accentColor");
            save(theme);
            ui.back();
        }).add();
    }

    // --- actions ---

    private void pickInto(ScreenUi ui, String key, String destName, String mime) {
        ui.pickFile(mime, uri -> {
            try {
                File dst = new File(mod.ctx().dataDir(), destName);
                copyUri(ui.context(), uri, dst);
                JSONObject theme = read();
                put(theme, key, dst.getName());
                save(theme);
            } catch (Throwable ignored) {
            }
        });
    }

    private void clearKey(ScreenUi ui, String key) {
        JSONObject theme = read();
        theme.remove(key);
        save(theme);
        ui.rebuild();
    }

    private void exportTheme(ScreenUi ui) {
        ui.exportFile("tema_wa.wapack", out -> {
            try (ZipOutputStream zos = new ZipOutputStream(out)) {
                JSONObject manifest = new JSONObject();
                manifest.put("kind", "pack");
                manifest.put("id", "tema-exportado");
                manifest.put("name", "Tema exportado");
                manifest.put("version", "1.0.0");
                manifest.put("type", "wa.theme");
                zipText(zos, "manifest.json", manifest.toString(2));
                File theme = mod.themeFile();
                if (theme.isFile()) zipFile(zos, "theme.json", theme);
                JSONObject tj = read();
                zipAsset(zos, tj.optString("chatWallpaperPath", ""));
                zipAsset(zos, tj.optString("customFontPath", ""));
            } catch (java.io.IOException e) {
                throw e;
            } catch (Exception e) {
                throw new java.io.IOException(e);
            }
        });
    }

    private void importTheme(ScreenUi ui) {
        ui.pickFile("*/*", uri -> {
            try {
                File data = mod.ctx().dataDir();
                try (ZipInputStream zis = new ZipInputStream(ui.context().getContentResolver().openInputStream(uri))) {
                    ZipEntry e;
                    while ((e = zis.getNextEntry()) != null) {
                        if (e.isDirectory() || e.getName().contains("..")) { zis.closeEntry(); continue; }
                        String name = e.getName();
                        if (name.equals("manifest.json")) { zis.closeEntry(); continue; }
                        File dst = new File(data, new File(name).getName());
                        try (FileOutputStream fos = new FileOutputStream(dst, false)) {
                            copy(zis, fos);
                        }
                        zis.closeEntry();
                    }
                }
                mod.reapply();
                ui.rebuild();
            } catch (Throwable ignored) {
            }
        });
    }

    private void zipAsset(ZipOutputStream zos, String raw) throws Exception {
        if (raw == null || raw.trim().isEmpty()) return;
        File f = new File(raw.trim());
        if (!f.isAbsolute()) f = new File(mod.ctx().dataDir(), raw.trim());
        if (f.isFile()) zipFile(zos, f.getName(), f);
    }

    // --- theme.json IO ---

    private JSONObject read() {
        File f = mod.themeFile();
        if (f.isFile()) {
            try {
                return new JSONObject(readUtf8(f));
            } catch (Exception ignored) {
            }
        }
        JSONObject j = new JSONObject();
        put(j, "enabled", true);
        put(j, "fontSizeScalePct", 100);
        return j;
    }

    private void save(JSONObject theme) {
        try {
            writeUtf8(mod.themeFile(), theme.toString(2));
        } catch (Exception ignored) {
        }
        mod.reapply();
    }

    // --- helpers ---

    private static int clampScale(int v) {
        return Math.max(80, Math.min(140, v));
    }

    private static Integer parseColor(String hex) {
        if (hex == null || hex.isEmpty()) return null;
        try {
            return Color.parseColor(hex);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static void put(JSONObject o, String key, Object value) {
        try {
            o.put(key, value);
        } catch (Exception ignored) {
        }
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private static void copyUri(Context c, Uri uri, File dst) throws Exception {
        try (InputStream in = c.getContentResolver().openInputStream(uri); FileOutputStream out = new FileOutputStream(dst, false)) {
            if (in == null) throw new Exception("uri");
            copy(in, out);
        }
    }

    private static void zipText(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static void zipFile(ZipOutputStream zos, String name, File file) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        try (InputStream in = new java.io.FileInputStream(file)) {
            copy(in, zos);
        }
        zos.closeEntry();
    }

    private static String readUtf8(File f) throws Exception {
        try (InputStream in = new java.io.FileInputStream(f); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            copy(in, bos);
            return bos.toString("UTF-8");
        }
    }

    private static void writeUtf8(File f, String s) throws Exception {
        File parent = f.getParentFile();
        if (parent != null) //noinspection ResultOfMethodCallIgnored
            parent.mkdirs();
        try (FileOutputStream out = new FileOutputStream(f, false)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void copy(InputStream in, OutputStream out) throws Exception {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
    }
}
