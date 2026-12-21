package com.wa.mods.api;

/**
 * The harness's native layer. Native mods report through the harness's {@code trace_emit}; those events
 * reach the listener set here once {@link #setEventsEnabled} is on.
 */
public interface Natives {
    interface Listener {
        /** {@code payload} is a String, or null. Called on the native thread that emitted it. */
        void onEvent(String channel, String kind, String source, Object payload);
    }

    void setListener(Listener listener);

    /** Gates native emission at the source; off costs one flag check per event. */
    void setEventsEnabled(boolean enabled);

    /**
     * Loads a native mod shipped inside the harness APK ({@code lib/<abi>/<soName>}) anonymously,
     * without a file mapping. Returns the loader's rc, 0 on success; loading twice is a no-op.
     */
    int loadBuiltin(String soName);

    /** Retries native hooks whose target library was not loaded yet; returns how many are still pending. */
    int applyPendingHooks();

    /** One line per native hook, for status screens. */
    String hookSummary();
}
