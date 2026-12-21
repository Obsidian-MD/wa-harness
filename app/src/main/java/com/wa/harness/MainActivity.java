package com.wa.harness;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Direct launcher Activity: boots the WhatsApp runtime immediately and closes itself once
 * WhatsApp Main/HomeActivity launches, keeping all customization inside WhatsApp's Settings.
 * Only renders a fallback recovery panel if boot fails or when explicitly requested via extra.
 */
public final class MainActivity extends Activity {
    private LinearLayout errorPanel;
    private TextView statusLabel;
    private TextView logView;
    private Button retryBtn;
    private final StringBuilder screenBuffer = new StringBuilder();
    private volatile boolean isRunning = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        if (getIntent() != null && getIntent().getBooleanExtra("open_settings", false)) {
            startActivity(new Intent(this, WaSettingsActivity.class));
            finish();
            return;
        }
        if (getIntent() != null && getIntent().getBooleanExtra("auto_diagnostics", false)) {
            setContentView(buildSplashUi());
            triggerTf1();
            return;
        }

        setContentView(buildSplashUi());
        if (askFilesAccess()) return;
        triggerTf2Direct();
    }

    private static final int REQUEST_FILES_ACCESS = 41;

    /**
     * First launch only: sends the user to the all-files access screen, so mods, packs and exports live in
     * /sdcard/WaHarness/<account>; the boot continues when the user comes back, granted or not.
     */
    private boolean askFilesAccess() {
        if (com.wa.harness.mods.WaStorage.hasAllFilesAccess()) return false;
        android.content.SharedPreferences prefs = getSharedPreferences("wa_harness_boot", MODE_PRIVATE);
        if (prefs.getBoolean("files_access_asked", false)) return false;
        prefs.edit().putBoolean("files_access_asked", true).apply();
        try {
            // For a result, so the settings screen opens in this task and "back" returns here.
            startActivityForResult(new Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    android.net.Uri.parse("package:" + com.wa.harness.mods.WaStorage.realPackage(this))), REQUEST_FILES_ACCESS);
        } catch (Throwable t) {
            return false;
        }
        statusLabel.setText("Permita o acesso a todos os arquivos para usar a pasta /sdcard/WaHarness");
        Toast.makeText(this, "Ative o acesso a todos os arquivos e volte", Toast.LENGTH_LONG).show();
        return true;
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_FILES_ACCESS) triggerTf2Direct();
    }

    private View buildSplashUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.parseColor("#0B141A"));
        root.setPadding(dp(18), dp(42), dp(18), dp(24));

        TextView title = new TextView(this);
        title.setText("WhatsApp");
        title.setTextColor(Color.parseColor("#25D366"));
        title.setTextSize(24f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        statusLabel = new TextView(this);
        statusLabel.setText("Iniciando...");
        statusLabel.setTextColor(Color.parseColor("#8696A0"));
        statusLabel.setTextSize(13f);
        statusLabel.setGravity(Gravity.CENTER);
        statusLabel.setPadding(0, dp(8), 0, dp(16));
        root.addView(statusLabel);

        errorPanel = new LinearLayout(this);
        errorPanel.setOrientation(LinearLayout.VERTICAL);
        errorPanel.setVisibility(View.GONE);
        LinearLayout.LayoutParams epLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        errorPanel.setLayoutParams(epLp);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        retryBtn = makeButton("Tentar Novamente", "#25D366", "#0B141A");
        retryBtn.setOnClickListener(v -> triggerTf2Direct());
        Button settingsBtn = makeButton("Config. Harness", "#202C33", "#E9EDEF");
        settingsBtn.setOnClickListener(v -> startActivity(new Intent(this, WaSettingsActivity.class)));
        Button copyBtn = makeButton("Copiar Log", "#202C33", "#8696A0");
        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = getSystemService(ClipboardManager.class);
            if (cm != null && logView != null) {
                cm.setPrimaryClip(ClipData.newPlainText("wa_boot_log", logView.getText()));
                Toast.makeText(this, "Log copiado", Toast.LENGTH_SHORT).show();
            }
        });
        addEqualChild(btnRow, retryBtn, dp(6));
        addEqualChild(btnRow, settingsBtn, dp(6));
        addEqualChild(btnRow, copyBtn, 0);
        errorPanel.addView(btnRow);

        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scLp.topMargin = dp(10);
        scroll.setLayoutParams(scLp);

        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#E9EDEF"));
        logView.setBackgroundColor(Color.parseColor("#111B21"));
        logView.setTextSize(11f);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(dp(10), dp(10), dp(10), dp(10));
        scroll.addView(logView);
        errorPanel.addView(scroll);

        root.addView(errorPanel);
        return root;
    }

    private void triggerTf2Direct() {
        if (isRunning) {
            return;
        }
        isRunning = true;
        errorPanel.setVisibility(View.GONE);
        statusLabel.setText("Iniciando...");
        screenBuffer.setLength(0);

        WaBootstrap.runAsync(this, new WaBootstrap.Listener() {
            @Override
            public void onLine(String line) {
                runOnUiThread(() -> {
                    screenBuffer.append(line).append('\n');
                    if (logView != null) {
                        logView.setText(screenBuffer.toString());
                    }
                });
            }

            @Override
            public void onFinished(boolean success, String fullReport) {
                runOnUiThread(() -> {
                    isRunning = false;
                    if (success) {
                        finish();
                    } else {
                        statusLabel.setText("Falha ao iniciar o WhatsApp");
                        statusLabel.setTextColor(Color.parseColor("#FF8A80"));
                        logView.setText(fullReport);
                        errorPanel.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    private void triggerTf1() {
        if (isRunning) {
            return;
        }
        isRunning = true;
        statusLabel.setText("Executando diagnóstico...");
        errorPanel.setVisibility(View.VISIBLE);
        screenBuffer.setLength(0);

        WaBootDiagnostics.runAsync(this, new WaBootDiagnostics.Listener() {
            @Override
            public void onLine(String line) {
                runOnUiThread(() -> {
                    screenBuffer.append(line).append('\n');
                    logView.setText(screenBuffer.toString());
                });
            }

            @Override
            public void onFinished(boolean success, String fullReport) {
                runOnUiThread(() -> {
                    isRunning = false;
                    logView.setText(fullReport);
                });
            }
        });
    }

    private Button makeButton(String text, String bgHex, String fgHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setTextColor(Color.parseColor(fgHex));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        gd.setCornerRadius(dp(8));
        b.setBackground(gd);
        b.setPadding(dp(8), dp(8), dp(8), dp(8));
        return b;
    }

    private void addEqualChild(LinearLayout row, View child, int rightMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = rightMarginPx;
        child.setLayoutParams(lp);
        row.addView(child);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
