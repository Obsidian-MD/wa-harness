package com.wa.harness;

import android.app.Activity;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.wa.harness.settings.WaSettingsHost;
import com.wa.harness.settings.WaSettingsScreens;
import com.wa.harness.settings.WaSettingsUi;

/**
 * Entry point for harness settings. With WhatsApp loaded it forwards to the WhatsApp-hosted
 * screen; otherwise it shows the same screen under a minimal toolbar of its own.
 */
public final class WaSettingsActivity extends Activity {
    private ScrollView scroll;
    private String screen;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        screen = getIntent().getStringExtra(WaSettingsHost.EXTRA_SCREEN);
        if (screen == null) screen = WaSettingsScreens.HOME;
        if (WaRuntime.get().isInitialized()) {
            WaSettingsHost.open(this, screen);
            finish();
            return;
        }
        WaSettingsUi.Palette palette = WaSettingsUi.Palette.from(0xFFE9EDEF);
        WaSettingsUi ui = new WaSettingsUi(this, palette);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF0B141A);
        root.setFitsSystemWindows(true);
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setMinimumHeight(ui.dp(64));
        ui.row("back", WaSettingsScreens.title(screen)).onClick(this::finish).addTo(bar);
        root.addView(bar);
        scroll = new ScrollView(this);
        root.addView(scroll, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        getWindow().setStatusBarColor(Color.TRANSPARENT);
        setContentView(root);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (scroll != null) rebuild();
    }

    public void rebuild() {
        scroll.removeAllViews();
        scroll.addView(WaSettingsScreens.content(this, screen, WaSettingsUi.Palette.from(0xFFE9EDEF)));
    }
}
