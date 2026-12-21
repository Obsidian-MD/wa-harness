package com.wa.harness.settings;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.os.Environment;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.Toast;

import com.wa.mods.api.Exporter;
import com.wa.mods.api.FilePick;
import com.wa.mods.api.Row;
import com.wa.mods.api.ScreenUi;
import com.wa.mods.api.ToggleListener;

import java.io.File;
import java.io.FileOutputStream;

/**
 * Bridges a mod's {@link ScreenUi} to the harness {@link WaSettingsUi}, so a mod builds list screens
 * with the same look as the built-in ones without depending on harness internals. Subscreens, pick,
 * export and confirm route back through the host activity.
 */
final class ModScreenHost implements ScreenUi {
    private final Activity act;
    private final Context host;
    private final WaSettingsUi ui;
    private final LinearLayout col;
    private final String modId;
    private final String key;

    ModScreenHost(Activity act, Context host, WaSettingsUi ui, LinearLayout col, String modId, String key) {
        this.act = act;
        this.host = host;
        this.ui = ui;
        this.col = col;
        this.modId = modId;
        this.key = key;
    }

    @Override public Row row(String icon, CharSequence label) {
        return new RowAdapter(ui.row(icon, label));
    }

    @Override public void scope(String title) { col.addView(ui.scope(title)); }

    @Override public void divider() { col.addView(ui.divider()); }

    @Override public void note(CharSequence text) { col.addView(ui.note(text.toString())); }

    @Override public void custom(View view) { col.addView(view); }

    @Override public void open(String sub) {
        WaSettingsHost.open(act, WaSettingsScreens.MOD_SCREEN + modId + ":" + key + "/" + sub);
    }

    @Override public void back() { act.onBackPressed(); }

    @Override public void rebuild() { WaSettingsHost.rebuild(act); }

    @Override public void pickFile(String mimeType, FilePick callback) {
        String token = WaPickerActivity.register(callback);
        act.startActivity(new android.content.Intent(host, WaPickerActivity.class)
                .putExtra(WaPickerActivity.EXTRA_TOKEN, token)
                .putExtra(WaPickerActivity.EXTRA_MIME, mimeType == null ? "*/*" : mimeType));
    }

    @Override public void exportFile(String suggestedName, Exporter writer) {
        new Thread(() -> {
            String msg;
            try {
                File dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS);
                if (dir == null || (!dir.isDirectory() && !dir.mkdirs())) {
                    dir = new File(host.getExternalFilesDir(null), "exports");
                    //noinspection ResultOfMethodCallIgnored
                    dir.mkdirs();
                }
                File out = new File(dir, suggestedName);
                try (FileOutputStream fos = new FileOutputStream(out, false)) {
                    writer.write(fos);
                }
                msg = "Exportado: " + out.getAbsolutePath();
            } catch (Throwable t) {
                msg = "Falha: " + t.getMessage();
            }
            String m = msg;
            act.runOnUiThread(() -> Toast.makeText(act, m, Toast.LENGTH_LONG).show());
        }, "ModExport").start();
    }

    @Override public void confirm(String title, String message, Runnable onConfirm) {
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setMessage(message)
                .setPositiveButton("OK", (d, w) -> onConfirm.run())
                .setNegativeButton("Cancelar", null)
                .show();
    }

    @Override public Context context() { return host; }

    @Override public void textDialog(String title, CharSequence text) {
        android.widget.TextView tv = new android.widget.TextView(act);
        tv.setText(text);
        tv.setTextIsSelectable(true);
        tv.setTextSize(11f);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(12));
        android.widget.ScrollView scroll = new android.widget.ScrollView(act);
        scroll.addView(tv);
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton("Fechar", null)
                .setNeutralButton("Copiar", (d, w) -> {
                    android.content.ClipboardManager cm = host.getSystemService(android.content.ClipboardManager.class);
                    if (cm != null) cm.setPrimaryClip(android.content.ClipData.newPlainText(title, text));
                })
                .show();
    }

    @Override public void toast(CharSequence text) {
        Toast.makeText(act, text, Toast.LENGTH_LONG).show();
    }

    @Override public boolean dark() { return ui.p.dark; }

    private final class RowAdapter implements Row {
        private final WaSettingsUi.Row r;

        RowAdapter(WaSettingsUi.Row r) { this.r = r; }

        @Override public Row chevron() { r.chevron(); return this; }
        @Override public Row value(CharSequence text) { r.value(text); return this; }
        @Override public Row swatch(int color) { r.swatch(color); return this; }
        @Override public Row toggle(boolean checked, ToggleListener l) { r.toggle(checked, l::onChanged); return this; }
        @Override public Row mono() { r.mono(); return this; }
        @Override public Row danger() { r.danger(); return this; }
        @Override public Row state(boolean on) { r.state(on); return this; }
        @Override public Row onClick(Runnable action) { r.onClick(action); return this; }
        @Override public Row add() { r.addTo(col); return this; }
    }
}
