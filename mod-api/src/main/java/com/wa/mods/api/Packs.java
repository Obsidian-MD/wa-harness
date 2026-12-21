package com.wa.mods.api;

import java.io.File;
import java.util.List;

/**
 * Data packs ({@code .wapack}) are content, not code: a mod declares one or more {@code type}s in its
 * manifest ({@code "packTypes"}) and the harness hands it the packs of those types. The harness never
 * reads a pack's payload; the mod does.
 */
public interface Packs {
    /** Register a handler for one type. Called once now and again whenever the active set changes. */
    void handle(String type, PackHandler handler);

    /** Currently installed packs of {@code type}, including disabled ones. */
    List<PackInfo> list(String type);

    /** Zip {@code dir} into a {@code .wapack} the user can save. Returns the written file. */
    File exportDir(File dir, String suggestedName) throws Exception;
}
