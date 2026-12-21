package com.wa.mods.capture.hooks;

import com.wa.mods.api.Hooks;
import com.wa.mods.capture.WaTrace;
import com.wa.mods.capture.WaTraceConfig;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Installs the hook packs while the "method" channel is on and removes every hook when it goes off.
 * Packs come from the mod's own hooks/*.json and from hooks/*.json in its data dir; a data pack
 * with the same id replaces the built-in one.
 */
public final class WaMethodHooks {
    public static final String CHANNEL = "method";
    /** Hook lifecycle goes to the always-on meta channel, so removals are recorded too. */
    private static final String LIFECYCLE = "trace";

    private static final Object LOCK = new Object();
    private static final List<WaHookCallback> INSTALLED = new ArrayList<>();
    private static final List<String> STATUS = new ArrayList<>();
    /** Read once at registration from the installed mod folder. */
    private static final List<String[]> BUILTIN_PACKS = new ArrayList<>();
    private static boolean sWanted;
    private static Thread sWorker;

    private WaMethodHooks() {
    }

    public static void register() {
        loadBuiltinPacks();
        WaTrace.addChannelStatus(CHANNEL, WaMethodHooks::status);
        WaTrace.addConfigListener(WaMethodHooks::onConfig);
    }

    private static void onConfig(WaTraceConfig cfg) {
        boolean on = cfg.channelOn(CHANNEL);
        synchronized (LOCK) {
            if (on == sWanted) return;
            sWanted = on;
            if (sWorker != null && sWorker.isAlive()) return;
            sWorker = new Thread(WaMethodHooks::sync, "WaMethodHooks");
            sWorker.setDaemon(true);
            sWorker.start();
        }
    }

    /** Applies the latest wanted state; loops if it changed while working. */
    private static void sync() {
        WaTrace.report("[method] WaMethodHooks: aplicando canal method=" + currentlyWanted());
        boolean applied = !currentlyWanted();
        while (applied != currentlyWanted()) {
            applied = currentlyWanted();
            if (applied) install();
            else uninstall();
        }
    }

    private static boolean currentlyWanted() {
        synchronized (LOCK) {
            return sWanted;
        }
    }

    private static void install() {
        uninstall();
        List<String> status = new ArrayList<>();
        Hooks hooks = WaTrace.ctx().hooks();
        if (!hooks.ready()) {
            status.add("motor indisponível: " + hooks.error());
            WaTrace.emit(LIFECYCLE, "engine.error", "WaMethodHooks", String.valueOf(hooks.error()));
            setStatus(status);
            return;
        }
        com.wa.mods.api.WhatsApp wa = WaTrace.ctx().wa();
        File hooksDir = new File(WaTrace.directory(), "hooks");
        //noinspection ResultOfMethodCallIgnored
        hooksDir.mkdirs();
        List<WaHookSpec> specs = new ArrayList<>();
        for (JSONObject pack : loadPacks(hooksDir)) {
            if (pack.optBoolean("enabled", true)) specs.addAll(WaHookSpec.fromPack(pack));
        }
        WaHookResolver resolver = new WaHookResolver(wa.classLoader(), wa.apkPath(), hooksDir, wa.versionCode());
        try {
            long t0 = System.currentTimeMillis();
            resolver.prefetchAnchors(specs);
            WaTrace.emit(LIFECYCLE, "resolver", "WaMethodHooks",
                    "âncoras resolvidas em " + (System.currentTimeMillis() - t0) + " ms");
        } catch (Throwable t) {
            WaTrace.emit(LIFECYCLE, "resolver.error", "WaMethodHooks", String.valueOf(t));
        }
        for (WaHookSpec spec : specs) {
            String[] why = {null};
            List<Method> targets = resolver.resolve(spec, why);
            if (targets.isEmpty()) {
                status.add(spec.id() + ": não resolvido (" + why[0] + ")");
                emitState("hook.unresolved", spec, spec.describeTarget(), why[0]);
                continue;
            }
            for (Method target : targets) {
                WaHookCallback cb = new WaHookCallback(spec, target);
                try {
                    Method backup = hooks.hook(target, cb::callback);
                    if (backup == null) throw new IllegalStateException("LSPlant recusou o hook");
                    cb.backup = backup;
                    synchronized (LOCK) {
                        INSTALLED.add(cb);
                    }
                    status.add(spec.id() + ": instalado em " + cb.signature);
                    emitState("hook.installed", spec, cb.signature, null);
                } catch (Throwable t) {
                    status.add(spec.id() + ": falhou em " + cb.signature + " (" + t + ")");
                    emitState("hook.failed", spec, cb.signature, String.valueOf(t));
                }
            }
        }
        setStatus(status);
        WaTrace.report("[method] WaMethodHooks: " + status.size() + " linha(s) de status, "
                + INSTALLED.size() + " hook(s) ativo(s)");
    }

