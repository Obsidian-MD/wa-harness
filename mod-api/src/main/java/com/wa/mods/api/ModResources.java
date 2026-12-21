package com.wa.mods.api;

import android.content.res.Resources;
import android.graphics.Typeface;
import android.util.SparseIntArray;

/**
 * Overrides WhatsApp resolves through the host Resources. The harness merges the overrides of all
 * enabled mods; a mod sets its own and the harness drops them when the mod is disabled.
 */
public interface ModResources {
    /** Map of host color resource id to ARGB. Replaces this mod's previous map. */
    void setColorOverrides(SparseIntArray overrides);

    /** Font returned for WhatsApp's fonts, or {@code null} to stop overriding it. */
    void setTypeface(Typeface typeface);

    /** Drop this mod's overrides without waiting for disable. */
    void clear();

    /** WhatsApp's own Resources, to resolve WDS tokens and ids. */
    Resources waResources();
}
