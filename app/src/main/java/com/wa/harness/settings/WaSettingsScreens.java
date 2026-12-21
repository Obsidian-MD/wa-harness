package com.wa.harness.settings;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.PowerManager;
import android.provider.Settings;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.wa.harness.NativeBridge;
import com.wa.harness.WaCompanionHttpServer;
import com.wa.harness.WaKeepAliveService;
import com.wa.harness.WaMessageInspectorHook;
import com.wa.harness.WaPackageLocator;
import com.wa.harness.WaRuntime;
import com.wa.harness.clone.WaCloneSettingsSection;
import com.wa.harness.mods.ModRegistry;
import com.wa.harness.mods.WaModLoader;
import com.wa.harness.mods.WaStorage;

import java.io.File;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Content of every WA Harness settings screen. One screen per host activity instance, so the
 * host's own toolbar and Back handle navigation; screens are rebuilt on every resume.
 */
public final class WaSettingsScreens {
    public static final String HOME = "home";
    static final String MODS = "mods";
    static final String BACKGROUND = "background";
    static final String CLONES = "clones";
    static final String DIAG = "diag";
    static final String MOD_DETAIL = "moddetail:";
    static final String MOD_SCREEN = "mod:";

    static final String PICK_MOD_INSTALL = "modinstall";

    private final Activity act;
    private final Context host;
    private final WaSettingsUi ui;
    private final File sandbox;
    final String screen;

    WaSettingsScreens(Activity act, String screen, WaSettingsUi.Palette palette) {
        this.act = act;
        this.screen = screen == null ? HOME : screen;
        Context h = WaRuntime.get().getHostContext();
        this.host = h != null ? h : act;
        this.ui = new WaSettingsUi(act, palette);
        this.sandbox = sandbox(host);
    }

    public static View content(Activity act, String screen, WaSettingsUi.Palette palette) {
        return new WaSettingsScreens(act, screen, palette).build();
    }

    public static String title(String screen) {
        if (screen == null) return "WA Harness";
        if (screen.startsWith(MOD_DETAIL)) {
            WaModLoader.Item item = findModItem(screen.substring(MOD_DETAIL.length()));
            return item != null ? item.manifest.name : "Mod";
        }
        if (screen.startsWith(MOD_SCREEN)) {
            ModRegistry.Entry e = modEntry(screen);
            if (e == null) return "WA Harness";
            int slash = screen.indexOf('/');
            String sub = slash >= 0 ? e.screen.title(screen.substring(slash + 1)) : null;
            return sub != null ? sub : e.title;
        }
        switch (screen) {
            case MODS: return "Mods e pacotes";
            case BACKGROUND: return "Segundo plano";
            case CLONES: return "Cópias do harness";
            case DIAG: return "Diagnóstico";
            default: return "WA Harness";
        }
    }

    View build() {
        LinearLayout col = ui.column();
        try {
            if (screen.startsWith(MOD_DETAIL)) modDetail(col, screen.substring(MOD_DETAIL.length()));
            else if (screen.startsWith(MOD_SCREEN)) modScreen(col);
            else switch (screen) {
                case MODS: mods(col); break;
                case BACKGROUND: background(col); break;
                case CLONES: clones(col); break;
                case DIAG: diag(col); break;
                default: home(col);
            }
        } catch (Throwable t) {
            col.addView(ui.note("Falha ao montar a tela: " + t));
        }
        return col;
    }

    /** Parse {@code mod:<modId>:<key>[/sub]}. */
    private static ModRegistry.Entry modEntry(String screen) {
        String rest = screen.substring(MOD_SCREEN.length());
        int slash = rest.indexOf('/');
        if (slash >= 0) rest = rest.substring(0, slash);
        int colon = rest.indexOf(':');
        if (colon < 0) return null;
        return ModRegistry.get().entry(rest.substring(0, colon), rest.substring(colon + 1));
    }

    private void modScreen(LinearLayout col) {
        ModRegistry.Entry entry = modEntry(screen);
        if (entry == null) {
            col.addView(ui.note("Este mod não está mais ativo."));
            return;
        }
        String rest = screen.substring(MOD_SCREEN.length());
        int slash = rest.indexOf('/');
        String sub = slash >= 0 ? rest.substring(slash + 1) : "";
        ModScreenHost screenHost = new ModScreenHost(act, this.host, ui, col, entry.modId, entry.key);
        entry.screen.build(screenHost, sub);
    }

    private void go(String target) {
        WaSettingsHost.open(act, target);
    }

