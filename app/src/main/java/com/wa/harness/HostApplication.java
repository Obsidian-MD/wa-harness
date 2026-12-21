package com.wa.harness;

import android.app.Application;
import android.content.Context;
import android.util.Log;

/**
 * Host application entry point for WA Harness.
 * Keeps the original WhatsApp APK untouched and isolates writable data under the host sandbox.
 */
public final class HostApplication extends Application {
    private static final String TAG = "WaHarness";
    private static HostApplication sInstance;

    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        sInstance = this;
        Log.i(TAG, "HostApplication.attachBaseContext pkg=" + getPackageName());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NativeBridge.ensureLoaded();
        Log.i(TAG, "HostApplication.onCreate complete");
    }

    public static HostApplication getInstance() {
        return sInstance;
    }
}
