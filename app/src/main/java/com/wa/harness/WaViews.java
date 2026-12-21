package com.wa.harness;

import android.graphics.Color;
import android.util.SparseArray;
import android.view.View;

import java.util.Locale;

/**
 * Stable view identity and color helpers used by the message serializer. The inspector mod carries
 * its own copy; this stays in core for the JSON dump, independent of any mod.
 */
public final class WaViews {
    public static final String OVERLAY_TAG = "__wa_ui_inspector_overlay";

    private static final SparseArray<String> ID_NAME_CACHE = new SparseArray<>();

    private WaViews() {}

    public static String getResourceEntryNameSafe(View view) {
        if (view == null) {
            return "";
        }
        int id = view.getId();
        if (id == View.NO_ID || id == 0) {
            return "";
        }
        synchronized (ID_NAME_CACHE) {
            String cached = ID_NAME_CACHE.get(id);
            if (cached != null) {
                return cached;
            }
        }
        String resolved = "";
        try {
            resolved = view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
        }
        if (resolved == null) {
            resolved = "";
        }
        synchronized (ID_NAME_CACHE) {
            ID_NAME_CACHE.put(id, resolved);
        }
        return resolved;
    }

    public static String toHexArgb(int color) {
        return String.format(Locale.US, "#%08X", color);
    }

    public static int parseColorOrZero(String raw) {
        if (raw == null) {
            return 0;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return 0;
        }
        if (!trimmed.startsWith("#")) {
            trimmed = "#" + trimmed;
        }
        try {
            return Color.parseColor(trimmed);
        } catch (IllegalArgumentException e) {
            return 0;
        }
    }
}
