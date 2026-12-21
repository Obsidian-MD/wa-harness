package com.wa.mods.capture;

import com.wa.mods.api.ModContext;
import com.wa.mods.api.WaMod;

/**
 * Event capture as a mod: the trace bus, its sinks and sources (harness events, WhatsApp log, method
 * and native hooks, bot avatar dump). Config and hook packs live in dataDir; logs, exports and the
 * bot avatar dumps in the public folder.
 */
public final class Main implements WaMod {
    @Override
    public void onEnable(ModContext ctx) {
        WaTrace.install(ctx);
        ctx.settings().category("debug", "Depuração", 10);
        ctx.settings().entry("debug", "capture", "Captura", "capture", () -> WaTrace.config().enabled, new CaptureScreen());
    }

    @Override
    public void onDisable() {
        WaTrace.uninstall();
    }
}