    private void refresh() {
        WaSettingsHost.rebuild(act);
    }

    /** Built-in category ids mods can also target. New ids from mods render as their own sections. */
    static final String CAT_DEBUG = "debug";
    static final String CAT_PERSONALIZATION = "personalization";
    static final String CAT_SYSTEM = "system";

    private void home(LinearLayout col) {
        col.addView(ui.scope("Depuração"));
        ui.row("bug", "Diagnóstico").chevron().onClick(() -> go(DIAG)).addTo(col);
        modEntries(col, CAT_DEBUG);

        col.addView(ui.divider());
        col.addView(ui.scope("Personalização"));
        modEntries(col, CAT_PERSONALIZATION);

        // Categories a mod invented (anything that is not built-in), between Personalization and System.
        Set<String> builtin = new LinkedHashSet<>();
        Collections.addAll(builtin, CAT_DEBUG, CAT_PERSONALIZATION, CAT_SYSTEM);
        for (ModRegistry.Category cat : ModRegistry.get().categories()) {
            if (builtin.contains(cat.id)) continue;
            col.addView(ui.divider());
            col.addView(ui.scope(cat.title));
            modEntries(col, cat.id);
        }

        col.addView(ui.divider());
        col.addView(ui.scope("Sistema"));
        ui.row("copy", "Cópias do harness").chevron().onClick(() -> go(CLONES)).addTo(col);
        boolean anyMod = false;
        for (WaModLoader.Item m : WaModLoader.get().scanMods()) anyMod |= m.enabled;
        ui.row("extension", "Mods e pacotes").state(anyMod).chevron().onClick(() -> go(MODS)).addTo(col);
        ui.row("battery", "Segundo plano").state(batteryUnrestricted()).chevron().onClick(() -> go(BACKGROUND)).addTo(col);
        modEntries(col, CAT_SYSTEM);
    }

    /** Append the entries mods contributed to a category, alphabetically. */
    private void modEntries(LinearLayout col, String categoryId) {
        for (ModRegistry.Entry e : ModRegistry.get().entriesFor(categoryId)) {
            WaSettingsUi.Row row = ui.row(e.icon, e.title);
            if (e.state != null) {
                Boolean s = e.state.get();
                if (s != null) row.state(s);
            }
            row.chevron().onClick(() -> go(MOD_SCREEN + e.modId + ":" + e.key)).addTo(col);
        }
    }

    /** Agnostic manager: it installs, toggles, exports and removes; it never reads what a mod does. */
    private void mods(LinearLayout col) {
        ui.row("add", "Instalar de um arquivo").value(".wamod · .wapack").onClick(() -> pick(PICK_MOD_INSTALL, "*/*")).addTo(col);

        List<WaModLoader.Item> mods = WaModLoader.get().scanMods();
        List<WaModLoader.Item> packs = WaModLoader.get().scanPacks();

        col.addView(ui.divider());
        col.addView(ui.scope("Mods"));
        if (mods.isEmpty()) col.addView(ui.note("Nenhum mod instalado."));
        for (WaModLoader.Item mod : mods) {
            ui.row("extension", mod.manifest.name).state(mod.enabled).value(mod.manifest.version)
                    .chevron().onClick(() -> go(MOD_DETAIL + mod.manifest.id)).addTo(col);
        }

        col.addView(ui.divider());
        col.addView(ui.scope("Pacotes"));
        if (packs.isEmpty()) col.addView(ui.note("Nenhum pacote instalado."));
        for (WaModLoader.Item pack : packs) {
            String reader = readerName(mods, pack.manifest.type);
            ui.row("pack", pack.manifest.name).value(reader).state(pack.enabled).toggle(pack.enabled, on -> run(() -> {
                WaModLoader.get().setEnabled(pack, on);
                refresh();
            })).addTo(col);
        }

        col.addView(ui.divider());
        String folder = WaStorage.root(host).getAbsolutePath();
        ui.row("folder", "Pasta").value(folder).onClick(() -> copy("wa_mods_dir", folder)).addTo(col);
        ui.row("refresh", "Reler a pasta").onClick(this::refresh).addTo(col);
        if (!WaStorage.hasAllFilesAccess()) {
            col.addView(ui.note("Sem acesso a todos os arquivos: a pasta pública /sdcard/WaHarness fica indisponível."));
            ui.row("folder", "Permitir acesso aos arquivos").onClick(this::requestAllFilesAccess).addTo(col);
        }
    }

