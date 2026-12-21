package com.wa.mods.capture;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Keeps the last N serialized events in memory for the Settings screen.
 */
final class RingBufferSink implements WaTraceSink {
    private final ArrayDeque<String> lines = new ArrayDeque<>();
    private final int capacity;

    RingBufferSink(int capacity) {
        this.capacity = Math.max(1, capacity);
    }

    @Override
    public synchronized void write(WaTraceEvent event, String line) {
        if (lines.size() == capacity) lines.removeFirst();
        lines.addLast(line);
    }

    synchronized List<String> last(int count) {
        List<String> out = new ArrayList<>(lines);
        return out.subList(Math.max(0, out.size() - count), out.size());
    }

    synchronized void removeIf(java.util.function.Predicate<String> filter) {
        lines.removeIf(filter);
    }

    synchronized void clear() {
        lines.clear();
    }
}
