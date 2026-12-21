package com.wa.harness.settings;

import android.content.Context;
import android.content.res.AssetManager;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.wa.harness.WaRuntime;

import java.lang.reflect.Method;

/**
 * Android-settings style list pieces: scope headers, dividers and rows with an icon column,
 * one label and a single trailing element (chevron, switch, value or swatch) at a fixed end margin.
 */
public final class WaSettingsUi {
    public interface ToggleListener {
        void onChanged(boolean checked);
    }

    public static final class Palette {
        final int text;
        final int muted;
        final int on;
        final int danger;
        final int divider;
        final int pressed;
        final boolean dark;

        Palette(int sample) {
            dark = luminance(sample) > 0.5;
            text = dark ? 0xFFE9EDEF : 0xFF111B21;
            muted = dark ? 0xFF8696A0 : 0xFF667781;
            on = dark ? 0xFF21C063 : 0xFF1DAA61;
            danger = dark ? 0xFFF15C6D : 0xFFD32F2F;
            divider = (text & 0x00FFFFFF) | 0x1F000000;
            pressed = (text & 0x00FFFFFF) | 0x1F000000;
        }

        public static Palette from(int textColor) {
            return new Palette(textColor);
        }

        private static double luminance(int c) {
            return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
        }
    }

    final Context ctx;
    final Palette p;

    public WaSettingsUi(Context ctx, Palette palette) {
        this.ctx = ctx;
        this.p = palette;
    }

