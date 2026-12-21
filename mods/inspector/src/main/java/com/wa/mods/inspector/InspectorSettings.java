package com.wa.mods.inspector;

import com.wa.mods.api.Screen;
import com.wa.mods.api.ScreenUi;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** The inspector's rules screen: the bubble toggle, the rules list and detail, and .wapack sharing. */
final class InspectorSettings implements Screen {
    @Override
    public void build(ScreenUi ui, String sub) {
        if (sub != null && sub.startsWith("rule:")) {
            ruleDetail(ui, sub.substring("rule:".length()));
            return;
        }
        root(ui);
    }

    private void root(ScreenUi ui) {
        File dataDir = Main.dataDir();
        android.content.Context c = ui.context();
        RuleRows.Palette pal = new RuleRows.Palette(ui.dark());

        LinearLayout bubble = li(c, "cross", Ui.GREEN, "Bolha nas telas", null, pal);
        bubble.addView(new Widgets.Toggle(c, Config.bubbleEnabled(dataDir), on -> Config.setBubbleEnabled(dataDir, on)));
        ui.custom(bubble);

        LinearLayout fld = Ui.row(c, 7, 10);
        fld.setBackground(Ui.round(ui.dark() ? Ui.RAISED : 0xFFF0F2F5, 18, c));
        Ui.add(fld, Ui.icon(c, "search", 14, pal.muted), 0);
        EditText q = new EditText(c);
        q.setBackground(null);
        q.setPadding(0, 0, 0, 0);
        q.setSingleLine(true);
        q.setIncludeFontPadding(false);
        q.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.mf(c, 11.5f));
        q.setTextColor(pal.text);
        q.setHintTextColor(pal.muted);
        q.setHint("Buscar regra");
        q.setLayoutParams(Ui.fill(1));
        Ui.add(fld, q, 8);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.setMargins(Ui.m(c, 12), Ui.m(c, 4), Ui.m(c, 12), Ui.m(c, 6));
        fld.setLayoutParams(flp);
        LinearLayout fwrap = Ui.column(c);
        fwrap.addView(fld);
        ui.custom(fwrap);