    private static void uninstall() {
        List<WaHookCallback> current;
        synchronized (LOCK) {
            current = new ArrayList<>(INSTALLED);
            INSTALLED.clear();
        }
        for (WaHookCallback cb : current) {
            boolean ok = false;
            try {
                ok = WaTrace.ctx().hooks().unhook(cb.target);
            } catch (Throwable ignored) {
            }
            emitState(ok ? "hook.removed" : "hook.remove_failed", cb.spec, cb.signature, null);
        }
        if (!current.isEmpty()) {
            setStatus(List.of(current.size() + " hook(s) removido(s)"));
            WaTrace.report("[method] WaMethodHooks: " + current.size() + " hook(s) removido(s)");
        }
    }

    private static void loadBuiltinPacks() {
        synchronized (BUILTIN_PACKS) {
            if (!BUILTIN_PACKS.isEmpty()) return;
            try {
                // The .wamod ships hooks/*.json next to classes.dex; dataDir is <mod folder>/data.
                // shortcut: a bundled refresh only happens when the dex changes, so edit a pack together with code.
                File dir = new File(WaTrace.ctx().dataDir().getParentFile(), "hooks");
                File[] names = dir.listFiles((d, n) -> n.endsWith(".json"));
                for (File f : names == null ? new File[0] : names) {
                    try (InputStream in = new FileInputStream(f)) {
                        BUILTIN_PACKS.add(new String[]{"builtin:" + f.getName(), read(in)});
                    }
                }
                WaTrace.report("[method] WaMethodHooks: " + BUILTIN_PACKS.size() + " pacote(s) embutido(s)");
            } catch (Throwable t) {
                WaTrace.report("[method] WaMethodHooks: falha lendo pacotes embutidos: " + t);
            }
        }
    }

    private static List<JSONObject> loadPacks(File hooksDir) {
        Map<String, JSONObject> byId = new LinkedHashMap<>();
        synchronized (BUILTIN_PACKS) {
            for (String[] pack : BUILTIN_PACKS) {
                try {
                    put(byId, pack[1], pack[0]);
                } catch (Throwable t) {
                    WaTrace.emit(LIFECYCLE, "pack.error", pack[0], String.valueOf(t));
                }
            }
        }
        File[] files = hooksDir.listFiles((d, n) -> n.endsWith(".json") && !n.startsWith("."));
        for (File f : files == null ? new File[0] : files) {
            try (InputStream in = new FileInputStream(f)) {
                put(byId, read(in), f.getName());
            } catch (Throwable t) {
                WaTrace.emit(LIFECYCLE, "pack.error", f.getName(), String.valueOf(t));
            }
        }
        return new ArrayList<>(byId.values());
    }

    private static void put(Map<String, JSONObject> byId, String json, String origin) throws Exception {
        JSONObject pack = new JSONObject(json);
        byId.put(pack.optString("id", origin), pack);
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toString(StandardCharsets.UTF_8.name());
    }

    private static void emitState(String kind, WaHookSpec spec, String target, String reason) {
        try {
            JSONObject p = new JSONObject().put("hook", spec.id()).put("target", target);
            if (reason != null) p.put("reason", reason);
            WaTrace.emit(LIFECYCLE, kind, "WaMethodHooks", p);
        } catch (Throwable ignored) {
        }
    }

    private static void setStatus(List<String> lines) {
        synchronized (STATUS) {
            STATUS.clear();
            STATUS.addAll(lines);
        }
    }

    private static List<String[]> status() {
        List<String[]> rows;
        synchronized (STATUS) {
            rows = WaTrace.lineRows(STATUS);
        }
        synchronized (LOCK) {
            for (WaHookCallback cb : INSTALLED) {
                rows.add(new String[]{cb.spec.id(), String.valueOf(cb.calls[0]), "ok"});
            }
        }
        return rows;
    }
}
