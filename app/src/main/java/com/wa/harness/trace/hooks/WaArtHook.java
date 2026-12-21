package com.wa.harness.trace.hooks;

import java.lang.reflect.Member;
import java.lang.reflect.Method;

/**
 * JNI bridge to libwa_art_hooks.so (LSPlant + ShadowHook). The library is loaded on first use,
 * so nothing native is added to the process while method hooks are off.
 */
final class WaArtHook {
    private static Boolean sReady;
    private static String sError;

    private WaArtHook() {
    }

    static synchronized boolean ensureReady() {
        if (sReady != null) return sReady;
        try {
            System.loadLibrary("wa_art_hooks");
            sReady = nativeInit();
            if (!sReady) sError = "lsplant::Init falhou (ver logcat WaArtHook)";
        } catch (UnsatisfiedLinkError e) {
            sReady = false;
            sError = "hooks de método indisponíveis nesta ABI (" + com.wa.harness.WaAbi.current() + ")";
        } catch (Throwable t) {
            sReady = false;
            sError = String.valueOf(t);
        }
        return sReady;
    }

    static String error() {
        return sError;
    }

    static Method hook(Member target, Object hooker, Method callback) {
        Object backup = nativeHook(target, hooker, callback);
        return backup instanceof Method ? (Method) backup : null;
    }

    static boolean unhook(Member target) {
        return nativeUnhook(target);
    }

    private static native boolean nativeInit();

    private static native Object nativeHook(Member target, Object hooker, Method callback);

    private static native boolean nativeUnhook(Member target);

    @SuppressWarnings("unused")
    private static native boolean nativeDeoptimize(Member target);
}
