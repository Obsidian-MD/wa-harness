package com.wa.mods.inspector;

import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.SparseArray;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.Locale;

/** Stable view identity and color helpers, independent of WhatsApp's shifting R.id constants. */
final class Views {
    static final String OVERLAY_TAG = "__wa_ui_inspector_overlay";

    private static final SparseArray<String> ID_NAME_CACHE = new SparseArray<>();

    private Views() {}

    static String resEntryName(View view) {
        if (view == null) return "";
        int id = view.getId();
        if (id == View.NO_ID || id == 0) return "";
        synchronized (ID_NAME_CACHE) {
            String cached = ID_NAME_CACHE.get(id);
            if (cached != null) return cached;
        }
        String resolved = "";
        try {
            resolved = view.getResources().getResourceEntryName(id);
        } catch (Throwable ignored) {
        }
        if (resolved == null) resolved = "";
        synchronized (ID_NAME_CACHE) {
            ID_NAME_CACHE.put(id, resolved);
        }
        return resolved;
    }

    static boolean isGenericLayoutClass(String cls) {
        if (cls == null || cls.isEmpty()) return true;
        switch (cls) {
            case "View": case "ViewGroup": case "FrameLayout": case "LinearLayout":
            case "RelativeLayout": case "ConstraintLayout": case "CoordinatorLayout":
            case "ScrollView": case "HorizontalScrollView": case "NestedScrollView":
            case "LinearLayoutCompat": case "AppCompatView":
                return true;
            default:
                return false;
        }
    }

    static String toHexArgb(int color) {
        return String.format(Locale.US, "#%08X", color);
    }

    static int parseColorOrZero(String raw) {
        if (raw == null) return 0;
        String t = raw.trim();
        if (t.isEmpty()) return 0;
        if (!t.startsWith("#")) t = "#" + t;
        try {
            return Color.parseColor(t);
        } catch (IllegalArgumentException e) {
            return 0;
        }
    }

    static int backgroundColor(View v) {
        Drawable bg = v.getBackground();
        return bg instanceof ColorDrawable ? ((ColorDrawable) bg).getColor() : 0;
    }

    static int textColor(View v) {
        return v instanceof TextView ? ((TextView) v).getCurrentTextColor() : 0;
    }

    static boolean hasText(View v) {
        return v instanceof TextView && ((TextView) v).getText() != null && ((TextView) v).getText().length() > 0;
    }

    static boolean hasImage(View v) {
        return v instanceof ImageView && ((ImageView) v).getDrawable() != null;
    }
}
