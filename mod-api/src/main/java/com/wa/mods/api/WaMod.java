package com.wa.mods.api;

/**
 * Entry point of a WA Harness mod. The manifest's {@code entry} field names the implementing class,
 * which must have a public no-argument constructor.
 *
 * <p>The harness calls {@link #onEnable} when the mod is turned on (at startup for an already-enabled
 * mod, or the moment the user flips its switch) and {@link #onDisable} when it is turned off. A mod
 * registers everything it does through {@link ModContext}; the harness undoes all of it on disable,
 * so a correct {@link #onDisable} only has to drop references and stop work the mod started itself
 * (threads, windows added straight to the WindowManager).
 *
 * <p>A mod must stay anonymous in the process: no {@code System.loadLibrary} of its own libraries and
 * no files left mapped. The loader reads its dex into memory and refuses anything that shows up in
 * {@code /proc/self/maps}. See {@code docs/mods/README.md}.
 */
public interface WaMod {
    void onEnable(ModContext ctx);

    void onDisable();
}
