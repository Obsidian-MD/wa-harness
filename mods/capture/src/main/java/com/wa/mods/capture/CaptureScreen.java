package com.wa.mods.capture;

import android.os.Handler;
import android.os.Looper;

import com.wa.mods.api.Row;
import com.wa.mods.api.Screen;
import com.wa.mods.api.ScreenUi;
import com.wa.mods.capture.hooks.WaBotAvatarDumpHook;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;

/** The "Captura" entry: global switch, channels, counters, storage limits, export and clear. */
final class CaptureScreen implements Screen {
    private static final String CHANNEL = "ch:";
    private static final String LIMIT_LOGS = "limit:logs";
    private static final String LIMIT_BOT = "limit:bot";
    private static final int[] SIZES_MB = {16, 64, 256, 1024};
    private static final Locale PT = new Locale("pt", "BR");
    private static final String[] DEFAULT_CHANNELS = {"trace", "walog", "method", "native", "botavatar"};
    private static final Map<String, String[]> CHANNEL_INFO = new LinkedHashMap<>();

    static {
        CHANNEL_INFO.put("botavatar", new String[]{"Avatar de bot", "bot"});
        CHANNEL_INFO.put("trace", new String[]{"Eventos do harness", "chart"});
        CHANNEL_INFO.put("method", new String[]{"Hooks de método", "code"});
        CHANNEL_INFO.put("native", new String[]{"Hooks nativos", "chip"});
        CHANNEL_INFO.put("walog", new String[]{"Log do WhatsApp", "log"});
    }

    @Override
    public String title(String sub) {
        if (sub.startsWith(CHANNEL)) return channelInfo(sub.substring(CHANNEL.length()))[0];
        if (LIMIT_LOGS.equals(sub)) return "Tamanho máximo dos logs";
        if (LIMIT_BOT.equals(sub)) return "Tamanho máximo do avatar de bot";
        return null;
    }

    @Override
    public void build(ScreenUi ui, String sub) {
        if (sub.startsWith(CHANNEL)) channel(ui, sub.substring(CHANNEL.length()));
        else if (LIMIT_LOGS.equals(sub)) limit(ui, "Logs de eventos", WaTrace.config().fileTotalMb,
                (json, mb) -> section(json, "sinks", "file").put("totalMb", mb));
        else if (LIMIT_BOT.equals(sub)) limit(ui, "Arquivos do avatar de bot", WaTrace.config().botAvatarMaxMb,
                (json, mb) -> section(json, "botavatar").put("maxMb", mb));
        else home(ui);
    }

    private void home(ScreenUi ui) {
        WaTraceConfig cfg = WaTrace.config();
        ui.row("capture", "Usar captura").toggle(cfg.enabled, on -> save(ui, json -> json.put("enabled", on))).add();

        ui.divider();
        ui.scope("Canais");
        for (String ch : channelNames()) {
            String[] info = channelInfo(ch);
            ui.row(info[1], info[0]).state(cfg.enabled && cfg.channelOn(ch)).chevron().onClick(() -> ui.open(CHANNEL + ch)).add();
        }

        ui.divider();
        ui.scope("Armazenamento");
        ui.row("folder", "Tamanho máximo dos logs")
                .value(size(WaTrace.logBytes()) + " de " + label(cfg.fileTotalMb))
                .onClick(() -> ui.open(LIMIT_LOGS)).add();
        ui.row("bot", "Tamanho máximo do avatar de bot")
                .value(size(WaBotAvatarDumpHook.usedBytes()) + " de " + label(cfg.botAvatarMaxMb))
                .onClick(() -> ui.open(LIMIT_BOT)).add();
        ui.note("Ao passar do limite, os arquivos mais antigos são apagados para os novos entrarem.\n"
                + WaTrace.ctx().publicDir().getAbsolutePath());

        ui.divider();
        ui.scope("Todos os canais");
        ui.row("bars", "Eventos").value(fmt(WaTrace.emittedCount())).add();
        ui.row("block", "Descartados").value(fmt(WaTrace.droppedCount())).add();
        ui.row("science", "Evento de teste").onClick(() -> {
            WaTrace.emit("trace", "test", "CaptureScreen", "evento de teste " + System.currentTimeMillis());
            ui.toast(cfg.enabled && cfg.channelOn("trace") ? "Evento enviado" : "Ligue a captura e o canal Eventos do harness");
            new Handler(Looper.getMainLooper()).postDelayed(ui::rebuild, 700);
        }).add();
        ui.row("download", "Exportar .zip").onClick(() -> background(ui,
                () -> "Exportado: " + WaTrace.exportZip(new File(exportsDir(), "wa_trace_" + stamp() + ".zip")).getAbsolutePath())).add();
        ui.row("delete", "Limpar eventos").danger().onClick(() -> ui.confirm("Limpar todos os eventos?", "Os eventos gravados e em memória serão apagados.", () -> {
            WaTrace.clear();
            ui.rebuild();
        })).add();
    }

