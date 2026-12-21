package com.wa.harness.trace;

import com.wa.mods.api.Natives;

/**
 * Entry point of native events: harness_jni.c looks this class and {@link #emit} up by name at
 * JNI_OnLoad, so both stay here. Events go to the listener a mod set through {@link Natives}.
 */
public final class WaTrace {
    private static volatile Natives.Listener sListener;

    private WaTrace() {
    }

    public static void setListener(Natives.Listener listener) {
        sListener = listener;
    }

    public static Natives.Listener listener() {
        return sListener;
    }

    /** Called from native code. */
    public static void emit(String channel, String kind, String source, Object payload) {
        Natives.Listener l = sListener;
        if (l == null) return;
        try {
            l.onEvent(channel, kind, source, payload);
        } catch (Throwable ignored) {
        }
    }
}
