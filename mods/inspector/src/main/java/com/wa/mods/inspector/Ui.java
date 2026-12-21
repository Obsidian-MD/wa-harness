package com.wa.mods.inspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Palette and builders for the inspector overlays. Sizes are design pixels scaled by {@link #SCALE},
 * calibrated so the overlays stay in proportion with WhatsApp's own toolbar and avatars.
 */
final class Ui {
    static final int BG = 0xFF0B141A;
    static final int SURFACE = 0xFF111B21;
    static final int SHEET = 0xFF121B22;
    static final int RAISED = 0xFF1F2C34;
    static final int LINE = 0xFF222D34;
    static final int BORDER = 0xFF33424B;
    static final int TEXT = 0xFFE9EDEF;
    static final int MUTED = 0xFF8696A0;
    static final int GREEN = 0xFF21C063;
    static final int SEL = 0xFF53BDEB;
    static final int SEL_FILL = 0x2453BDEB;
    static final int SEL_INK = 0xFF06222E;
    static final int ON_FILL = 0xFF103529;
    static final int ON_TEXT = 0xFFD9FDD3;
    static final int ID_BLUE = 0xFF9BD8F5;
    static final int DANGER = 0xFFF15C6D;

    static final Typeface REGULAR = Typeface.create("sans-serif", Typeface.NORMAL);
    static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    static final Typeface MONO = Typeface.MONOSPACE;

    static final float SCALE = 1.2f;

    private Ui() {}

    /** Device pixels for a length in design pixels. */
    static int m(Context c, float mockPx) {
        return Math.round(mf(c, mockPx));
    }

    static float mf(Context c, float mockPx) {
        // WhatsApp's 36px avatar and 44px toolbar measure ~1.2x that in dp, so 1.2 keeps the overlays in proportion.
        DisplayMetrics dm = c.getResources().getDisplayMetrics();
        return mockPx * SCALE * dm.density;
    }

    static TextView text(Context c, CharSequence s, int color, float mockPx) {
        TextView tv = new TextView(c);
        tv.setText(s);
        tv.setTextColor(color);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_PX, mf(c, mockPx));
        tv.setTypeface(REGULAR);
        tv.setIncludeFontPadding(false);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        return tv;
    }

    static TextView medium(Context c, CharSequence s, int color, float mockPx) {
        TextView tv = text(c, s, color, mockPx);
        tv.setTypeface(MEDIUM);
        return tv;
    }

    static TextView mono(Context c, CharSequence s, int color, float mockPx) {
        TextView tv = text(c, s, color, mockPx);
        tv.setTypeface(MONO);
        return tv;
    }

    static GradientDrawable round(int color, float radiusMock, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(mf(c, radiusMock));
        return d;
    }

    static GradientDrawable roundStroke(int fill, int stroke, float radiusMock, Context c) {
        GradientDrawable d = round(fill, radiusMock, c);
        d.setStroke(Math.max(1, m(c, 1)), stroke);
        return d;
    }

    static GradientDrawable topRound(int color, float radiusMock, Context c) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        float r = mf(c, radiusMock);
        d.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        return d;
    }

    static GradientDrawable oval(int fill) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fill);
        return d;
    }

    /** A horizontal row, vertically centered, with the given padding in design pixels. */
    static LinearLayout row(Context c, float padV, float padH) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(LinearLayout.HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(m(c, padH), m(c, padV), m(c, padH), m(c, padV));
        return r;
    }

    static LinearLayout column(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    /** Adds a child after a CSS-style flex gap, in design pixels. */
    static void add(LinearLayout parent, View child, float gapMock) {
        LinearLayout.LayoutParams lp = child.getLayoutParams() instanceof LinearLayout.LayoutParams
                ? (LinearLayout.LayoutParams) child.getLayoutParams()
                : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (parent.getChildCount() > 0) {
            if (parent.getOrientation() == LinearLayout.HORIZONTAL) lp.leftMargin = m(parent.getContext(), gapMock);
            else lp.topMargin = m(parent.getContext(), gapMock);
        }
        parent.addView(child, lp);
    }

    static View icon(Context c, String name, float sizeMock, int color) {
        android.widget.ImageView iv = new android.widget.ImageView(c);
        iv.setImageDrawable(Icons.drawable(name, color));
        int s = m(c, sizeMock);
        iv.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return iv;
    }

    static View spacer(Context c) {
        View v = new View(c);
        v.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        return v;
    }

    static LinearLayout.LayoutParams fill(float weight) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, weight);
    }

    /** A round swatch with a light ring, over a checkerboard so transparency shows. */
    static View swatch(Context c, int color, float sizeMock) {
        View v = new View(c);
        v.setBackground(new SwatchDrawable(c, color));
        int s = m(c, sizeMock);
        v.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        return v;
    }

    /** Primary and ghost buttons. */
    static TextView button(Context c, CharSequence s, boolean primary, int ghostColor) {
        TextView tv = medium(c, s, primary ? BG : ghostColor, 12);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(m(c, 14), m(c, 8), m(c, 14), m(c, 8));
        if (primary) tv.setBackground(round(GREEN, 18, c));
        return tv;
    }

    /** A small mono segmented control. */
    static LinearLayout mseg(Context c, String[] opts, String on, java.util.function.Consumer<String> pick) {
        LinearLayout seg = new LinearLayout(c);
        seg.setBackground(roundStroke(0, BORDER, 12, c));
        seg.setClipToOutline(true);
        for (String o : opts) {
            boolean sel = o.equals(on);
            TextView t = mono(c, o, sel ? ON_TEXT : MUTED, 9);
            t.setPadding(m(c, 6), m(c, 4), m(c, 6), m(c, 4));
            if (sel) t.setBackgroundColor(ON_FILL);
            t.setOnClickListener(v -> pick.accept(o));
            seg.addView(t);
        }
        return seg;
    }

    /** #RRGGBB when opaque, #AARRGGBB otherwise. */
    static String hex(int c) {
        if (Color.alpha(c) == 255) return String.format(java.util.Locale.US, "#%06X", c & 0xFFFFFF);
        return String.format(java.util.Locale.US, "#%08X", c);
    }

    /** 8px checkerboard of #fff and #c8c8c8, clipped to a rounded rect. */
    static final class CheckerDrawable extends Drawable {
        private final Paint light = new Paint(), dark = new Paint();
        private final float cell, radius;
        private final Path clip = new Path();

        CheckerDrawable(Context c, float radiusMock) {
            light.setColor(Color.WHITE);
            dark.setColor(0xFFC8C8C8);
            cell = mf(c, 4);
            radius = mf(c, radiusMock);
        }

        @Override
        protected void onBoundsChange(Rect b) {
            clip.reset();
            clip.addRoundRect(new RectF(b), radius, radius, Path.Direction.CW);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            canvas.save();
            canvas.clipPath(clip);
            drawChecker(canvas, b, cell, light, dark);
            canvas.restore();
        }

        @Override public void setAlpha(int alpha) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static void drawChecker(Canvas canvas, Rect b, float cell, Paint light, Paint dark) {
        canvas.drawRect(b, light);
        int cols = (int) Math.ceil(b.width() / cell), rows = (int) Math.ceil(b.height() / cell);
        for (int y = 0; y < rows; y++) {
            for (int x = 0; x < cols; x++) {
                if (((x + y) & 1) == 1) {
                    canvas.drawRect(b.left + x * cell, b.top + y * cell,
                            b.left + (x + 1) * cell, b.top + (y + 1) * cell, dark);
                }
            }
        }
    }

    /**
     * A circle filled with a color over a checkerboard, with the swatch ring. When selected it draws the
     * selection outline (2px, offset 2px) outside its bounds, so the parent must not clip children.
     */
    static final class SwatchDrawable extends Drawable {
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint light = new Paint(), dark = new Paint();
        private final float cell, gap;
        private final int alpha;
        boolean selected;

        SwatchDrawable(Context c, int color) {
            cell = mf(c, 4);
            gap = mf(c, 2);
            alpha = Color.alpha(color);
            fill.setColor(color);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(mf(c, 1));
            ring.setColor(0x59E9EDEF);
            outline.setStyle(Paint.Style.STROKE);
            outline.setStrokeWidth(mf(c, 2));
            outline.setColor(TEXT);
            light.setColor(Color.WHITE);
            dark.setColor(0xFFC8C8C8);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float cx = b.exactCenterX(), cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) / 2f;
            if (alpha < 255) {
                Path p = new Path();
                p.addCircle(cx, cy, r, Path.Direction.CW);
                canvas.save();
                canvas.clipPath(p);
                drawChecker(canvas, b, cell, light, dark);
                canvas.restore();
            }
            canvas.drawCircle(cx, cy, r, fill);
            canvas.drawCircle(cx, cy, r - ring.getStrokeWidth() / 2f, ring);
            if (selected) canvas.drawCircle(cx, cy, r + gap + outline.getStrokeWidth() / 2f, outline);
        }

        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
