package com.wa.harness;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Injects a native-looking "WA Harness" row inside WhatsApp's own SettingsTabActivity
 * without replacing or breaking any native WhatsApp settings items.
 */
public final class WaSettingsInjectorHook {
    private static final String TAG = "WaHarness";
    private static final String WA_SETTINGS_ROW_TAG = "__wa_harness_settings_entry";

    private static final String[] ANCHOR_ID_NAMES = {
            "companion_settings_account_info",
            "privacy_preference",
            "settings_chat",
            "settings_notifications"
    };

    private WaSettingsInjectorHook() {}

    public static void attachIfSettings(Activity activity) {
        if (activity == null) {
            return;
        }
        String name = activity.getClass().getName();
        if (!"com.whatsapp.settings.ui.main.SettingsTabActivity".equals(name)
                && !"com.whatsapp.settings.ui.SettingsTabActivity".equals(name)) {
            return;
        }

        Window window = activity.getWindow();
        if (window == null) {
            return;
        }
        View decor = window.getDecorView();
        if (decor == null) {
            return;
        }

        decor.post(() -> tryInjectSettingsSection(activity, decor));
        decor.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (decor.findViewWithTag(WA_SETTINGS_ROW_TAG) == null) {
                tryInjectSettingsSection(activity, decor);
            }
        });
    }

    private static void tryInjectSettingsSection(Activity activity, View decor) {
        if (activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        if (decor.findViewWithTag(WA_SETTINGS_ROW_TAG) != null) {
            return;
        }

        View anchor = findAnchorRow(decor);
        if (anchor == null || !(anchor.getParent() instanceof ViewGroup)) {
            return;
        }
        ViewGroup parent = (ViewGroup) anchor.getParent();
        int anchorIndex = parent.indexOfChild(anchor);
        if (anchorIndex < 0) {
            return;
        }

        int[] colors = sampleTextColors(anchor);
        View entryRow = buildSettingsRow(activity, colors[0], colors[1]);
        parent.addView(entryRow, anchorIndex);
        Log.i(TAG, "[WaSettingsInjectorHook] Injected WA Harness row at index=" + anchorIndex);
    }

    private static View findAnchorRow(View root) {
        for (String idName : ANCHOR_ID_NAMES) {
            int id = root.getResources().getIdentifier(idName, "id", WaPackageLocator.TARGET_PACKAGE);
            if (id != 0) {
                View found = root.findViewById(id);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private static int[] sampleTextColors(View anchor) {
        int primary = Color.parseColor("#E9EDEF");
        int secondary = Color.parseColor("#8696A0");
        if (anchor instanceof ViewGroup) {
            TextView first = null;
            TextView second = null;
            ListHolder holder = new ListHolder();
            collectTextViews((ViewGroup) anchor, holder);
            for (TextView tv : holder.items) {
                if (first == null) {
                    first = tv;
                } else if (second == null) {
                    second = tv;
                    break;
                }
            }
            if (first != null) {
                primary = first.getCurrentTextColor();
            }
            if (second != null) {
                secondary = second.getCurrentTextColor();
            }
        }
        return new int[] { primary, secondary };
    }

    private static final class ListHolder {
        final java.util.List<TextView> items = new java.util.ArrayList<>();
    }

    private static void collectTextViews(ViewGroup group, ListHolder out) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView) {
                out.items.add((TextView) child);
            } else if (child instanceof ViewGroup) {
                collectTextViews((ViewGroup) child, out);
            }
        }
    }

    private static View buildSettingsRow(Activity activity, int titleColor, int subtitleColor) {
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(activity);
        row.setTag(WA_SETTINGS_ROW_TAG);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        row.setMinimumHeight(Math.round(72 * d));
        row.setPadding(Math.round(24 * d), Math.round(14 * d), Math.round(24 * d), Math.round(14 * d));
        row.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TypedValue outValue = new TypedValue();
        if (activity.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)) {
            row.setBackgroundResource(outValue.resourceId);
        }

        TextView iconBadge = new TextView(activity);
        iconBadge.setText("WA");
        iconBadge.setTextColor(Color.parseColor("#0B141A"));
        iconBadge.setTextSize(11f);
        iconBadge.setTypeface(Typeface.DEFAULT_BOLD);
        iconBadge.setGravity(Gravity.CENTER);
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(Color.parseColor("#25D366"));
        iconBadge.setBackground(badgeBg);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                Math.round(26 * d), Math.round(26 * d));
        badgeLp.rightMargin = Math.round(22 * d);
        iconBadge.setLayoutParams(badgeLp);

        LinearLayout textCol = new LinearLayout(activity);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView titleTv = new TextView(activity);
        titleTv.setText("WA Harness");
        titleTv.setTextColor(titleColor);
        titleTv.setTextSize(16f);

        TextView subTv = new TextView(activity);
        subTv.setText("Customização visual, inspetor dinâmico e mods");
        subTv.setTextColor(subtitleColor);
        subTv.setTextSize(14f);
        subTv.setPadding(0, Math.round(2 * d), 0, 0);

        textCol.addView(titleTv);
        textCol.addView(subTv);
        row.addView(iconBadge);
        row.addView(textCol);

        row.setOnClickListener(v -> com.wa.harness.settings.WaSettingsHost.open(activity, com.wa.harness.settings.WaSettingsScreens.HOME));

        return row;
    }
}
