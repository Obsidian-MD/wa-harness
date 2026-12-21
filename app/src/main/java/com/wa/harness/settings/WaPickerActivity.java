package com.wa.harness.settings;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import com.wa.mods.api.FilePick;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Translucent harness activity that runs a document pick for a WhatsApp-hosted settings screen. */
public final class WaPickerActivity extends Activity {
    static final String EXTRA_KIND = "kind";
    static final String EXTRA_MIME = "mime";
    static final String EXTRA_TOKEN = "token";
    private static final int REQUEST = 1;

    // Pending mod file-pick callbacks, keyed by a one-shot token passed through the intent.
    private static final Map<String, FilePick> CALLBACKS = new ConcurrentHashMap<>();

    static String register(FilePick callback) {
        String token = UUID.randomUUID().toString();
        CALLBACKS.put(token, callback);
        return token;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) return;
        String mime = getIntent().getStringExtra(EXTRA_MIME);
        Intent pick = mime != null && mime.startsWith("image/") && android.os.Build.VERSION.SDK_INT >= 33
                ? new Intent(android.provider.MediaStore.ACTION_PICK_IMAGES)
                : new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime);
        try {
            startActivityForResult(pick, REQUEST);
        } catch (Throwable t) {
            Toast.makeText(this, "Seletor de arquivos indisponível", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        Uri uri = resultCode == RESULT_OK && data != null ? data.getData() : null;
        String token = getIntent().getStringExtra(EXTRA_TOKEN);
        if (token != null) {
            FilePick cb = CALLBACKS.remove(token);
            if (cb != null && uri != null) {
                try {
                    cb.onPicked(uri);
                } catch (Throwable t) {
                    Toast.makeText(this, "Falha: " + t.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
        } else if (uri != null) {
            String msg;
            try {
                msg = WaSettingsScreens.applyPick(this, getIntent().getStringExtra(EXTRA_KIND), uri);
            } catch (Throwable t) {
                msg = "Falha: " + t.getMessage();
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