    private static String readerName(List<WaModLoader.Item> mods, String type) {
        if (type == null || type.isEmpty()) return "";
        for (WaModLoader.Item m : mods) if (m.manifest.handles(type)) return m.manifest.name;
        return "sem leitor";
    }

    private void modDetail(LinearLayout col, String modId) {
        WaModLoader.Item item = findModItem(modId);
        if (item == null) {
            col.addView(ui.note("Mod não encontrado."));
            return;
        }
        ui.row("extension", "Ativo").toggle(item.enabled, on -> run(() -> {
            WaModLoader.get().setEnabled(item, on);
            if (!item.manifest.entrySo.isEmpty() && !on) toast("Reabra o app para descarregar o mod nativo");
            refresh();
        })).addTo(col);

        col.addView(ui.divider());
        ui.row("info", "Versão").value(item.manifest.version).addTo(col);
        ui.row("code", "ID").value(item.manifest.id).addTo(col);
        if (!item.manifest.author.isEmpty()) ui.row("info", "Autor").value(item.manifest.author).addTo(col);
        int packCount = 0;
        for (String t : item.manifest.packTypes) packCount += WaModLoader.get().packsOfType(t).size();
        if (!item.manifest.packTypes.isEmpty()) ui.row("pack", "Pacotes").value(String.valueOf(packCount)).addTo(col);
        ui.row("folder", "Pasta").value("mods/" + item.dir.getName()).addTo(col);

        col.addView(ui.divider());
        ui.row("download", "Exportar").value(".wamod").onClick(() -> background(() ->
                "Exportado: " + WaModLoader.get().exportMod(item).getAbsolutePath())).addTo(col);
        ui.row("delete", "Remover").danger().onClick(() -> confirm("Remover " + item.manifest.name + "?", "Remover", () -> {
            WaModLoader.get().remove(item);
            act.onBackPressed();
        })).addTo(col);
    }

    static WaModLoader.Item findModItem(String modId) {
        for (WaModLoader.Item m : WaModLoader.get().scanMods()) if (m.manifest.id.equals(modId)) return m;
        for (WaModLoader.Item p : WaModLoader.get().scanPacks()) if (p.manifest.id.equals(modId)) return p;
        return null;
    }