    private void channel(ScreenUi ui, String ch) {
        WaTraceConfig cfg = WaTrace.config();
        String[] info = channelInfo(ch);
        ui.row(info[1], "Usar canal").toggle(cfg.channelOn(ch), on -> save(ui, json -> {
            if (json.optJSONObject("channels") == null) json.put("channels", new JSONObject());
            json.getJSONObject("channels").put(ch, on);
        })).add();
        if (!cfg.enabled) ui.note("A captura geral está desligada.");

        ui.divider();
        ui.scope("Números");
        ui.row("bars", "Eventos").value(fmt(WaTrace.channelCount(ch))).add();

        List<String[]> rows = WaTrace.channelStatus(ch);
        if (!rows.isEmpty()) {
            ui.divider();
            ui.scope("Estado");
            for (String[] r : rows) {
                boolean bad = "bad".equals(r[2]);
                Row row = ui.row(bad ? "error" : "ok".equals(r[2]) ? "code" : "info", r[0]);
                if (r[0].contains("#") || r[0].contains(".")) row.mono();
                if (bad) row.danger();
                else row.state("ok".equals(r[2]) && cfg.enabled && cfg.channelOn(ch));
                if (!r[1].isEmpty()) row.value(r[1]);
                if (bad && !r[1].isEmpty()) row.onClick(() -> ui.textDialog(r[0], r[1]));
                row.add();
            }
        }

        ui.divider();
        ui.scope("Eventos");
        ui.row("list", "Ver eventos").chevron().onClick(() -> {
            List<String> lines = WaTrace.recent(ch, 80);
            ui.textDialog(info[0], lines.isEmpty() ? "Nenhum evento em memória." : String.join("\n\n", lines));
        }).add();
        ui.row("download", "Exportar").onClick(() -> background(ui,
                () -> "Exportado: " + WaTrace.exportChannel(ch, new File(exportsDir(), "wa_trace_" + ch + "_" + stamp() + ".jsonl")).getAbsolutePath())).add();
        List<WaTrace.ChannelAction> actions = WaTrace.channelActions(ch);
        for (WaTrace.ChannelAction a : actions) {
            if (!a.destructive) ui.row("folder", a.label).onClick(() -> ui.toast(a.run.get())).add();
        }
        ui.row("delete", "Limpar eventos").danger().onClick(() -> ui.confirm("Limpar os eventos de " + info[0] + "?", "Os eventos deste canal serão apagados.",
                () -> background(ui, () -> {
                    WaTrace.clearChannel(ch);
                    return "Eventos de " + info[0] + " apagados";
                }))).add();
        for (WaTrace.ChannelAction a : actions) {
            if (a.destructive) {
                ui.row("delete", a.label).danger().onClick(() -> ui.confirm(a.label + "?", "Esta ação não pode ser desfeita.", () -> {
                    ui.toast(a.run.get());
                    ui.rebuild();
                })).add();
            }
        }
    }