    public int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }

    public LinearLayout column() {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(0, 0, 0, dp(16));
        return col;
    }

    public TextView scope(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(p.muted);
        tv.setTextSize(14f);
        tv.setPadding(dp(72), dp(20), dp(24), dp(6));
        return tv;
    }

    public View divider() {
        View v = new View(ctx);
        v.setBackgroundColor(p.divider);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(8);
        v.setLayoutParams(lp);
        return v;
    }

    public TextView note(String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(p.muted);
        tv.setTextSize(14f);
        tv.setPadding(dp(72), dp(12), dp(24), dp(12));
        return tv;
    }

    public Row row(String icon, CharSequence label) {
        return new Row(icon, label);
    }

    private static Resources ownRes;

    /** The process Resources carry WhatsApp's APK on top (ids clash at 0x7f), so icons come from a private AssetManager. */
    public Drawable icon(String name) {
        return drawable("ic_hs_" + name);
    }

    /** The harness's own Resources, whose ids match com.wa.harness.R. */
    public static synchronized Resources ownResources(Context ctx) throws Exception {
        if (ownRes == null) {
            Context host = WaRuntime.get().getHostContext();
            if (host == null) host = ctx;
            AssetManager am = AssetManager.class.getDeclaredConstructor().newInstance();
            Method add = AssetManager.class.getDeclaredMethod("addAssetPath", String.class);
            add.setAccessible(true);
            add.invoke(am, host.getPackageCodePath());
            Resources base = ctx.getResources();
            ownRes = new Resources(am, base.getDisplayMetrics(), base.getConfiguration());
        }
        return ownRes;
    }

    public Drawable drawable(String resName) {
        try {
            int id = com.wa.harness.R.drawable.class.getField(resName).getInt(null);
            return ownResources(ctx).getDrawable(id, null).mutate();
        } catch (Exception e) {
            android.util.Log.w("WaSettingsUi", "drawable " + resName, e);
            return new ColorDrawable(Color.TRANSPARENT);
        }
    }

    public final class Row {
        public final LinearLayout view;
        private final ImageView iconView;
        private final TextView labelView;
        private final FrameLayout end;
        private boolean danger;
        private boolean picture;

        Row(String icon, CharSequence label) {
            view = new LinearLayout(ctx);
            view.setOrientation(LinearLayout.HORIZONTAL);
            view.setGravity(Gravity.CENTER_VERTICAL);
            view.setMinimumHeight(dp(56));
            view.setPadding(dp(16), 0, dp(24), 0);
            view.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            iconView = new ImageView(ctx);
            iconView.setImageDrawable(icon(icon));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(24), dp(24));
            ilp.rightMargin = dp(32);
            view.addView(iconView, ilp);

            labelView = new TextView(ctx);
            labelView.setText(label);
            labelView.setTextSize(16f);
            labelView.setTextColor(p.text);
            labelView.setPadding(0, dp(14), dp(12), dp(14));
            view.addView(labelView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

            end = new FrameLayout(ctx);
            end.setMinimumWidth(dp(24));
            view.addView(end, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            state(false);
        }

        public Row state(boolean on) {
            if (picture) return this;
            iconView.setImageTintList(ColorStateList.valueOf(danger ? p.danger : on ? p.on : p.muted));
            return this;
        }

        /** A full-color picture (launcher icon) in place of the tinted symbol. */
        public Row picture(Drawable d) {
            iconView.setImageTintList(null);
            iconView.setImageDrawable(d);
            iconView.setClipToOutline(true);
            iconView.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override
                public void getOutline(View v, android.graphics.Outline o) {
                    o.setOval(0, 0, v.getWidth(), v.getHeight());
                }
            });
            picture = true;
            return this;
        }

        public Row danger() {
            danger = true;
            labelView.setTextColor(p.danger);
            return state(false);
        }

        public Row mono() {
            labelView.setTypeface(Typeface.MONOSPACE);
            labelView.setTextSize(14f);
            labelView.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            labelView.setSingleLine(true);
            return this;
        }

        /** Trailing chevron; a value set before it stays to its left. */
        public Row chevron() {
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(icon("chevron"));
            iv.setImageTintList(ColorStateList.valueOf(p.muted));
            View value = end.getChildCount() > 0 && end.getChildAt(0) instanceof TextView ? end.getChildAt(0) : null;
            end.removeAllViews();
            if (value == null) {
                end.addView(iv, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.END | Gravity.CENTER_VERTICAL));
                return this;
            }
            LinearLayout pair = new LinearLayout(ctx);
            pair.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            vlp.rightMargin = dp(8);
            pair.addView(value, vlp);
            pair.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
            end.addView(pair, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
            return this;
        }

        public Row value(CharSequence text) {
            TextView tv = new TextView(ctx);
            tv.setText(text);
            tv.setTextSize(14f);
            tv.setTextColor(p.muted);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            tv.setMaxWidth(dp(180));
            tv.setFontFeatureSettings("tnum");
            end.removeAllViews();
            end.addView(tv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END | Gravity.CENTER_VERTICAL));
            return this;
        }

        public Row swatch(int color) {
            View v = new View(ctx);
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(color);
            d.setStroke(dp(1), p.muted);
            v.setBackground(d);
            end.removeAllViews();
            end.addView(v, new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.END | Gravity.CENTER_VERTICAL));
            return this;
        }

        public Row toggle(boolean checked, ToggleListener listener) {
            Toggle t = new Toggle(checked);
            end.removeAllViews();
            end.addView(t, new FrameLayout.LayoutParams(dp(52), dp(32), Gravity.END | Gravity.CENTER_VERTICAL));
            state(checked);
            clickable(() -> {
                t.setChecked(!t.checked);
                state(t.checked);
                listener.onChanged(t.checked);
            });
            return this;
        }

        public Row onClick(Runnable action) {
            return clickable(action);
        }

        private Row clickable(Runnable action) {
            view.setBackground(new RippleDrawable(ColorStateList.valueOf(p.pressed), null, new ColorDrawable(Color.WHITE)));
            view.setOnClickListener(v -> action.run());
            return this;
        }

        public Row addTo(ViewGroup parent) {
            parent.addView(view);
            return this;
        }
    }

    /** Material 3 switch: outlined track with a small thumb when off, filled track when on. */
    public final class Toggle extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        boolean checked;

        Toggle(boolean checked) {
            super(ctx);
            this.checked = checked;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setChecked(boolean on) {
            checked = on;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), stroke = dp(2), r = h / 2f;
            rect.set(stroke / 2f, stroke / 2f, w - stroke / 2f, h - stroke / 2f);
            if (checked) {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(p.on);
                canvas.drawRoundRect(rect, r, r, paint);
                paint.setColor(p.dark ? 0xFF0B141A : Color.WHITE);
                canvas.drawCircle(w - r, r, dp(12), paint);
            } else {
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(stroke);
                paint.setColor(p.muted);
                canvas.drawRoundRect(rect, r, r, paint);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawCircle(r, r, dp(8), paint);
            }
        }
    }
}
