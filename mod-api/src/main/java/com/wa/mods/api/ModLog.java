package com.wa.mods.api;

/** Writes to the harness log under the mod's id. */
public interface ModLog {
    void i(String message);

    void w(String message, Throwable error);
}
