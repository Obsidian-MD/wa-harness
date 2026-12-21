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
import com.wa.harness.clone.WaApkCloner;
import com.wa.harness.clone.WaCloneInfo;
import com.wa.harness.clone.WaCloneSettingsSection;
import com.wa.harness.clone.WaIcons;
import com.wa.harness.clone.WaStatus;
import com.wa.harness.clone.WaUpdater;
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
    static final String ABOUT = "about";
    static final String CLONE = "clone:";
    static final String MOD_STORE = "modstore";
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
        if (screen.startsWith(CLONE)) {
            Context h = WaRuntime.get().getHostContext();
            return h != null ? WaCloneInfo.of(h, Integer.parseInt(screen.substring(CLONE.length()))).name : "Cópia";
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
            case ABOUT: return "Sobre";
            case MOD_STORE: return "Mods disponíveis";
            default: return "WA Harness";
        }
    }

    View build() {
        LinearLayout col = ui.column();
        try {
            if (screen.startsWith(MOD_DETAIL)) modDetail(col, screen.substring(MOD_DETAIL.length()));
            else if (screen.startsWith(MOD_SCREEN)) modScreen(col);
            else if (screen.startsWith(CLONE)) clone(col, Integer.parseInt(screen.substring(CLONE.length())));
            else switch (screen) {
                case MODS: mods(col); break;
                case BACKGROUND: background(col); break;
                case CLONES: clones(col); break;
                case DIAG: diag(col); break;
                case ABOUT: about(col); break;
                case MOD_STORE: modStore(col); break;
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
        WaSettingsUi.Row clonesRow = ui.row("copy", "Cópias do harness");
        if (isMain()) {
            int old = 0;
            for (int n : WaCloneSettingsSection.installed(host)) {
                if (WaApkCloner.signedHere(host, n) && WaCloneSettingsSection.outdated(host, n)) old++;
            }
            if (old > 0) clonesRow.value(old == 1 ? "1 desatualizada" : old + " desatualizadas");
        }
        clonesRow.chevron().onClick(() -> go(CLONES)).addTo(col);
        boolean anyMod = false;
        for (WaModLoader.Item m : WaModLoader.get().scanMods()) anyMod |= m.enabled;
        ui.row("extension", "Mods e pacotes").state(anyMod).chevron().onClick(() -> go(MODS)).addTo(col);
        ui.row("battery", "Segundo plano").state(batteryUnrestricted()).chevron().onClick(() -> go(BACKGROUND)).addTo(col);
        modEntries(col, CAT_SYSTEM);
        WaSettingsUi.Row aboutRow = ui.row("info", "Sobre");
        if (WaUpdater.newer(host, WaUpdater.cached(host))) aboutRow.state(true).value("Atualização disponível");
        aboutRow.chevron().onClick(() -> go(ABOUT)).addTo(col);
        WaUpdater.checkDaily(host, () -> act.runOnUiThread(this::refresh));
        waVersionNotice(col);
    }

    /** Tells once per WhatsApp update that hooks anchored on its code may need checking. */
    private void waVersionNotice(LinearLayout col) {
        WaPackageLocator.WaPackageInfo pkg = WaRuntime.get().getPkgInfo();
        if (pkg == null) return;
        android.content.SharedPreferences prefs = host.getSharedPreferences("wa_harness_updates", Context.MODE_PRIVATE);
        String seen = prefs.getString("wa_version", null);
        String now = pkg.versionName;
        if (seen == null) {
            prefs.edit().putString("wa_version", now).apply();
            return;
        }
        if (seen.equals(now)) return;
        col.addView(ui.divider());
        col.addView(ui.note("O WhatsApp foi atualizado de " + seen + " para " + now + ". Confirme que os mods com "
                + "hooks continuam funcionando (Mods e pacotes). Toque para dispensar."));
        View note = col.getChildAt(col.getChildCount() - 1);
        note.setOnClickListener(v -> {
            prefs.edit().putString("wa_version", now).apply();
            refresh();
        });
    }

    private boolean isMain() {
        return WaApkCloner.BASE_PACKAGE.equals(WaStorage.realPackage(host));
    }

    private void about(LinearLayout col) {
        android.content.pm.PackageInfo self = WaCloneSettingsSection.packageInfo(host, WaStorage.realPackage(host));
        String version = self != null ? self.versionName : "n/a";
        ui.row("info", "Versão do harness").value(version).onClick(() -> copy("wa_harness_version", version)).addTo(col);
        WaPackageLocator.WaPackageInfo pkg = WaRuntime.get().getPkgInfo();
        ui.row("info", "WhatsApp").value(pkg != null ? pkg.versionName : "n/a").addTo(col);
        if (isMain()) {
            int icon = WaIcons.current(host, WaStorage.realPackage(host));
            ui.row("palette", "Ícone do app").picture(ui.drawable(WaIcons.drawableName(icon)))
                    .chevron().onClick(() -> pickIcon(icon, false, (chosen, png) -> run(() -> {
                        WaIcons.apply(host, WaStorage.realPackage(host), chosen);
                        refresh();
                    }))).addTo(col);
        }

        col.addView(ui.divider());
        col.addView(ui.scope("Atualização"));
        WaUpdater.Release r = WaUpdater.cached(host);
        if (WaUpdater.newer(host, r)) {
            ui.row("download", "Atualizar para " + r.version).state(true).onClick(() -> {
                if (!WaCloneSettingsSection.canInstall(act, this::toast, "Atualizar")) return;
                background(() -> {
                    WaUpdater.installHarness(host, r);
                    return "Confirme a instalação. Depois, atualize as cópias.";
                });
            }).addTo(col);
            if (!r.changelog.isEmpty()) col.addView(ui.note(r.changelog));
        } else if (r != null) {
            col.addView(ui.note("Você está na versão mais recente (" + r.version + ")."));
        }
        ui.row("refresh", "Verificar atualização").onClick(() -> background(() -> {
            WaUpdater.Release got = WaUpdater.fetch(host);
            return WaUpdater.newer(host, got) ? "Versão " + got.version + " disponível" : "Nenhuma atualização";
        })).addTo(col);

        col.addView(ui.divider());
        col.addView(ui.scope("Mods"));
        for (WaModLoader.Item m : WaModLoader.get().scanMods()) {
            ui.row("extension", m.manifest.name).state(m.enabled).value(m.manifest.version).addTo(col);
        }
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
        if (WaModLoader.get().needsRelocation()) col.post(this::relocateMods);
        ui.row("download", "Buscar mods").chevron().onClick(() -> go(MOD_STORE)).addTo(col);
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
        ui.row("refresh", "Reler a pasta").onClick(this::relocateMods).addTo(col);
        if (!WaStorage.hasAllFilesAccess()) {
            col.addView(ui.note("Sem acesso a todos os arquivos: a pasta pública /sdcard/WaHarness fica indisponível."));
            ui.row("folder", "Permitir acesso aos arquivos").onClick(this::requestAllFilesAccess).addTo(col);
        }
    }

    /** On the UI thread: mods' onDisable/onEnable may touch views. */
    private void relocateMods() {
        run(() -> {
            toast(WaModLoader.get().relocate());
            refresh();
        });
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
        if (!item.manifest.isPack()) modUpdateRow(col, item.manifest.id, item.manifest.version);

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
        TextView status = statusNote();
        if (!isMain()) {
            col.addView(ui.note("As cópias são criadas e atualizadas pelo harness principal."));
            return;
        }
        watchCopies(col);
        ui.row("add", "Criar cópia").onClick(() -> askName("Nome da cópia",
                WaApkCloner.labelFor(WaApkCloner.nextCloneNumber(host)), name ->
                        pickIcon(WaIcons.DEFAULT, true, (icon, png) ->
                                WaCloneSettingsSection.create(act, name, icon, png, show(status)))))
                .addTo(col);
        List<Integer> copies = WaCloneSettingsSection.installed(host);
        if (!copies.isEmpty()) {
            col.addView(ui.divider());
            col.addView(ui.scope("Instaladas"));
            for (int n : copies) {
                WaCloneInfo info = WaCloneInfo.of(host, n);
                ui.row("copy", info.name).picture(cloneIcon(n, info.icon))
                        .value(cloneState(n)).chevron().onClick(() -> go(CLONE + n)).addTo(col);
            }
            ui.row("refresh", "Atualizar cópias").onClick(() -> WaCloneSettingsSection.updateAll(act, show(status))).addTo(col);
        }
        col.addView(status);
    }

    /** Old key or outdated first; otherwise the connected number, so the list says which copy is which. */
    private String cloneState(int n) {
        if (!WaApkCloner.signedHere(host, n)) return "Chave antiga";
        if (WaCloneSettingsSection.outdated(host, n)) return "Desatualizada";
        WaStatus st = WaStatus.read(n);
        if (st == null) return "Nunca aberta";
        if (!st.registered) return "Não registrada";
        return st.number.isEmpty() ? "Registrada" : st.number;
    }

    private android.graphics.drawable.Drawable cloneIcon(int n, int icon) {
        if (icon == WaIcons.CUSTOM) {
            byte[] png = WaCloneInfo.customIcon(host, n);
            if (png != null) return new android.graphics.drawable.BitmapDrawable(act.getResources(),
                    android.graphics.BitmapFactory.decodeByteArray(png, 0, png.length));
            icon = WaIcons.DEFAULT;
        }
        return ui.drawable(WaIcons.drawableName(icon));
    }

    /** Redraws this screen while it is shown when a copy pushes its status or is installed, updated or removed. */
    private void watchCopies(View view) {
        Context app = com.wa.harness.HostApplication.getInstance();
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable redraw = () -> {
            if (view.isAttachedToWindow()) refresh();
        };
        Runnable later = () -> {
            main.removeCallbacks(redraw);
            main.postDelayed(redraw, 400);
        };
        android.database.ContentObserver observer = new android.database.ContentObserver(main) {
            @Override
            public void onChange(boolean selfChange) {
                later.run();
            }
        };
        android.content.BroadcastReceiver packages = new android.content.BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                Uri data = i.getData();
                if (data != null && data.getSchemeSpecificPart().startsWith(WaApkCloner.BASE_PACKAGE + ".c")) later.run();
            }
        };
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(View v) {
                app.getContentResolver().registerContentObserver(com.wa.harness.clone.WaStatusProvider.root(), true, observer);
                android.content.IntentFilter f = new android.content.IntentFilter();
                f.addAction(Intent.ACTION_PACKAGE_ADDED);
                f.addAction(Intent.ACTION_PACKAGE_REMOVED);
                f.addAction(Intent.ACTION_PACKAGE_REPLACED);
                f.addAction(Intent.ACTION_PACKAGE_CHANGED);
                f.addDataScheme("package");
                app.registerReceiver(packages, f, Context.RECEIVER_EXPORTED);
            }

            @Override
            public void onViewDetachedFromWindow(View v) {
                main.removeCallbacks(redraw);
                app.getContentResolver().unregisterContentObserver(observer);
                app.unregisterReceiver(packages);
            }
        });
    }

    private void clone(LinearLayout col, int n) {
        watchCopies(col);
        String pkgName = WaApkCloner.packageFor(n);
        android.content.pm.PackageInfo pi = WaCloneSettingsSection.packageInfo(host, pkgName);
        File folder = new File(android.os.Environment.getExternalStorageDirectory(), "WaHarness/WaHarness" + n);
        if (pi == null) {
            col.addView(ui.note("Esta cópia não está instalada."));
            if (folder.isDirectory()) {
                ui.row("delete", "Apagar a pasta WaHarness" + n).danger().onClick(() -> confirm(
                        "Apagar " + folder.getAbsolutePath() + "?", "Apagar", () -> background(() -> {
                            deleteTree(folder);
                            return "Pasta apagada";
                        }))).addTo(col);
            }
            return;
        }
        WaCloneInfo info = WaCloneInfo.of(host, n);
        WaStatus st = WaStatus.read(n);
        TextView status = statusNote();
        java.text.DateFormat fmt = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT);

        boolean ours = WaApkCloner.signedHere(host, n);
        if (!ours) {
            col.addView(ui.note("Esta cópia foi assinada por uma instalação anterior do harness principal. O Android "
                    + "não aceita atualizá-la, renomeá-la nem trocar o ícone, e ela não envia o próprio estado ao "
                    + "principal. Ela continua funcionando; para voltar a gerenciar, desinstale e crie de novo (o "
                    + "número precisa ser registrado outra vez)."));
        }
        col.addView(ui.scope("Conta"));
        if (st == null) {
            ui.row("qr", "Número").value("Abra a cópia uma vez").addTo(col);
        } else {
            WaSettingsUi.Row number = ui.row("qr", "Número").state(st.registered).value(st.registered
                    ? (st.number.isEmpty() ? "Registrada" : st.number) : "Não registrada");
            if (!st.number.isEmpty()) number.onClick(() -> copy("wa_clone_number", st.number));
            number.addTo(col);
            if (!st.name.isEmpty()) ui.row("font", "Nome do perfil").value(st.name).addTo(col);
            if (st.registeredAt > 0) ui.row("ok", "Registrada em").value(fmt.format(new java.util.Date(st.registeredAt))).addTo(col);
            ui.row("play", "Última abertura").value(fmt.format(new java.util.Date(st.lastOpened))).addTo(col);
        }

        col.addView(ui.divider());
        col.addView(ui.scope("Informações"));
        ui.row("code", "Pacote").value(pkgName).addTo(col);
        ui.row("info", "Versão").value(pi.versionName).state(!WaCloneSettingsSection.outdated(host, n)).addTo(col);
        if (st != null && !st.whatsappVersion.isEmpty()) ui.row("info", "WhatsApp").value(st.whatsappVersion).addTo(col);
        if (info.created > 0) ui.row("info", "Criada em").value(fmt.format(new java.util.Date(info.created))).addTo(col);
        ui.row("refresh", "Atualizada em").value(fmt.format(new java.util.Date(pi.lastUpdateTime))).addTo(col);

        col.addView(ui.divider());
        col.addView(ui.scope("Ações"));
        ui.row("play", "Abrir").onClick(() -> {
            Intent launch = host.getPackageManager().getLaunchIntentForPackage(pkgName);
            if (launch != null) act.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            else toast("A cópia não tem tela inicial");
        }).addTo(col);
        if (ours) {
            ui.row("download", "Atualizar").onClick(() -> WaCloneSettingsSection.rebuild(act, n, null,
                    WaCloneSettingsSection.KEEP, null, show(status))).addTo(col);
            ui.row("font", "Renomear").value(info.name).onClick(() -> askName("Nome da cópia", info.name,
                    name -> WaCloneSettingsSection.rebuild(act, n, name, WaCloneSettingsSection.KEEP, null, show(status)))).addTo(col);
            ui.row("palette", "Trocar ícone").picture(cloneIcon(n, info.icon)).onClick(() ->
                    pickIcon(info.icon, true, (icon, png) -> WaCloneSettingsSection.rebuild(act, n, null, icon, png, show(status))))
                    .addTo(col);
        }
        ui.row("info", "Informações do app").onClick(() -> act.startActivity(new Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkgName)))).addTo(col);
        ui.row("folder", "Pasta").value(folder.getAbsolutePath()).onClick(() -> copy("wa_clone_dir", folder.getAbsolutePath())).addTo(col);
        ui.row("delete", "Desinstalar").danger().onClick(() -> confirm("Desinstalar " + info.name + "?",
                st != null && st.registered
                        ? "Os dados da cópia serão apagados e o número " + st.number + " precisará ser registrado de novo."
                        : "Os dados da cópia serão apagados. A pasta WaHarness" + n + " é mantida.",
                "Desinstalar", () -> WaCloneSettingsSection.uninstall(act, n))).addTo(col);
        col.addView(status);
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private TextView statusNote() {
        TextView status = ui.note("");
        status.setVisibility(View.GONE);
        return status;
    }

    private static java.util.function.Consumer<String> show(TextView status) {
        return msg -> {
            status.setText(msg);
            status.setVisibility(View.VISIBLE);
        };
    }

    private void askName(String title, String initial, java.util.function.Consumer<String> onName) {
        android.widget.EditText input = new android.widget.EditText(act);
        input.setText(initial);
        input.setSingleLine(true);
        input.setSelectAllOnFocus(true);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(30)});
        android.widget.FrameLayout box = new android.widget.FrameLayout(act);
        box.setPadding(ui.dp(24), ui.dp(8), ui.dp(24), 0);
        box.addView(input);
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setView(box)
                .setPositiveButton("Continuar", (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) toast("Digite um nome");
                    else onName.accept(name);
                })
                .setNegativeButton("Cancelar", null)
                .show();
    }

    /**
     * Grid of the 25 launcher presets, the current one outlined. With {@code gallery}, the first cell picks a
     * picture (icon CUSTOM, with its PNG); only copies take one, since it is baked into their APK.
     */
    private void pickIcon(int current, boolean gallery, java.util.function.BiConsumer<Integer, byte[]> onIcon) {
        android.widget.GridLayout grid = new android.widget.GridLayout(act);
        grid.setColumnCount(5);
        grid.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
        AlertDialog[] dialog = new AlertDialog[1];
        int size = ui.dp(52);
        for (int i = gallery ? WaIcons.CUSTOM : 1; i <= WaIcons.COUNT; i++) {
            int icon = i;
            android.widget.ImageView iv = new android.widget.ImageView(act);
            if (i == WaIcons.CUSTOM) {
                android.graphics.drawable.Drawable d = ui.icon("wallpaper");
                d.setTint(0xFF21C063);
                iv.setImageDrawable(d);
                iv.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
                iv.setPadding(ui.dp(13), ui.dp(13), ui.dp(13), ui.dp(13));
                android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
                bg.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                bg.setColor(0x2221C063);
                iv.setBackground(bg);
                iv.setContentDescription("Escolher da galeria");
            } else {
                iv.setImageDrawable(ui.drawable(WaIcons.drawableName(i)));
                iv.setContentDescription("Ícone " + i);
            }
            iv.setClipToOutline(true);
            iv.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline o) {
                    o.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            });
            if (i == current) {
                android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
                ring.setShape(android.graphics.drawable.GradientDrawable.OVAL);
                ring.setStroke(ui.dp(3), 0xFF21C063);
                iv.setForeground(ring);
            }
            iv.setOnClickListener(v -> {
                dialog[0].dismiss();
                if (icon == WaIcons.CUSTOM) pickPicture(png -> onIcon.accept(WaIcons.CUSTOM, png));
                else onIcon.accept(icon, null);
            });
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams();
            lp.width = size;
            lp.height = size;
            lp.setMargins(ui.dp(6), ui.dp(6), ui.dp(6), ui.dp(6));
            grid.addView(iv, lp);
        }
        android.widget.FrameLayout center = new android.widget.FrameLayout(act);
        center.addView(grid, new android.widget.FrameLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.CENTER_HORIZONTAL));
        ScrollView scroll = new ScrollView(act);
        scroll.addView(center);
        dialog[0] = new AlertDialog.Builder(act)
                .setTitle("Escolha o ícone")
                .setView(scroll)
                .setNegativeButton("Cancelar", null)
                .show();
    }

    /** Opens the system photo picker and hands back the picture as a square icon PNG. */
    private void pickPicture(java.util.function.Consumer<byte[]> onPng) {
        String token = WaPickerActivity.register(uri -> new Thread(() -> {
            try {
                byte[] png = WaIcons.fromImage(com.wa.harness.HostApplication.getInstance(), uri);
                act.runOnUiThread(() -> onPng.accept(png));
            } catch (Throwable t) {
                act.runOnUiThread(() -> toast("Não foi possível usar a imagem: " + t.getMessage()));
            }
        }, "wa-icon-image").start());
        act.startActivity(new Intent(host, WaPickerActivity.class)
                .putExtra(WaPickerActivity.EXTRA_TOKEN, token)
                .putExtra(WaPickerActivity.EXTRA_MIME, "image/*"));
    }

    /** Mods published with the latest release; installs and updates are checked by sha256. */
    private void modStore(LinearLayout col) {
        WaUpdater.Release r = WaUpdater.cached(host);
        ui.row("refresh", "Verificar de novo").onClick(() -> background(() -> {
            WaUpdater.fetch(host);
            return "Lista atualizada";
        })).addTo(col);
        if (r == null) {
            col.addView(ui.note("Buscando a lista de mods da última versão..."));
            background(() -> {
                WaUpdater.fetch(host);
                return "Lista atualizada";
            });
            return;
        }
        col.addView(ui.divider());
        col.addView(ui.scope("Versão " + r.version));
        if (r.mods.isEmpty()) col.addView(ui.note("Nenhum mod publicado nesta versão."));
        for (WaUpdater.ModRelease m : r.mods) {
            WaModLoader.Item have = findModItem(m.id);
            WaSettingsUi.Row row = ui.row("extension", m.name);
            if (m.file == null) {
                row.value("Sem arquivo na release").addTo(col);
            } else if (have == null) {
                row.value("Instalar " + m.version).onClick(() -> installFromRelease(r, m)).addTo(col);
            } else if (WaUpdater.isNewer(m.version, have.manifest.version)) {
                row.state(true).value("Atualizar para " + m.version).onClick(() -> installFromRelease(r, m)).addTo(col);
            } else {
                row.state(have.enabled).value("Instalado " + have.manifest.version).addTo(col);
            }
        }
    }

    private void modUpdateRow(LinearLayout col, String id, String version) {
        WaUpdater.Release r = WaUpdater.cached(host);
        WaUpdater.ModRelease m = r != null ? r.mod(id) : null;
        if (m != null && m.file != null && WaUpdater.isNewer(m.version, version)) {
            ui.row("download", "Atualizar para " + m.version).state(true).onClick(() -> installFromRelease(r, m)).addTo(col);
        } else {
            ui.row("refresh", "Buscar atualização").value(m != null ? "Em dia" : "").onClick(() -> background(() -> {
                WaUpdater.Release got = WaUpdater.fetch(host);
                WaUpdater.ModRelease gm = got.mod(id);
                return gm != null && WaUpdater.isNewer(gm.version, version)
                        ? "Versão " + gm.version + " disponível" : "Nenhuma atualização";
            })).addTo(col);
        }
    }

    /** Downloads off the UI thread, then installs on it: the replaced mod's onDisable/onEnable may touch views. */
    private void installFromRelease(WaUpdater.Release r, WaUpdater.ModRelease m) {
        toast("Baixando " + m.name + "...");
        new Thread(() -> {
            try {
                File f = WaUpdater.downloadMod(host, r, m);
                act.runOnUiThread(() -> {
                    try {
                        WaModLoader.Item item = WaModLoader.get().install(Uri.fromFile(f));
                        toast(item.manifest.name + " " + item.manifest.version + " instalado em " + item.dir.getParent());
                    } catch (Throwable t) {
                        toast("Falha ao instalar " + m.name + ": " + t.getMessage());
                    } finally {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                        refresh();
                    }
                });
            } catch (Throwable t) {
                act.runOnUiThread(() -> toast("Falha ao baixar " + m.name + ": " + t.getMessage()));
            }
        }, "wa-mod-download").start();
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
        confirm(title, null, action, onConfirm);
    }

    private void confirm(String title, String message, String action, Runnable onConfirm) {
        new AlertDialog.Builder(act)
                .setTitle(title)
                .setMessage(message)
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
