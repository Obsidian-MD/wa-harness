package com.wa.harness.settings;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.util.Log;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import com.wa.harness.WaPackageLocator;
import com.wa.harness.WaRuntime;
import com.wa.harness.WaSettingsActivity;

/**
 * Hosts harness screens inside WhatsApp's own Licenses activity: its toolbar, theme and Back are
 * WhatsApp's, the harness only swaps the license text for a screen and sets the title.
 */
public final class WaSettingsHost {
    public static final String EXTRA_SCREEN = "wa_harness_screen";
    private static final String HOST_CLASS = "com.whatsapp.settings.ui.help.Licenses";
    private static final String TAG = "WaSettingsHost";

    private WaSettingsHost() {
    }

    public static void open(Context from, String screen) {
        Intent intent;
        if (WaRuntime.get().isInitialized()) {
            intent = new Intent().setClassName(WaPackageLocator.TARGET_PACKAGE, HOST_CLASS);
        } else {
            Context host = WaRuntime.get().getHostContext();
            intent = new Intent(host != null ? host : from, WaSettingsActivity.class);
        }
        intent.putExtra(EXTRA_SCREEN, screen);
        if (!(from instanceof Activity)) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        from.startActivity(intent);
    }

    /** Called on create and resume of every WhatsApp activity; only acts on the host carrying a screen. */
    public static void attachIfHost(Activity activity) {
        if (!HOST_CLASS.equals(activity.getClass().getName())) return;
        Intent intent = activity.getIntent();
        String screen = intent != null ? intent.getStringExtra(EXTRA_SCREEN) : null;
        if (screen == null) return;
        try {
            attach(activity, screen);
        } catch (Throwable t) {
            Log.w(TAG, "attach " + screen, t);
        }
    }

    static void rebuild(Activity activity) {
        if (activity instanceof WaSettingsActivity) {
            ((WaSettingsActivity) activity).rebuild();
        } else {
            attachIfHost(activity);
        }
    }

    private static void attach(Activity activity, String screen) {
        ScrollView scroll = container(activity);
        if (scroll == null) return;
        WaSettingsUi.Palette palette = (WaSettingsUi.Palette) scroll.getTag(R_TAG);
        View content = WaSettingsScreens.content(activity, screen, palette);
        scroll.removeAllViews();
        scroll.addView(content);
        setTitle(activity, WaSettingsScreens.title(screen));
    }

    private static final int R_TAG = 0x7e5e0001;

    /** First call replaces the license TextView with a ScrollView tagged with the derived palette. */
    private static ScrollView container(Activity activity) {
        View found = find(activity, "licenses_view");
        if (found == null) return null;
        if (found.getTag(R_TAG) instanceof WaSettingsUi.Palette) return (ScrollView) found;
        if (!(found instanceof TextView)) return null;
        TextView text = (TextView) found;
        WaSettingsUi.Palette palette = WaSettingsUi.Palette.from(text.getCurrentTextColor());
        ViewGroup parent = (ViewGroup) text.getParent();
        ScrollView scroll;
        if (parent instanceof ScrollView) {
            scroll = (ScrollView) parent;
            scroll.setPadding(0, 0, 0, 0);
        } else {
            scroll = new ScrollView(activity);
            int index = parent.indexOfChild(text);
            parent.removeView(text);
            parent.addView(scroll, index, text.getLayoutParams());
        }
        scroll.setId(text.getId());
        scroll.setTag(R_TAG, palette);
        scroll.setFillViewport(true);
        return scroll;
    }

    private static View find(Activity activity, String name) {
        int id = activity.getResources().getIdentifier(name, "id", WaPackageLocator.TARGET_PACKAGE);
        return id == 0 ? null : activity.findViewById(id);
    }

    private static void setTitle(Activity activity, CharSequence title) {
        View toolbar = find(activity, "licenses_toolbar");
        if (toolbar != null) {
            try {
                toolbar.getClass().getMethod("setTitle", CharSequence.class).invoke(toolbar, title);
                return;
            } catch (Throwable ignored) {
            }
        }
        activity.setTitle(title);
    }
}
