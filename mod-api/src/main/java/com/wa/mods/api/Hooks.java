package com.wa.mods.api;

import java.lang.reflect.Member;
import java.lang.reflect.Method;

/**
 * Method replacement backed by the harness's ART hook engine. The engine loads on the first call to
 * {@link #ready()} or {@link #hook}, so nothing native is added while a mod hooks nothing.
 */
public interface Hooks {
    /** Starts the engine if needed; false when it cannot run on this device (see {@link #error()}). */
    boolean ready();

    /** Why the engine is unavailable, or null. */
    String error();

    /**
     * Replaces {@code target}: every call runs {@code callback} instead. Returns the backup method that
     * runs the original (call it with {@code backup.invoke(thisObject, params)}), or null if refused,
     * including when another callback already holds the method.
     */
    Method hook(Member target, Callback callback);

    /**
     * Restores the original: calls go straight to it again. The native hook itself stays until the
     * process ends (removing it with a thread inside the method corrupts the heap) and is reused by a
     * later {@link #hook} of the same method.
     */
    boolean unhook(Member target);

    interface Callback {
        /** {@code args} holds {@code this} first for instance methods, then the parameters. */
        Object call(Object[] args) throws Throwable;
    }
}
