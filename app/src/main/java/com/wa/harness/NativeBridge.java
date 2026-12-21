package com.wa.harness;

/**
 * JNI bridge to libwa_harness.so (logging, /proc/self/maps diagnostics,
 * and anonymous ELF loading via WA_LOAD_ANONYMOUS).
 */
public final class NativeBridge {
    private static volatile boolean sLoaded = false;

    private NativeBridge() {}

    public static synchronized void ensureLoaded() {
        if (!sLoaded) {
            System.loadLibrary("wa_harness");
            sLoaded = true;
        }
    }

    public static native String nativeInit(String sandboxDir, String baseApkPath, String[] splitPaths);

    public static native String nativeScanMaps(String filter);

    public static native int nativeLoadAnonymousMod(String modSoPath);

    public static native int[] nativeGetThemeOverride();

    public static native String nativeGetLoadedModsSummary();

    /** Gates WaTrace events coming from native mods. */
    public static native void nativeSetNativeTrace(boolean enabled);

    /** Retries hooks on libraries loaded later by WhatsApp; returns how many are pending. */
    public static native int nativeApplyPendingHooks();

    public static native String nativeGetNativeHookSummary();
}
