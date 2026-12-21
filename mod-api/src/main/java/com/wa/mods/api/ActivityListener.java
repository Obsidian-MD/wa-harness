package com.wa.mods.api;

import android.app.Activity;

/**
 * Called for WhatsApp activities only (never the harness's own). {@code onResumed} is the usual spot
 * to attach an overlay or restyle the view tree, since it runs after WhatsApp lays the screen out.
 */
public interface ActivityListener {
    default void onCreated(Activity activity) {}

    default void onResumed(Activity activity) {}

    default void onDestroyed(Activity activity) {}
}