        LinearLayout list = Ui.column(c);
        ui.custom(list);
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            String query = q.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
            int shown = 0;
            for (Rule r : RuleEngine.userRules()) {
                if (!RuleRows.matches(r, query)) continue;
                list.addView(RuleRows.build(c, r, query, pal, null, render[0]));
                shown++;
            }
            if (shown == 0) {
                android.widget.TextView e = Ui.text(c, RuleEngine.userRules().isEmpty()
                        ? "Nenhuma regra. Toque na bolha em uma tela do WhatsApp para criar."
                        : "Nenhuma regra casa com a busca.", pal.muted, 11.5f);
                e.setGravity(android.view.Gravity.CENTER);
                e.setSingleLine(false);
                e.setPadding(Ui.m(c, 16), Ui.m(c, 24), Ui.m(c, 16), Ui.m(c, 24));
                list.addView(e, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        };
        q.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void afterTextChanged(android.text.Editable e) { render[0].run(); }
        });
        render[0].run();

        ui.divider();
        LinearLayout exp = li(c, "upl", pal.muted, "Exportar regras", ".wapack", pal);
        exp.addView(Ui.icon(c, "chev", 14, pal.muted));
        exp.setOnClickListener(v -> exportRules(ui));
        ui.custom(exp);
        LinearLayout imp = li(c, "dl", pal.muted, "Importar regras", ".wapack", pal);
        imp.addView(Ui.icon(c, "chev", 14, pal.muted));
        imp.setOnClickListener(v -> importRules(ui));
        ui.custom(imp);
        LinearLayout del = li(c, "del", Ui.DANGER, "Remover todas", null, pal);
        ((android.widget.TextView) ((LinearLayout) del.getChildAt(1)).getChildAt(0)).setTextColor(Ui.DANGER);
        del.setOnClickListener(v -> ui.confirm("Remover todas as regras?", "Isto apaga todas as regras desta conta.", () -> {
            RuleEngine.clearUser(dataDir);
            ui.rebuild();
        }));
        ui.custom(del);
    }

    /** List row with a 13px label: icon 18, gap 12, padding 8/16, min height 44. */
    private static LinearLayout li(android.content.Context c, String icon, int iconColor, String label, String sub, RuleRows.Palette pal) {
        LinearLayout r = Ui.row(c, 8, 16);
        r.setMinimumHeight(Ui.m(c, 44));
        r.addView(Ui.icon(c, icon, 18, iconColor));
        LinearLayout lt = Ui.column(c);
        lt.setLayoutParams(Ui.fill(1));
        lt.addView(Ui.text(c, label, pal.text, 13));
        if (sub != null) Ui.add(lt, Ui.mono(c, sub, pal.muted, 10), 2);
        Ui.add(r, lt, 12);
        r.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return r;
    }

    private void ruleDetail(ScreenUi ui, String id) {
        Rule r = RuleEngine.find(id);
        if (r == null) {
            ui.note("Regra não encontrada.");
            return;
        }
        File dataDir = Main.dataDir();
        ui.row("eye", "Usar regra").toggle(r.enabled, on -> {
            RuleEngine.setEnabled(id, on, dataDir);
            ui.rebuild();
        }).add();

        ui.divider();
        ui.scope("Alvo");
        ui.row("code", "Elemento").mono().value(r.target()).add();
        ui.row("extension", "Tela").value(r.screen).add();

        ui.scope("Ajustes");
        for (String[] ch : r.changes()) {
            ui.row("palette", ch[0]).mono().value(ch[1] + " → " + ch[2]).add();
        }

        ui.divider();
        ui.row("delete", "Remover regra").danger().onClick(() ->
                ui.confirm("Remover esta regra?", r.target(), () -> {
                    RuleEngine.remove(id, dataDir);
                    ui.back();
                })).add();
    }

    // --- .wapack export/import ---

    private void exportRules(ScreenUi ui) {
        ui.exportFile("regras_inspetor.wapack", out -> {
            try (ZipOutputStream zos = new ZipOutputStream(out)) {
                JSONObject manifest = new JSONObject();
                manifest.put("kind", "pack");
                manifest.put("id", "regras-exportadas");
                manifest.put("name", "Regras do inspetor");
                manifest.put("version", "1.0.0");
                manifest.put("type", "wa.inspector.rules");
                zipText(zos, "manifest.json", manifest.toString(2));
                JSONArray arr = new JSONArray();
                for (Rule r : RuleEngine.userRules()) arr.put(r.toJson());
                zipText(zos, "rules.json", new JSONObject().put("rules", arr).toString(2));
            } catch (java.io.IOException e) {
                throw e;
            } catch (Exception e) {
                throw new java.io.IOException(e);
            }
        });
    }

    private void importRules(ScreenUi ui) {
        File dataDir = Main.dataDir();
        ui.pickFile("*/*", uri -> {
            try (ZipInputStream zis = new ZipInputStream(ui.context().getContentResolver().openInputStream(uri))) {
                ZipEntry e;
                String rulesJson = null;
                while ((e = zis.getNextEntry()) != null) {
                    if (!e.isDirectory() && e.getName().endsWith("rules.json")) {
                        rulesJson = readAll(zis);
                    }
                    zis.closeEntry();
                }
                if (rulesJson != null) {
                    mergeRules(dataDir, rulesJson);
                    Main.reloadRules();
                    ui.rebuild();
                }
            } catch (Throwable ignored) {
            }
        });
    }

    private void mergeRules(File dataDir, String rulesJson) throws Exception {
        File file = new File(dataDir, "rules.json");
        JSONArray existing = new JSONArray();
        if (file.isFile()) {
            JSONArray cur = new JSONObject(readFile(file)).optJSONArray("rules");
            if (cur != null) existing = cur;
        }
        JSONArray incoming = new JSONObject(rulesJson).optJSONArray("rules");
        if (incoming != null) {
            for (int i = 0; i < incoming.length(); i++) existing.put(incoming.get(i));
        }
        //noinspection ResultOfMethodCallIgnored
        dataDir.mkdirs();
        try (FileOutputStream fos = new FileOutputStream(file, false)) {
            fos.write(new JSONObject().put("rules", existing).toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void zipText(ZipOutputStream zos, String name, String content) throws Exception {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString("UTF-8");
    }

    private static String readFile(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            return readAll(fis);
        }
    }
}
