package com.wa.harness;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.view.Gravity;
import android.widget.TextView;

/**
 * Fallback Activity for virtualized WhatsApp Activities.
 * If Android cold-starts a Stub*Activity directly (e.g. from a background notification or task
 * restore before WaInstrumentation is installed), boots AppShell headlessly and re-dispatches.
 */
public final class StubActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Ignore savedInstanceState so Android never tries to restore stale WhatsApp fragments/views
        // on a bare StubActivity after process recreation or WhatsApp version update.
        super.onCreate(null);
        handleColdStart(this);
    }

    @Override
    protected void onRestoreInstanceState(Bundle savedInstanceState) {
        // Never unmarshal obfuscated WhatsApp Parcelables on a bare stub Activity.
    }

    @Override
    public void onRestoreInstanceState(Bundle savedInstanceState, PersistableBundle persistentState) {
        // Never unmarshal obfuscated WhatsApp Parcelables on a bare stub Activity.
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        // Do not persist stub hierarchy state across process deaths.
    }

    static void handleColdStart(Activity stub) {
        TextView tv = new TextView(stub);
        tv.setText("Iniciando WhatsApp...");
        tv.setTextColor(Color.parseColor("#E9EDEF"));
        tv.setBackgroundColor(Color.parseColor("#0B141A"));
        tv.setGravity(Gravity.CENTER);
        stub.setContentView(tv);

        Intent original = stub.getIntent();
        Intent relaunch = original != null ? new Intent(original) : new Intent();
        ComponentName target = extractTargetComponent(relaunch);
        if (target == null) {
            target = new ComponentName(WaPackageLocator.TARGET_PACKAGE, "com.whatsapp.Main");
        }
        relaunch.removeExtra(WaActivityManagerProxy.EXTRA_TARGET_COMPONENT);
        relaunch.setComponent(target);
        relaunch.setPackage(WaPackageLocator.TARGET_PACKAGE);
        relaunch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        WaBootstrap.ensureHeadlessBootAsync(stub, () -> {
            WaContext waCtx = WaRuntime.get().getWaContext();
            if (waCtx != null) {
                waCtx.startActivity(relaunch);
            }
            stub.finish();
        });
    }

    @SuppressWarnings("deprecation")
    private static ComponentName extractTargetComponent(Intent intent) {
        if (intent == null || !intent.hasExtra(WaActivityManagerProxy.EXTRA_TARGET_COMPONENT)) {
            return null;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return intent.getParcelableExtra(
                    WaActivityManagerProxy.EXTRA_TARGET_COMPONENT, ComponentName.class);
        }
        return intent.getParcelableExtra(WaActivityManagerProxy.EXTRA_TARGET_COMPONENT);
    }
}
