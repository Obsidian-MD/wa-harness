package com.wa.harness;

import android.app.Activity;
import android.os.Bundle;
import android.os.PersistableBundle;

/**
 * Translucent stub for transparent/overlay WhatsApp Activities.
 */
public final class StubTranslucentActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(null);
        StubActivity.handleColdStart(this);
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
}
