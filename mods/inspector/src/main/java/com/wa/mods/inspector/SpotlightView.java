package com.wa.mods.inspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.view.View;

/** Dims the screen to 50% except the element, outlined 2px in the accent 2px outside it. */
final class SpotlightView extends View {
    private final Paint dim = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint clear = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fillRing = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF hole = new RectF();
    private final RectF outline = new RectF();
    private final RectF ring = new RectF();

    SpotlightView(Context c) {
        super(c);
        setLayerType(LAYER_TYPE_HARDWARE, null);
        dim.setColor(0x80000000);
        clear.setColor(Color.TRANSPARENT);
        clear.setXfermode(new android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.CLEAR));
        border.setStyle(Paint.Style.STROKE);
        border.setStrokeWidth(Ui.mf(c, 2));
        border.setColor(Ui.SEL);
        fillRing.setStyle(Paint.Style.STROKE);
        fillRing.setStrokeWidth(Ui.mf(c, 2));
        fillRing.setColor(Ui.SEL_FILL);
    }

    void setHole(Rect r) {
        float off = Ui.mf(getContext(), 2), w = Ui.mf(getContext(), 2);
        outline.set(r.left - off - w / 2, r.top - off - w / 2, r.right + off + w / 2, r.bottom + off + w / 2);
        hole.set(r.left - off - w, r.top - off - w, r.right + off + w, r.bottom + off + w);
        ring.set(hole);
        ring.inset(-w / 2, -w / 2);
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float rad = Ui.mf(getContext(), 2);
        canvas.drawRect(0, 0, getWidth(), getHeight(), dim);
        canvas.drawRoundRect(hole, rad, rad, clear);
        canvas.drawRoundRect(ring, rad, rad, fillRing);
        canvas.drawRoundRect(outline, rad, rad, border);
    }
}
