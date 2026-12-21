package com.wa.mods.capture;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;

/**
 * Writes events-<timestamp>.jsonl files, rotating so all of them together stay under a total size:
 * each file gets total / count, and opening a new one deletes the oldest past the count.
 */
final class JsonlFileSink implements WaTraceSink {
    static final String PREFIX = "events-";
    static final String SUFFIX = ".jsonl";

    private final File dir;
    private final long maxBytes;
    private final int maxFiles;
    private BufferedWriter writer;
    private File current;
    private long written;

    JsonlFileSink(File dir, int totalMb, int maxFiles) {
        this.dir = dir;
        this.maxFiles = Math.max(1, maxFiles);
        this.maxBytes = Math.max(64 * 1024L, Math.max(1, totalMb) * 1024L * 1024L / this.maxFiles);
    }

    @Override
    public void write(WaTraceEvent event, String line) {
        try {
            if (writer == null || written >= maxBytes) rotate();
            writer.write(line);
            writer.write('\n');
            written += line.getBytes(StandardCharsets.UTF_8).length + 1;
        } catch (IOException e) {
            close();
        }
    }

    @Override
    public void flush() {
        try {
            if (writer != null) writer.flush();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void close() {
        try {
            if (writer != null) writer.close();
        } catch (IOException ignored) {
        }
        writer = null;
    }

    File currentFile() {
        return current;
    }

    private void rotate() throws IOException {
        close();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.US).format(new Date());
        current = new File(dir, PREFIX + stamp + SUFFIX);
        writer = new BufferedWriter(new OutputStreamWriter(
                new FileOutputStream(current, true), StandardCharsets.UTF_8));
        written = current.length();
        prune();
        trimOversized();
    }

    private void prune() {
        File[] files = eventFiles(dir);
        for (int i = 0; i < files.length - maxFiles; i++) {
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    /** Files left from a larger limit: drop the oldest until the rest fits in the total. */
    private void trimOversized() {
        File[] files = eventFiles(dir);
        long total = 0;
        for (File f : files) total += f.length();
        long cap = maxBytes * maxFiles;
        for (int i = 0; i < files.length - 1 && total > cap; i++) {
            total -= files[i].length();
            //noinspection ResultOfMethodCallIgnored
            files[i].delete();
        }
    }

    static File[] eventFiles(File dir) {
        File[] files = dir.listFiles((d, name) -> name.startsWith(PREFIX) && name.endsWith(SUFFIX));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        return files;
    }
}
