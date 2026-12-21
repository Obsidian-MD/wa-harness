package com.wa.mods.theme;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.PorterDuff;
import android.graphics.Typeface;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toolbar;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.WeakHashMap;

/**
 * Applies reversible WDS visual overrides (WDSToolbar, WDSFab, WDSWallpaper,
 * ConversationListViewImpl bubbles, WDSButton, and TextViews) on WhatsApp Activities.
 */
public final class ThemeHook {
    private static final WeakHashMap<View, Integer> sStyledSignatures = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> sToolbarGuards = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> sFabGuards = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> sWallpaperGuards = new WeakHashMap<>();
    private static final WeakHashMap<View, Boolean> sListGuards = new WeakHashMap<>();
    private static final WeakHashMap<TextView, Integer> sTextStyledViews = new WeakHashMap<>();

    private static volatile boolean sWdsFabFieldsResolved = false;
    private static volatile Field sWdsFabA03;
    private static volatile Field sWdsFabA04;
    private static volatile Field sWdsFabA0A;
    private static volatile Field sWdsFabA0D;

    private static volatile boolean sWallpaperMethodResolved = false;
    private static volatile Method sWallpaperSetDrawable;

    private static volatile boolean sConvIdsResolved = false;
    private static volatile int sIdMainLayout = 0;
    private static volatile int sIdStatus = 0;

    private interface WaWallpaperMarker {
        int getThemeSignature();
    }

    private static final class WaWallpaperColorDrawable extends ColorDrawable implements WaWallpaperMarker {
        private final int signature;

        WaWallpaperColorDrawable(int color, int signature) {
            super(color);
            this.signature = signature;
        }

        @Override
        public int getThemeSignature() {
            return signature;
        }
    }

    private static final class WaWallpaperBitmapDrawable extends BitmapDrawable implements WaWallpaperMarker {
        private final int signature;

        WaWallpaperBitmapDrawable(Resources res, Bitmap bitmap, int signature) {
            super(res, bitmap);
            this.signature = signature;
        }

        @Override
        public int getThemeSignature() {
            return signature;
        }
    }

    private ThemeHook() {}

    @SuppressWarnings("deprecation")
    public static void applyToActivity(Activity activity) {
        if (activity == null) {
            return;
        }
        ThemeConfig cfg = ThemeState.active;
        if (cfg == null || !cfg.enabled) {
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

        // Post after frame layout so Activity startup and Conversation input views are never delayed.
        decor.post(() -> {
            if (activity.isFinishing() || activity.isDestroyed()) {
                return;
            }
            ThemeConfig latest = ThemeState.active;
            if (latest == null || !latest.enabled) {
                return;
            }
            if (latest.toolbarBgColor != 0) {
                window.setStatusBarColor(latest.toolbarBgColor);
            }
            applyRecursive(decor, latest);
        });
    }

    private static void applyRecursive(View view, ThemeConfig cfg) {
        if (view == null) {
            return;
        }
        Object tag = view.getTag();
        if (tag instanceof String && ((String) tag).startsWith("__wa_ui_inspector_overlay")) {
            return; // never restyle the inspector mod's overlay subtree
        }
        String className = view.getClass().getName();
        Integer appliedSig = sStyledSignatures.get(view);
        boolean needsStyle = appliedSig == null || appliedSig.intValue() != cfg.signature;

        if (isToolbarView(view, className)) {
            styleToolbar(view, cfg);
            installToolbarPersistenceGuard(view);
            sStyledSignatures.put(view, cfg.signature);
        } else if (isFabView(className)) {
            styleFab(view, cfg);
            installFabPersistenceGuard(view);
            sStyledSignatures.put(view, cfg.signature);
        } else if (className.endsWith("WDSWallpaper")) {
            styleWallpaper(view, cfg);
            installWallpaperPersistenceGuard(view);
            sStyledSignatures.put(view, cfg.signature);
        } else if (className.endsWith("ConversationListViewImpl") && view instanceof ViewGroup) {
            installConversationListHook((ViewGroup) view, cfg);
            sStyledSignatures.put(view, cfg.signature);
            return;
        } else if (needsStyle) {
            if (className.endsWith("WDSButton") && cfg.accentColor != 0) {
                if (view.getBackground() != null) {
                    view.setBackgroundTintList(ColorStateList.valueOf(cfg.accentColor));
                }
                sStyledSignatures.put(view, cfg.signature);
            } else if (view instanceof TextView) {
                styleTextView((TextView) view, cfg, false);
                sStyledSignatures.put(view, cfg.signature);
            }
        }

        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            int childCount = group.getChildCount();
            for (int i = 0; i < childCount; i++) {
                applyRecursive(group.getChildAt(i), cfg);
            }
        }
    }

