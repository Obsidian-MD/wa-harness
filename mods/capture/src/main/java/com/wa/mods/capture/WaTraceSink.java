package com.wa.mods.capture;

/**
 * A destination for serialized events. Called only from the WaTrace dispatcher thread.
 */
public interface WaTraceSink {
    void write(WaTraceEvent event, String line);

    default void flush() {
    }

    default void close() {
    }
}
