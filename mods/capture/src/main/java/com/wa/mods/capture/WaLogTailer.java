package com.wa.mods.capture;


import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "walog" channel: follows WhatsApp's own whatsapp.log, found through the public static
 * com.whatsapp.infra.logging.Log.logFile, and emits one event per line. Options come from the
 * "walog" section of trace.json: "tags" (prefix filters), "fromStart" and "level".
 */
public final class WaLogTailer {
    public static final String CHANNEL = "walog";

    private static final String LOG_CLASS = "com.whatsapp.infra.logging.Log";
    private static final long POLL_MS = 300;
    private static final int MAX_READ = 512 * 1024;
    private static final Pattern LINE = Pattern.compile(
            "^(\\S+ \\S+) LL_([A-Z]) (\\S+) \\[(\\d+):([^\\]]*)\\]((?:\\[[^\\]]*\\])*) ?(.*)$");

    private static volatile Thread sThread;
    private static volatile List<String> sTags = new ArrayList<>();
    private static volatile boolean sFromStart;
    private static volatile int sLevel = -1;
    private static Integer sOriginalLevel;

    private WaLogTailer() {
    }

    static void register() {
        WaTrace.addConfigListener(WaLogTailer::onConfig);
    }

    private static synchronized void onConfig(WaTraceConfig cfg) {
        JSONObject section = cfg.section(CHANNEL);
        List<String> tags = new ArrayList<>();
        JSONArray arr = section.optJSONArray("tags");
        for (int i = 0; arr != null && i < arr.length(); i++) tags.add(arr.optString(i));
        sTags = tags;
        sFromStart = section.optBoolean("fromStart", false);
        boolean on = cfg.channelOn(CHANNEL);
        sLevel = on ? section.optInt("level", -1) : -1;
        applyLevel(sLevel);
        if (on && sThread == null) {
            sThread = new Thread(WaLogTailer::loop, "WaLogTailer");
            sThread.setDaemon(true);
            sThread.setPriority(Thread.MIN_PRIORITY);
            sThread.start();
        } else if (!on && sThread != null) {
            sThread.interrupt();
            sThread = null;
        }
    }

    private static void loop() {
        File file = null;
        long offset = 0;
        ByteArrayOutputStream partial = new ByteArrayOutputStream();
        byte[] buf = new byte[64 * 1024];
        while (sThread == Thread.currentThread()) {
            try {
                File current = logFile();
                if (current != null && !current.equals(file)) {
                    file = current;
                    applyLevel(sLevel);
                    offset = sFromStart ? 0 : current.length();
                    partial.reset();
                    WaTrace.emit(CHANNEL, "file", file.getName(),
                            new JSONObject().put("path", file.getAbsolutePath()).put("offset", offset));
                }
                if (file != null) {
                    long length = file.length();
                    if (length < offset) {
                        offset = 0;
                        partial.reset();
                    }
                    if (length > offset) {
                        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                            raf.seek(offset);
                            long remaining = Math.min(length - offset, MAX_READ);
                            while (remaining > 0) {
                                int n = raf.read(buf, 0, (int) Math.min(buf.length, remaining));
                                if (n <= 0) break;
                                split(buf, n, partial, file.getName());
                                offset += n;
                                remaining -= n;
                            }
                        }
                    }
                }
                Thread.sleep(POLL_MS);
            } catch (InterruptedException e) {
                return;
            } catch (Throwable t) {
                WaTrace.emit(CHANNEL, "error", "WaLogTailer", String.valueOf(t));
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }
    }

    private static void split(byte[] buf, int n, ByteArrayOutputStream partial, String source) {
        int start = 0;
        for (int i = 0; i < n; i++) {
            if (buf[i] != '\n') continue;
            partial.write(buf, start, i - start);
            line(new String(partial.toByteArray(), StandardCharsets.UTF_8), source);
            partial.reset();
            start = i + 1;
        }
        partial.write(buf, start, n - start);
    }

    private static void line(String raw, String source) {
        if (raw.isEmpty()) return;
        Matcher m = LINE.matcher(raw);
        String msg = m.matches() ? m.group(7) : raw;
        String tag = tagOf(msg);
        if (!matches(tag, msg)) return;
        try {
            JSONObject payload = new JSONObject();
            if (m.matches()) {
                payload.put("time", m.group(1))
                        .put("level", m.group(2))
                        .put("component", m.group(3))
                        .put("tid", Long.parseLong(m.group(4)))
                        .put("thread", m.group(5))
                        .put("context", m.group(6));
            }
            payload.put("tag", tag).put("msg", msg).put("raw", raw);
            WaTrace.emit(CHANNEL, "line", source, payload);
        } catch (Throwable ignored) {
        }
    }

    private static String tagOf(String msg) {
        int end = msg.length();
        for (int i = 0; i < msg.length(); i++) {
            char c = msg.charAt(i);
            if (c == ' ' || c == ':' || c == '=' || c == ',') {
                end = i;
                break;
            }
        }
        return msg.substring(0, end);
    }

    private static boolean matches(String tag, String msg) {
        List<String> tags = sTags;
        if (tags.isEmpty()) return true;
        for (String t : tags) {
            if (tag.startsWith(t) || msg.startsWith(t)) return true;
        }
        return false;
    }

    private static File logFile() {
        try {
            Object value = logField("logFile").get(null);
            return value instanceof File ? (File) value : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static synchronized void applyLevel(int level) {
        try {
            Field field = logField("level");
            if (level >= 0) {
                if (sOriginalLevel == null) sOriginalLevel = field.getInt(null);
                field.setInt(null, level);
            } else if (sOriginalLevel != null) {
                field.setInt(null, sOriginalLevel);
                sOriginalLevel = null;
            }
        } catch (Throwable ignored) {
        }
    }

    private static Field logField(String name) throws ReflectiveOperationException {
        ClassLoader loader = WaTrace.ctx().wa().classLoader();
        Field field = Class.forName(LOG_CLASS, false, loader).getField(name);
        field.setAccessible(true);
        return field;
    }
}
