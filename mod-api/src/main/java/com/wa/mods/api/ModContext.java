package com.wa.mods.api;

import android.content.Context;

import java.io.File;

/**
 * Everything a mod is given by the harness. Valid only between {@link WaMod#onEnable} and
 * {@link WaMod#onDisable}; do not cache it past disable.
 */
public interface ModContext {
    /** The mod id from its manifest, e.g. {@code "wa.inspector"}. */
    String id();

    /** Private writable folder for this mod ({@code mods/<id>/data}); survives updates of the mod. */
    File dataDir();

    /** WhatsApp's own Context (its package, resources and theme). Not the harness package. */
    Context hostContext();

    ModLog log();

    /** Listen to WhatsApp activity lifecycle to attach overlays or restyle views. */
    Activities activities();

    /** Add categories, entries and screens to the harness settings. */
    Settings settings();

    /** Receive and list data packs ({@code .wapack}) whose {@code type} this mod declares. */
    Packs packs();

    /** Override WDS colors and the font the host resources resolve. */
    ModResources resources();

    /**
     * Public folder for files the user should find: {@code /sdcard/WaHarness/WaHarness[N]/<id>}, where N
     * is the harness copy number (none for the original). Falls back to the app's external files dir
     * when there is no all-files access. Created on demand.
     */
    File publicDir();

    /** Replace methods of WhatsApp (or the framework) at runtime. Hooks still in place are removed on disable. */
    Hooks hooks();

    /** Events and controls of the harness's native layer. Cleared on disable. */
    Natives natives();

    /** The WhatsApp being hosted: its class loader, APK and, once started, its Context. */
    WhatsApp wa();
}
