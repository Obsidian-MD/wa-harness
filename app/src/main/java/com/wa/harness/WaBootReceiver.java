package com.wa.harness;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Restarts WaKeepAliveService after device boot, APK update, or task removal when a WhatsApp
 * session already exists in the sandbox.
 */
public final class WaBootReceiver extends BroadcastReceiver {
    private static final String TAG = "WaHarness";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                && !WaKeepAliveService.ACTION_RESTART_KEEPALIVE.equals(action)) {
            return;
        }
        if (WaKeepAliveService.hasLoggedInSession(context)) {
            Log.i(TAG, "[WaBootReceiver] starting keepalive for action=" + action);
            WaKeepAliveService.ensureStarted(context);
        }
    }
}
