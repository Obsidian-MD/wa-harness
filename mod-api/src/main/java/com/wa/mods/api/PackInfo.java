package com.wa.mods.api;

import java.io.File;

/** A pack's manifest header plus its folder. The mod reads its own files under {@link #dir()}. */
public interface PackInfo {
    String id();

    String name();

    String version();

    File dir();

    boolean enabled();
}