    private static boolean isToolbarView(View view, String className) {
        return view instanceof Toolbar
                || className.endsWith("WDSToolbar")
                || className.endsWith("MaterialToolbar")
                || className.endsWith("Toolbar");
    }

    private static boolean isFabView(String className) {
        return className.endsWith("WDSFab") || className.endsWith("FloatingActionButton");
    }

    private static void installToolbarPersistenceGuard(View toolbar) {
        if (Boolean.TRUE.equals(sToolbarGuards.get(toolbar))) {
            return;
        }
        sToolbarGuards.put(toolbar, Boolean.TRUE);
        toolbar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            ThemeConfig cfg = ThemeState.active;
            if (cfg != null && cfg.enabled) {
                styleToolbar(v, cfg);
            }
        });
    }

    private static void styleToolbar(View toolbar, ThemeConfig cfg) {
        if (cfg.toolbarBgColor != 0) {
            Drawable bg = toolbar.getBackground();
            if (!(bg instanceof ColorDrawable) || ((ColorDrawable) bg).getColor() != cfg.toolbarBgColor) {
                toolbar.setBackgroundColor(cfg.toolbarBgColor);
            }
        }
        if (cfg.toolbarTitleColor != 0 && toolbar instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) toolbar;
            for (int i = 0; i < vg.getChildCount(); i++) {
                View child = vg.getChildAt(i);
                if (child instanceof TextView) {
                    TextView tv = (TextView) child;
                    if (tv.getCurrentTextColor() != cfg.toolbarTitleColor) {
                        tv.setTextColor(cfg.toolbarTitleColor);
                    }
                }
            }
        }
    }

    private static synchronized void ensureWdsFabFields(Class<?> fabCls) {
        if (sWdsFabFieldsResolved) {
            return;
        }
        try {
            sWdsFabA03 = fabCls.getDeclaredField("A03");
            sWdsFabA03.setAccessible(true);
            sWdsFabA04 = fabCls.getDeclaredField("A04");
            sWdsFabA04.setAccessible(true);
            sWdsFabA0A = fabCls.getDeclaredField("A0A");
            sWdsFabA0A.setAccessible(true);
            sWdsFabA0D = fabCls.getDeclaredField("A0D");
            sWdsFabA0D.setAccessible(true);
        } catch (Throwable ignored) {
        }
        sWdsFabFieldsResolved = true;
    }

    private static void installFabPersistenceGuard(View fab) {
        if (Boolean.TRUE.equals(sFabGuards.get(fab))) {
            return;
        }
        sFabGuards.put(fab, Boolean.TRUE);
        fab.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            ThemeConfig cfg = ThemeState.active;
            if (cfg != null && cfg.enabled) {
                styleFab(v, cfg);
            }
        });
    }

    private static void styleFab(View fab, ThemeConfig cfg) {
        if (cfg.fabBgColor == 0) {
            return;
        }
        applyWdsFabDirectColors(fab, cfg.fabBgColor, cfg.toolbarTitleColor);
    }

    static void applyWdsFabDirectColors(View fab, int bgColor, int fgColor) {
        if (bgColor == 0) {
            return;
        }
        ColorStateList bgTint = ColorStateList.valueOf(bgColor);
        ColorStateList iconTint = fgColor != 0 ? ColorStateList.valueOf(fgColor) : null;

        if (fab.getClass().getName().endsWith("WDSFab")) {
            ensureWdsFabFields(fab.getClass());
            try {
                if (sWdsFabA03 != null) {
                    ColorStateList curBg = (ColorStateList) sWdsFabA03.get(fab);
                    if (curBg != null && curBg.getDefaultColor() == bgColor) {
                        return;
                    }
                    sWdsFabA03.set(fab, bgTint);
                }
                if (iconTint != null && sWdsFabA04 != null) {
                    sWdsFabA04.set(fab, iconTint);
                }
                boolean useNew = sWdsFabA0D != null && sWdsFabA0D.getBoolean(fab);
                if (useNew) {
                    fab.setBackgroundTintList(bgTint);
                    if (iconTint != null && fab instanceof ImageView) {
                        ((ImageView) fab).setImageTintList(iconTint);
                    }
                    return;
                }
                if (sWdsFabA0A != null) {
                    boolean prevA0A = sWdsFabA0A.getBoolean(fab);
                    sWdsFabA0A.setBoolean(fab, false);
                    fab.setBackgroundTintList(bgTint);
                    if (iconTint != null && fab instanceof ImageView) {
                        ((ImageView) fab).setImageTintList(iconTint);
                    }
                    sWdsFabA0A.setBoolean(fab, prevA0A);
                    return;
                }
            } catch (Throwable ignored) {
            }
        }

        fab.setBackgroundTintMode(PorterDuff.Mode.SRC_IN);
        fab.setBackgroundTintList(bgTint);
        if (iconTint != null && fab instanceof ImageView) {
            ((ImageView) fab).setImageTintList(iconTint);
        }
    }

    private static synchronized void ensureWallpaperMethod(Class<?> wallpaperCls) {
        if (sWallpaperMethodResolved) {
            return;
        }
        try {
            sWallpaperSetDrawable = wallpaperCls.getMethod("setDrawable", Drawable.class);
        } catch (Throwable ignored) {
        }
        sWallpaperMethodResolved = true;
    }

    private static void installWallpaperPersistenceGuard(View wallpaper) {
        if (Boolean.TRUE.equals(sWallpaperGuards.get(wallpaper))) {
            return;
        }
        sWallpaperGuards.put(wallpaper, Boolean.TRUE);
        wallpaper.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            ThemeConfig cfg = ThemeState.active;
            if (cfg != null && cfg.enabled) {
                styleWallpaper(v, cfg);
            }
        });
    }

    private static void styleWallpaper(View view, ThemeConfig cfg) {
        if (!(view instanceof ImageView)) {
            return;
        }
        if (cfg.chatWallpaperBitmap == null && cfg.chatWallpaperBgColor == 0) {
            return;
        }
        ImageView iv = (ImageView) view;
        Drawable existing = iv.getDrawable();
        if (existing instanceof WaWallpaperMarker
                && ((WaWallpaperMarker) existing).getThemeSignature() == cfg.signature) {
            return;
        }

        Drawable targetDrawable;
        if (cfg.chatWallpaperBitmap != null) {
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            targetDrawable = new WaWallpaperBitmapDrawable(
                    iv.getResources(), cfg.chatWallpaperBitmap, cfg.signature);
        } else {
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            targetDrawable = new WaWallpaperColorDrawable(cfg.chatWallpaperBgColor, cfg.signature);
            iv.setBackgroundColor(cfg.chatWallpaperBgColor);
        }

        ensureWallpaperMethod(iv.getClass());
        if (sWallpaperSetDrawable != null) {
            try {
                sWallpaperSetDrawable.invoke(iv, targetDrawable);
                return;
            } catch (Throwable ignored) {
            }
        }
        iv.setImageDrawable(targetDrawable);
    }

    private static synchronized void ensureConversationIds(Resources res) {
        if (sConvIdsResolved || res == null) {
            return;
        }
        try {
            sIdMainLayout = res.getIdentifier("main_layout", "id", "com.whatsapp");
            sIdStatus = res.getIdentifier("status", "id", "com.whatsapp");
        } catch (Throwable ignored) {
        }
        sConvIdsResolved = true;
    }

    private static void installConversationListHook(ViewGroup listView, ThemeConfig cfg) {
        ensureConversationIds(listView.getResources());
        if (!Boolean.TRUE.equals(sListGuards.get(listView))) {
            sListGuards.put(listView, Boolean.TRUE);
            listView.setOnHierarchyChangeListener(new ViewGroup.OnHierarchyChangeListener() {
                @Override
                public void onChildViewAdded(View parent, View child) {
                    ThemeConfig latest = ThemeState.active;
                    if (latest != null && latest.enabled) {
                        child.post(() -> {
                            styleMessageRow(child, latest);
                        });
                    }
                }

                @Override
                public void onChildViewRemoved(View parent, View child) {
                }
            });
        }

        int count = listView.getChildCount();
        for (int i = 0; i < count; i++) {
            View row = listView.getChildAt(i);
            row.post(() -> styleMessageRow(row, cfg));
        }
    }

    @SuppressWarnings("deprecation")
    private static void styleMessageRow(View row, ThemeConfig cfg) {
        if (row == null) {
            return;
        }

        int rowWidth = row.getWidth();
        if (rowWidth <= 0) {
            return;
        }

        View mainLayout = (sIdMainLayout != 0) ? row.findViewById(sIdMainLayout) : null;
        View statusView = (sIdStatus != 0) ? row.findViewById(sIdStatus) : null;

        int direction = 0; // 1 = outgoing, -1 = incoming, 0 = neutral/divider
        if (statusView != null && statusView.getVisibility() == View.VISIBLE) {
            direction = 1;
        } else if (mainLayout != null && mainLayout.getWidth() > 0 && mainLayout.getWidth() < (rowWidth * 0.92f)) {
            int leftMargin = mainLayout.getLeft();
            int rightMargin = rowWidth - mainLayout.getRight();
            if (rightMargin + 16 < leftMargin) {
                direction = 1;
            } else if (leftMargin + 16 < rightMargin) {
                direction = -1;
            }
        }

        int bubbleColor = 0;
        if (direction > 0) {
            bubbleColor = cfg.outgoingBubbleColor;
        } else if (direction < 0) {
            bubbleColor = cfg.incomingBubbleColor;
        }

        if (bubbleColor != 0) {
            View bubbleTarget = mainLayout != null ? mainLayout : row;
            Drawable bg = bubbleTarget.getBackground();
            if (bg == null && bubbleTarget != row) {
                bg = row.getBackground();
            }
            if (bg != null) {
                bg.mutate().setColorFilter(bubbleColor, PorterDuff.Mode.SRC_ATOP);
            }
        } else if (mainLayout != null && mainLayout.getBackground() != null) {
            mainLayout.getBackground().clearColorFilter();
        }

        if (row instanceof ViewGroup && (cfg.customTypeface != null || cfg.textScalePct != 100 || cfg.primaryTextColor != 0)) {
            styleRowTextViews((ViewGroup) row, cfg);
        }
    }

    private static void styleRowTextViews(ViewGroup group, ThemeConfig cfg) {
        int count = group.getChildCount();
        for (int i = 0; i < count; i++) {
            View child = group.getChildAt(i);
            if (child instanceof TextView) {
                styleTextView((TextView) child, cfg, true);
            } else if (child instanceof ViewGroup) {
                styleRowTextViews((ViewGroup) child, cfg);
            }
        }
    }

    private static void styleTextView(TextView tv, ThemeConfig cfg, boolean insideMessageRow) {
        Integer sig = sTextStyledViews.get(tv);
        boolean alreadyStyled = sig != null && sig.intValue() == cfg.signature;
        if (!alreadyStyled) {
            if (cfg.customTypeface != null) {
                int style = tv.getTypeface() != null ? tv.getTypeface().getStyle() : Typeface.NORMAL;
                tv.setTypeface(cfg.customTypeface, style);
            }
            if (cfg.textScalePct != 100) {
                float currentPx = tv.getTextSize();
                tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, currentPx * (cfg.textScalePct / 100f));
            }
            sTextStyledViews.put(tv, cfg.signature);
        }
        if (insideMessageRow && cfg.primaryTextColor != 0) {
            tv.setTextColor(cfg.primaryTextColor);
        }
    }
}
