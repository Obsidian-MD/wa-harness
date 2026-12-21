package com.wa.harness;

/**
 * Minimal helper loaded inside a child PathClassLoader whose parent is waClassLoader.
 * Calling System.load() from this class ensures ART uses the bridge/WhatsApp ClassLoader
 * and linker namespace during JNI_OnLoad.
 */
public final class GuestNativeLoader {
    private GuestNativeLoader() {}

    @SuppressWarnings("UnsafeDynamicallyLoadedCode")
    public static void load(String path) {
        System.load(path);
    }

    public static void loadLibrary(String name) {
        System.loadLibrary(name);
    }
}