    private void limit(ScreenUi ui, String what, int current, SizeEdit edit) {
        ui.scope(what);
        for (int mb : SIZES_MB) {
            Row row = ui.row("folder", label(mb)).state(mb == current);
            if (mb == current) row.value("Atual");
            row
                    .onClick(() -> {
                        save(ui, json -> edit.apply(json, mb));
                        ui.back();
                    }).add();
        }
        ui.note("Os arquivos mais antigos são apagados primeiro quando o total passa do limite.");
    }

    private interface ConfigEdit {
        void apply(JSONObject json) throws JSONException;
    }

    private interface SizeEdit {
        void apply(JSONObject json, int mb) throws JSONException;
    }

    private static JSONObject section(JSONObject root, String... path) throws JSONException {
        JSONObject o = root;
        for (String k : path) {
            JSONObject next = o.optJSONObject(k);
            if (next == null) o.put(k, next = new JSONObject());
            o = next;
        }
        return o;
    }

    private void save(ScreenUi ui, ConfigEdit change) {
        try {
            JSONObject json = configJson();
            change.apply(json);
            WaTrace.writeConfig(json);
        } catch (Throwable t) {
            ui.toast("Falha ao salvar trace.json: " + t.getMessage());
        }
        new Handler(Looper.getMainLooper()).postDelayed(ui::rebuild, 300);
    }

    /**
     * The file is the source of truth: config() is briefly DISABLED while a reload rebuilds the sinks,
     * and saving from that would wipe trace.json. An unreadable file throws, so nothing is written.
     */
    private static JSONObject configJson() throws IOException, JSONException {
        File file = WaTrace.configFile();
        if (file != null && file.isFile()) {
            return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        }
        try {
            JSONObject channels = new JSONObject();
            for (String ch : DEFAULT_CHANNELS) channels.put(ch, "trace".equals(ch));
            return new JSONObject()
                    .put("enabled", false)
                    .put("channels", channels)
                    .put("sinks", new JSONObject()
                            .put("file", new JSONObject().put("totalMb", 64).put("files", 4))
                            .put("ring", new JSONObject().put("events", 2000))
                            .put("logcat", false))
                    .put("botavatar", new JSONObject().put("maxMb", 256));
        } catch (JSONException e) {
            return new JSONObject();
        }
    }

    private static void background(ScreenUi ui, Callable<String> work) {
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            String msg;
            try {
                msg = work.call();
            } catch (Throwable t) {
                msg = "Falhou: " + t.getMessage();
            }
            String m = msg;
            main.post(() -> {
                ui.toast(m);
                ui.rebuild();
            });
        }, "CaptureScreen").start();
    }

    private static File exportsDir() {
        File dir = new File(WaTrace.ctx().publicDir(), "exports");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    private static List<String> channelNames() {
        Set<String> names = new LinkedHashSet<>();
        Collections.addAll(names, DEFAULT_CHANNELS);
        JSONObject channels;
        try {
            channels = configJson().optJSONObject("channels");
        } catch (IOException | JSONException e) {
            channels = null;
        }
        if (channels != null && channels.names() != null) {
            for (int i = 0; i < channels.names().length(); i++) names.add(channels.names().optString(i));
        }
        names.remove("*");
        List<String> list = new ArrayList<>(names);
        Collator c = Collator.getInstance(PT);
        c.setStrength(Collator.PRIMARY);
        list.sort((a, b) -> c.compare(channelInfo(a)[0], channelInfo(b)[0]));
        return list;
    }

    private static String[] channelInfo(String ch) {
        String[] info = CHANNEL_INFO.get(ch);
        return info != null ? info : new String[]{ch, "code"};
    }

    private static String fmt(long n) {
        return String.format(PT, "%,d", n);
    }

    private static String size(long bytes) {
        if (bytes < 1024 * 1024) return String.format(PT, "%.0f KB", bytes / 1024.0);
        return String.format(PT, "%.1f MB", bytes / (1024.0 * 1024.0));
    }

    private static String label(int mb) {
        return mb >= 1024 ? (mb / 1024) + " GB" : mb + " MB";
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
    }
}