    private void requestAllFilesAccess() {
        try {
            act.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + host.getOpPackageName())));
        } catch (Throwable t) {
            try {
                act.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
            } catch (Throwable t2) {
                toast("Não foi possível abrir as configurações de acesso a arquivos");
            }
        }
    }

    private void background(LinearLayout col) {
        boolean free = batteryUnrestricted();
        ui.row("battery", "Bateria").state(free).value(free ? "Sem restrição" : "Otimizada").onClick(this::requestBatteryExemption).addTo(col);
        ui.row("play", "Serviço em segundo plano").onClick(() -> {
            WaKeepAliveService.ensureStarted(host);
            toast("Serviço acionado");
        }).addTo(col);

        col.addView(ui.divider());
        col.addView(ui.scope("Servidor QR"));
        WaCompanionHttpServer.ensureStarted(null);
        ui.row("qr", "Porta").state(WaCompanionHttpServer.isRunning()).value(String.valueOf(WaCompanionHttpServer.port())).addTo(col);
        String url = primaryUrl();
        ui.row("link", "Endereço").value(url).onClick(() -> copy("wa_qr_url", url)).addTo(col);

        col.addView(ui.divider());
        col.addView(ui.scope("Arquivos"));
        String dir = WaMessageInspectorHook.getRawJsonSaveDirDisplay(host);
        ui.row("folder", "Raw JSON").value(dir).onClick(() -> copy("wa_raw_json_dir", dir)).addTo(col);
    }

    private void clones(LinearLayout col) {
        TextView status = ui.note("");
        status.setVisibility(View.GONE);
        ui.row("add", "Criar cópia").onClick(() -> WaCloneSettingsSection.start(act, msg -> {
            status.setText(msg);
            status.setVisibility(View.VISIBLE);
        })).addTo(col);
        // copies are signed with the main harness's keystore key, so only it can update them
        boolean main = com.wa.harness.clone.WaApkCloner.BASE_PACKAGE.equals(host.getOpPackageName());
        java.util.List<Integer> copies = main ? WaCloneSettingsSection.installed(host) : java.util.List.of();
        if (!copies.isEmpty()) {
            col.addView(ui.divider());
            col.addView(ui.scope("Instaladas"));
            for (int n : copies) {
                boolean old = WaCloneSettingsSection.outdated(host, n);
                ui.row("copy", com.wa.harness.clone.WaApkCloner.labelFor(n)).state(!old)
                        .value(old ? "Desatualizada" : "Atualizada").addTo(col);
            }
            ui.row("refresh", "Atualizar cópias").onClick(() -> WaCloneSettingsSection.updateAll(act, msg -> {
                status.setText(msg);
                status.setVisibility(View.VISIBLE);
            })).addTo(col);
        }
        col.addView(status);
    }

    private void diag(LinearLayout col) {
        WaPackageLocator.WaPackageInfo pkg = WaRuntime.get().getPkgInfo();
        String version = pkg != null ? pkg.versionName + " (" + pkg.longVersionCode + ")" : "n/a";
        ui.row("info", "WhatsApp").value(version).onClick(() -> copy("wa_version", version)).addTo(col);
        ui.row("chip", "Mapas de memória").chevron().onClick(() -> {
            NativeBridge.ensureLoaded();
            textDialog("Mapas de memória", NativeBridge.nativeScanMaps("wa_mod_probe"));
        }).addTo(col);
    }

    private interface Task {
        void run() throws Exception;
    }

    private interface Job {
        String run() throws Exception;
    }

    private void run(Task task) {
        try {
            task.run();
        } catch (Throwable t) {
            toast("Erro: " + t.getMessage());
        }
    }

    private void background(Job job) {
        new Thread(() -> {
            String msg;
            try {
                msg = job.run();
            } catch (Throwable t) {
                msg = "Falha: " + t.getMessage();
            }
            String m = msg;
            act.runOnUiThread(() -> {
                toast(m);
                refresh();
            });
        }, "WaSettingsJob").start();
    }

    private void toast(String msg) {
        Toast.makeText(act, msg, Toast.LENGTH_LONG).show();
    }

    private void copy(String label, String text) {
        ClipboardManager cm = host.getSystemService(ClipboardManager.class);
        if (cm == null) return;
        cm.setPrimaryClip(ClipData.newPlainText(label, text));
        toast("Copiado");
    }

    private void confirm(String title, String action, Runnable onConfirm) {
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setPositiveButton(action, (d, w) -> onConfirm.run())
                .setNegativeButton("Cancelar", null)
                .show();
    }

    private void textDialog(String title, String text) {
        TextView tv = new TextView(act);
        tv.setText(text);
        tv.setTextIsSelectable(true);
        tv.setTextSize(11f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(ui.dp(24), ui.dp(12), ui.dp(24), ui.dp(12));
        ScrollView scroll = new ScrollView(act);
        scroll.addView(tv);
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton("Fechar", null)
                .setNeutralButton("Copiar", (d, w) -> copy("wa_harness", text))
                .show();
    }

    private void pick(String kind, String mime) {
        act.startActivity(new Intent(host, WaPickerActivity.class)
                .putExtra(WaPickerActivity.EXTRA_KIND, kind)
                .putExtra(WaPickerActivity.EXTRA_MIME, mime));
    }

    /** Applies a picked document; called by WaPickerActivity. Returns the message to show. */
    static String applyPick(Context ctx, String kind, Uri uri) throws Exception {
        switch (kind) {
            case PICK_MOD_INSTALL: {
                WaModLoader.Item item = WaModLoader.get().install(uri);
                return (item.manifest.isPack() ? "Pacote" : "Mod") + " instalado: " + item.manifest.name;
            }
            default:
                return "Tipo desconhecido: " + kind;
        }
    }

    private boolean batteryUnrestricted() {
        PowerManager pm = host.getSystemService(PowerManager.class);
        return pm != null && pm.isIgnoringBatteryOptimizations(host.getOpPackageName());
    }

    @SuppressLint("BatteryLife")
    private void requestBatteryExemption() {
        WaKeepAliveService.ensureStarted(host);
        if (batteryUnrestricted()) {
            toast("A bateria já está sem restrição");
            return;
        }
        try {
            act.startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + host.getOpPackageName())));
        } catch (Throwable t) {
            toast("Não foi possível abrir as configurações de bateria");
        }
    }

    private static String primaryUrl() {
        List<String> urls = WaCompanionHttpServer.getActiveUrls();
        String url = urls.isEmpty() ? "http://127.0.0.1:" + WaCompanionHttpServer.port() + "/" : urls.get(0);
        for (String u : urls) {
            if (!u.contains("127.0.0.1")) {
                url = u;
                break;
            }
        }
        return url.replace(" (via adb forward)", "");
    }

    static File sandbox(Context host) {
        return new File(host.getFilesDir(), "wa_sandbox");
    }
}
