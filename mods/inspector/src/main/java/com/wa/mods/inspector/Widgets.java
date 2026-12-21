package com.wa.mods.inspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.InsetDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;

import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Custom-drawn controls: switch, gradient tracks, saturation/value square, swatch stacks. */
final class Widgets {
    private Widgets() {}

    /** 34x20 switch; on = green with a dark knob on the right, off = muted outline. */
    static final class Toggle extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean on;

        Toggle(Context c, boolean on, Consumer<Boolean> onChange) {
            super(c);
            this.on = on;
            setLayoutParams(new LinearLayout.LayoutParams(Ui.m(c, 34), Ui.m(c, 20)));
            setContentDescription("Usar regra");
            setOnClickListener(v -> {
                this.on = !this.on;
                invalidate();
                onChange.accept(this.on);
            });
        }

        @Override
        protected void onDraw(Canvas canvas) {
            Context c = getContext();
            float w = getWidth(), h = getHeight(), r = h / 2f;
            if (on) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(Ui.GREEN);
                canvas.drawRoundRect(0, 0, w, h, r, r, p);
                p.setColor(Ui.BG);
                float kr = Ui.mf(c, 7);
                canvas.drawCircle(w - Ui.mf(c, 3) - kr, h / 2f, kr, p);
            } else {
                float sw = Ui.mf(c, 2);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(sw);
                p.setColor(Ui.MUTED);
                canvas.drawRoundRect(sw / 2, sw / 2, w - sw / 2, h - sw / 2, r, r, p);
                p.setStyle(Paint.Style.FILL);
                float kr = Ui.mf(c, 5);
                canvas.drawCircle(sw + Ui.mf(c, 3) + kr, h / 2f, kr, p);
            }
        }
    }

    /** 16px thumb, 2px white border, 1px dark ring, filled with the given color. */
    static void drawThumb(Canvas canvas, Context c, float cx, float cy, int fill) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        float r = Ui.mf(c, 8);
        p.setColor(0x80000000);
        canvas.drawCircle(cx, cy, r + Ui.mf(c, 1), p);
        p.setColor(Color.WHITE);
        canvas.drawCircle(cx, cy, r, p);
        p.setColor(fill | 0xFF000000);
        canvas.drawCircle(cx, cy, r - Ui.mf(c, 2), p);
    }

    /** A 14px rounded gradient track with a draggable thumb; optional checkerboard under it. */
    static final class Track extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint light = new Paint(), dark = new Paint();
        private final boolean checker;
        private final Consumer<Float> onDrag;
        int[] colors = {Color.BLACK, Color.WHITE};
        float frac;
        int thumb = Color.WHITE;

        Track(Context c, boolean checker, Consumer<Float> onDrag) {
            super(c);
            this.checker = checker;
            this.onDrag = onDrag;
            light.setColor(Color.WHITE);
            dark.setColor(0xFFC8C8C8);
            setLayoutParams(new LinearLayout.LayoutParams(0, Ui.m(c, 14), 1f));
        }

        void set(int[] colors, float frac, int thumb) {
            this.colors = colors;
            this.frac = frac;
            this.thumb = thumb;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), r = h / 2f;
            RectF box = new RectF(0, 0, w, h);
            if (checker) {
                Path clip = new Path();
                clip.addRoundRect(box, r, r, Path.Direction.CW);
                canvas.save();
                canvas.clipPath(clip);
                Ui.drawChecker(canvas, new Rect(0, 0, (int) w, (int) h), Ui.mf(getContext(), 4), light, dark);
                canvas.restore();
            }
            p.setShader(new LinearGradient(0, 0, w, 0, colors, null, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(box, r, r, p);
            p.setShader(null);
            drawThumb(canvas, getContext(), frac * w, h / 2f, thumb);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            onDrag.accept(ColorMath.clampf(ev.getX() / Math.max(1, getWidth()), 0, 1));
            return true;
        }
    }

    /** Saturation (x) / value (y) square for a hue, radius 10, with the thumb. */
    static final class SvSquare extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final BiConsumer<Float, Float> onDrag;
        float hue, s, v;
        int thumb = Color.WHITE;

        SvSquare(Context c, BiConsumer<Float, Float> onDrag) {
            super(c);
            this.onDrag = onDrag;
        }

        void set(float hue, float s, float v, int thumb) {
            this.hue = hue;
            this.s = s;
            this.v = v;
            this.thumb = thumb;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), r = Ui.mf(getContext(), 10);
            RectF box = new RectF(0, 0, w, h);
            p.setShader(new LinearGradient(0, 0, w, 0, Color.WHITE, Color.HSVToColor(new float[]{hue, 1, 1}), Shader.TileMode.CLAMP));
            canvas.drawRoundRect(box, r, r, p);
            p.setShader(new LinearGradient(0, h, 0, 0, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRoundRect(box, r, r, p);
            p.setShader(null);
            drawThumb(canvas, getContext(), s * w, (1 - v) * h, thumb);
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            onDrag.accept(ColorMath.clampf(ev.getX() / Math.max(1, getWidth()), 0, 1),
                    ColorMath.clampf(ev.getY() / Math.max(1, getHeight()), 0, 1));
            return true;
        }
    }

    /** Overlapping 16px swatches, each with a 2px ring of the background. */
    static LinearLayout swatchStack(Context c, List<Integer> colors) {
        return swatchStack(c, colors, Ui.BG);
    }

    static LinearLayout swatchStack(Context c, List<Integer> colors, int ringColor) {
        LinearLayout row = new LinearLayout(c);
        int ring = Ui.m(c, 2), size = Ui.m(c, 16) + 2 * ring;
        for (int i = 0; i < colors.size() && i < 3; i++) {
            View v = new View(c);
            InsetDrawable inner = new InsetDrawable(new Ui.SwatchDrawable(c, colors.get(i)), ring);
            v.setBackground(new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                    Ui.oval(ringColor), inner}));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
            if (i > 0) lp.leftMargin = -Ui.m(c, 6) - ring;
            row.addView(v, lp);
        }
        return row;
    }

    /** The little triangle under (or over) the selection tag. */
    static final class TagArrow extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final boolean up;

        TagArrow(Context c, boolean up) {
            super(c);
            this.up = up;
            p.setColor(Ui.SEL);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            Path t = new Path();
            if (up) { t.moveTo(0, h); t.lineTo(w / 2f, 0); t.lineTo(w, h); }
            else { t.moveTo(0, 0); t.lineTo(w / 2f, h); t.lineTo(w, 0); }
            t.close();
            canvas.drawPath(t, p);
        }
    }
}
