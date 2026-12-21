package com.wa.mods.capture;

import android.os.FileObserver;

import com.wa.mods.api.ModContext;
import com.wa.mods.capture.hooks.WaBotAvatarDumpHook;
import com.wa.mods.capture.hooks.WaMethodHooks;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Capture bus. Producers call {@link #emit}; a single daemon thread serializes events and hands them
 * to the sinks, so producers (WhatsApp network and UI threads) never block. Everything is driven by
 * trace.json in the mod's data dir and is off when that file is missing; event files go to
 * {@code <publicDir>/logs}.
 */
public final class WaTrace {
    public static final String CONFIG_FILE = "trace.json";

    private static final Object LOCK = new Object();
    private static final AtomicLong EMITTED = new AtomicLong();
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final List<Consumer<WaTraceConfig>> CONFIG_LISTENERS = new CopyOnWriteArrayList<>();
    private static final Map<String, AtomicLong> BY_CHANNEL = new ConcurrentHashMap<>();
    private static final Map<String, List<Supplier<List<String[]>>>> CHANNEL_STATUS = new ConcurrentHashMap<>();
    private static final Map<String, List<ChannelAction>> CHANNEL_ACTIONS = new ConcurrentHashMap<>();

    /** Extra action a capture front offers on its channel screen; run() returns the message to show. */
    public static final class ChannelAction {
        public final String label;
        public final boolean destructive;
        public final Supplier<String> run;

        public ChannelAction(String label, boolean destructive, Supplier<String> run) {
            this.label = label;
            this.destructive = destructive;
            this.run = run;
        }
    }

    private static volatile WaTraceConfig sConfig = WaTraceConfig.DISABLED;
    private static volatile BlockingQueue<WaTraceEvent> sQueue;
    private static volatile List<WaTraceSink> sSinks = Collections.emptyList();
    private static volatile RingBufferSink sRing;
    private static volatile JsonlFileSink sFile;
    private static File sDir;
    private static File sLogDir;
    private static FileObserver sObserver;
    private static Thread sDispatcher;
    private static volatile ModContext sCtx;

    private WaTrace() {
    }

    public static ModContext ctx() {
        return sCtx;
    }

    /** Idempotent. Never throws: a failure only disables capture. */
    public static void install(ModContext ctx) {
        synchronized (LOCK) {
            if (sDir != null) return;
            sCtx = ctx;
            try {
                sDir = ctx.dataDir();
                sLogDir = new File(ctx.publicDir(), "logs");
                if (!sLogDir.isDirectory() && !sLogDir.mkdirs()) {
                    report("[trace] WaTrace: nao foi possivel criar " + sLogDir);
                    sDir = null;
                    return;
                }
                migrateLegacy(ctx);
                reload();
                sObserver = new FileObserver(sDir, FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO
                        | FileObserver.DELETE) {
                    @Override
                    public void onEvent(int event, String path) {
                        if (CONFIG_FILE.equals(path)) reload();
                    }
                };
                sObserver.startWatching();
                WaLogTailer.register();
                WaMethodHooks.register();
                WaBotAvatarDumpHook.register();
                WaNativeTrace.register();
                report("[trace] WaTrace instalado em " + sDir + " enabled=" + sConfig.enabled);
            } catch (Throwable t) {
                report("[trace] WaTrace desativado por erro: " + t);
            }
        }
    }

    /** Mod disabled: hooks out, threads stopped, files closed. The next install starts clean. */
    public static void uninstall() {
        synchronized (LOCK) {
            if (sDir == null) return;
            sConfig = WaTraceConfig.DISABLED;
            for (Consumer<WaTraceConfig> listener : CONFIG_LISTENERS) safeNotify(listener, sConfig);
            CONFIG_LISTENERS.clear();
            CHANNEL_STATUS.clear();
            CHANNEL_ACTIONS.clear();
            if (sObserver != null) sObserver.stopWatching();
            sObserver = null;
            if (sDispatcher != null) sDispatcher.interrupt();
            sDispatcher = null;
            for (WaTraceSink sink : sSinks) sink.close();
            sSinks = Collections.emptyList();
            sQueue = null;
            sRing = null;
            sFile = null;
            sDir = null;
            sLogDir = null;
        }
    }

    /** One-time move of the pre-mod capture folder (<sandbox>/trace); the old folder goes only after a full copy. */
    private static void migrateLegacy(ModContext ctx) {
        File old = new File(ctx.hostContext().getFilesDir(), "wa_sandbox/trace");
        if (!old.isDirectory()) return;
        try {
            File cfg = new File(old, CONFIG_FILE);
            if (cfg.isFile() && !new File(sDir, CONFIG_FILE).isFile()) copy(cfg, new File(sDir, CONFIG_FILE));
            File[] packs = new File(old, "hooks").listFiles((d, n) -> n.endsWith(".json"));
            for (File f : packs == null ? new File[0] : packs) copy(f, new File(new File(sDir, "hooks"), f.getName()));
            for (File f : JsonlFileSink.eventFiles(old)) copy(f, new File(sLogDir, f.getName()));
            deleteTree(old);
            report("[capture] pasta antiga migrada: " + old);
        } catch (Throwable t) {
            report("[capture] migracao falhou, pasta antiga mantida: " + t);
        }
    }

    private static void copy(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("mkdirs " + parent);
        try (InputStream in = new FileInputStream(src); FileOutputStream out = new FileOutputStream(dst, false)) {
            byte[] buf = new byte[64 * 1024];
            for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        }
        if (dst.length() != src.length()) throw new IOException("copia incompleta: " + src.getName());
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public static boolean isEnabled(String channel) {
        return sConfig.channelOn(channel);
    }

    /** payload may be a JSONObject, JSONArray, String, Number, Boolean or null. */
    public static void emit(String channel, String kind, String source, Object payload) {
        if (!sConfig.channelOn(channel)) return;
        BlockingQueue<WaTraceEvent> queue = sQueue;
        if (queue == null) return;
        if (queue.offer(new WaTraceEvent(channel, kind, source, payload))) {
            EMITTED.incrementAndGet();
            BY_CHANNEL.computeIfAbsent(channel, k -> new AtomicLong()).incrementAndGet();
        } else {
            DROPPED.incrementAndGet();
        }
    }

    public static WaTraceConfig config() {
        return sConfig;
    }

    /** Called now with the current config and again on every reload. */
    public static void addConfigListener(Consumer<WaTraceConfig> listener) {
        CONFIG_LISTENERS.add(listener);
        safeNotify(listener, sConfig);
    }

    /** Rows {label, value, state} for a channel screen; state is "ok", "bad" or "". */
    public static void addChannelStatus(String channel, Supplier<List<String[]>> provider) {
        CHANNEL_STATUS.computeIfAbsent(channel, k -> new CopyOnWriteArrayList<>()).add(provider);
    }

    public static List<String[]> channelStatus(String channel) {
        List<String[]> out = new ArrayList<>();
        List<Supplier<List<String[]>>> providers = CHANNEL_STATUS.get(channel);
        if (providers == null) return out;
        for (Supplier<List<String[]>> p : providers) {
            try {
                out.addAll(p.get());
            } catch (Throwable t) {
                out.add(new String[]{"Estado indisponível", String.valueOf(t.getMessage()), "bad"});
            }
        }
        return out;
    }

    /** Turns "label: detail" install lines into status rows; successful installs are listed by the hooks themselves. */
    public static List<String[]> lineRows(List<String> lines) {
        List<String[]> rows = new ArrayList<>();
        for (String line : lines) {
            if (line.contains("instalado em")) continue;
            int cut = line.indexOf(": ");
            String label = cut > 0 ? line.substring(0, cut) : line;
            String value = cut > 0 ? line.substring(cut + 2) : "";
            boolean bad = line.contains("não ") || line.contains("falhou") || line.contains("indisponível") || line.contains("ausente");
            rows.add(new String[]{label, value, bad ? "bad" : ""});
        }
        return rows;
    }

    public static void addChannelAction(String channel, ChannelAction action) {
        CHANNEL_ACTIONS.computeIfAbsent(channel, k -> new CopyOnWriteArrayList<>()).add(action);
    }

    public static List<ChannelAction> channelActions(String channel) {
        List<ChannelAction> list = CHANNEL_ACTIONS.get(channel);
        return list == null ? new ArrayList<>() : new ArrayList<>(list);
    }

    public static long channelCount(String channel) {
        AtomicLong n = BY_CHANNEL.get(channel);
        return n == null ? 0 : n.get();
    }

    public static List<String> recent(String channel, int count) {
        List<String> all = recent(Integer.MAX_VALUE);
        List<String> out = new ArrayList<>();
        String tag = channelTag(channel);
        for (String line : all) if (line.contains(tag)) out.add(line);
        return out.subList(Math.max(0, out.size() - count), out.size());
    }

    /** Copies every stored line of one channel into dest (JSONL). */
    public static File exportChannel(String channel, File dest) throws IOException {
        File dir = sDir;
        if (dir == null) throw new IOException("WaTrace nao instalado");
        for (WaTraceSink sink : sSinks) sink.flush();
        String tag = channelTag(channel);
        try (BufferedWriter out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(dest), StandardCharsets.UTF_8))) {
            for (File f : JsonlFileSink.eventFiles(sLogDir)) {
                try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8))) {
                    for (String line; (line = in.readLine()) != null; ) {
                        if (line.contains(tag)) {
                            out.write(line);
                            out.write('\n');
                        }
                    }
                }
            }
        }
        return dest;
    }

    /** Removes one channel's lines from the event files and the memory buffer. */
    public static void clearChannel(String channel) throws IOException {
        String tag = channelTag(channel);
        synchronized (LOCK) {
            if (sDir == null) return;
            List<WaTraceSink> previous = sSinks;
            sSinks = Collections.emptyList();
            for (WaTraceSink sink : previous) sink.close();
            try {
                for (File f : JsonlFileSink.eventFiles(sLogDir)) {
                    File tmp = new File(f.getPath() + ".tmp");
                    try (BufferedReader in = new BufferedReader(new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8));
                         BufferedWriter out = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8))) {
                        for (String line; (line = in.readLine()) != null; ) {
                            if (!line.contains(tag)) {
                                out.write(line);
                                out.write('\n');
                            }
                        }
                    }
                    if (!tmp.renameTo(f)) throw new IOException("rename falhou: " + f.getName());
                }
            } finally {
                RingBufferSink ring = sRing;
                if (ring != null) ring.removeIf(line -> line.contains(tag));
                if (sConfig.enabled) buildSinks(sConfig);
            }
        }
        BY_CHANNEL.remove(channel);
    }

    private static String channelTag(String channel) {
        return "\"channel\":" + JSONObject.quote(channel);
    }

    public static File directory() {
        return sDir;
    }

    public static File logDirectory() {
        return sLogDir;
    }

    /** Bytes the event files take now. */
    public static long logBytes() {
        long n = 0;
        File dir = sLogDir;
        if (dir != null) for (File f : JsonlFileSink.eventFiles(dir)) n += f.length();
        return n;
    }

    public static File configFile() {
        return sDir == null ? null : new File(sDir, CONFIG_FILE);
    }

    public static long emittedCount() {
        return EMITTED.get();
    }

    public static long droppedCount() {
        return DROPPED.get();
    }

    public static File currentEventFile() {
        JsonlFileSink file = sFile;
        return file == null ? null : file.currentFile();
    }

    public static List<String> recent(int count) {
        RingBufferSink ring = sRing;
        return ring == null ? new ArrayList<>() : ring.last(count);
    }

    /** Writes trace.json; the file observer then applies it. */
    public static void writeConfig(JSONObject json) throws IOException {
        File dir = sDir;
        if (dir == null) throw new IOException("WaTrace nao instalado");
        File tmp = new File(dir, CONFIG_FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(json.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (org.json.JSONException e) {
            throw new IOException(e);
        }
        if (!tmp.renameTo(new File(dir, CONFIG_FILE))) throw new IOException("rename falhou");
        reload();
    }

    /** Deletes the event files and the in-memory buffer. trace.json stays. */
    public static void clear() {
        synchronized (LOCK) {
            if (sDir == null) return;
            List<WaTraceSink> previous = sSinks;
            sSinks = Collections.emptyList();
            for (WaTraceSink sink : previous) sink.close();
            for (File f : JsonlFileSink.eventFiles(sLogDir)) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
            }
            BY_CHANNEL.clear();
            buildSinks(sConfig);
        }
    }

    /** Zips trace.json and every event file into dest. */
    public static File exportZip(File dest) throws IOException {
        File dir = sDir;
        if (dir == null) throw new IOException("WaTrace nao instalado");
        List<WaTraceSink> sinks = sSinks;
        for (WaTraceSink sink : sinks) sink.flush();
        List<File> files = new ArrayList<>();
        File cfg = new File(dir, CONFIG_FILE);
        if (cfg.isFile()) files.add(cfg);
        Collections.addAll(files, JsonlFileSink.eventFiles(sLogDir));
        byte[] buf = new byte[64 * 1024];
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(dest))) {
            for (File f : files) {
                zip.putNextEntry(new ZipEntry(f.getName()));
                try (InputStream in = new FileInputStream(f)) {
                    int n;
                    while ((n = in.read(buf)) > 0) zip.write(buf, 0, n);
                }
                zip.closeEntry();
            }
        }
        return dest;
    }

    private static void reload() {
        synchronized (LOCK) {
            WaTraceConfig next = readConfig();
            if (next == null) return;
            List<WaTraceSink> previous = sSinks;
            sSinks = Collections.emptyList();
            for (WaTraceSink sink : previous) sink.close();
            sConfig = WaTraceConfig.DISABLED;
            if (next.enabled) {
                if (sQueue == null || sQueue.remainingCapacity() + sQueue.size() != next.queueSize) {
                    sQueue = new ArrayBlockingQueue<>(Math.max(256, next.queueSize));
                }
                buildSinks(next);
                startDispatcher();
            }
            sConfig = next;
        }
        for (Consumer<WaTraceConfig> listener : CONFIG_LISTENERS) safeNotify(listener, sConfig);
    }

    private static void buildSinks(WaTraceConfig cfg) {
        List<WaTraceSink> sinks = new ArrayList<>();
        sRing = new RingBufferSink(cfg.ringEvents);
        sinks.add(sRing);
        sFile = null;
        if (cfg.fileSink) {
            sFile = new JsonlFileSink(sLogDir, cfg.fileTotalMb, cfg.fileCount);
            sinks.add(sFile);
        }
        if (cfg.logcat) sinks.add(new LogcatSink());
        sSinks = Collections.unmodifiableList(sinks);
    }

    private static WaTraceConfig readConfig() {
        File f = new File(sDir, CONFIG_FILE);
        if (!f.isFile()) return WaTraceConfig.DISABLED;
        try (InputStream in = new FileInputStream(f)) {
            byte[] data = new byte[(int) f.length()];
            int read = 0;
            while (read < data.length) {
                int n = in.read(data, read, data.length - read);
                if (n < 0) break;
                read += n;
            }
            return new WaTraceConfig(new JSONObject(new String(data, 0, read, StandardCharsets.UTF_8)));
        } catch (Throwable t) {
            // A read racing a write (EIO on /sdcard, half-written JSON) must not turn capture off: that
            // would unhook every method and hook it again on the next good read.
            report("[trace] trace.json ilegivel, configuracao anterior mantida: " + t.getMessage());
            return null;
        }
    }

    private static void startDispatcher() {
        if (sDispatcher != null && sDispatcher.isAlive()) return;
        sDispatcher = new Thread(WaTrace::dispatchLoop, "WaTrace");
        sDispatcher.setDaemon(true);
        sDispatcher.setPriority(Thread.MIN_PRIORITY);
        sDispatcher.start();
    }

    private static void dispatchLoop() {
        while (!Thread.currentThread().isInterrupted()) {
            try {
                BlockingQueue<WaTraceEvent> queue = sQueue;
                WaTraceEvent event = queue == null ? null : queue.poll(500, TimeUnit.MILLISECONDS);
                List<WaTraceSink> sinks = sSinks;
                if (event == null) {
                    for (WaTraceSink sink : sinks) sink.flush();
                    continue;
                }
                String line = event.toJsonLine();
                // Relay credentials also go to logcat, so a live call can be followed with adb.
                if ("method".equals(event.channel) && line.contains("\"relay\"")) {
                    for (int i = 0; i < line.length(); i += 3800) {
                        android.util.Log.i("WaRelay", line.substring(i, Math.min(line.length(), i + 3800)));
                    }
                }
                for (WaTraceSink sink : sinks) {
                    try {
                        sink.write(event, line);
                    } catch (Throwable ignored) {
                    }
                }
            } catch (InterruptedException e) {
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    private static void safeNotify(Consumer<WaTraceConfig> listener, WaTraceConfig cfg) {
        try {
            listener.accept(cfg);
        } catch (Throwable t) {
            report("[trace] listener de configuracao falhou: " + t);
        }
    }

    /** Diagnostics: the harness log (logcat, tag WaHarness). */
    public static void report(String msg) {
        ModContext ctx = sCtx;
        if (ctx != null) ctx.log().i(msg);
        else android.util.Log.i("WaTrace", msg);
    }
}
