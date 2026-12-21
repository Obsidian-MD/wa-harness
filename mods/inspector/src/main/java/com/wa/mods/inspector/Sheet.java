package com.wa.mods.inspector;

import android.app.Activity;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Supplier;

/**
 * Bottom sheet with a drag handle (32x4, #3B4A54), above the navigation bar. As in a Material 3
 * bottom sheet, the handle follows the finger and settles on the nearest height — collapsed (a 34px
 * strip showing {@code peekText}), half (54%) or full (86%) — or the next one in the fling direction.
 * A tap on the handle toggles half ↔ full; dragging below the strip (or a downward fling from it) closes.
 */
final class Sheet {
    static final float HALF = 0.54f, FULL = 0.86f;

    final Activity activity;
    final ViewGroup root;
    final LinearLayout outer;
    final LinearLayout body;
    private final LinearLayout peek;
    private final TextView peekLabel;
    private final Supplier<String> peekText;

    Sheet(Activity activity, String tag, String peekIcon, Supplier<String> peekText) {
        this.activity = activity;
        this.root = InspectorOverlay.decor(activity);
        this.peekText = peekText;
        Activity c = activity;

        outer = Ui.column(c);
        outer.setTag(Views.OVERLAY_TAG + ":" + tag);
        outer.setElevation(50f);
        outer.setBackground(Ui.topRound(Ui.SHEET, 16, c));
        outer.setClipToOutline(true);
        outer.setClickable(true);

        // the strip is taller than the handle for the finger; the visible handle keeps 8 / 4 / 6 spacing
        FrameLayout strip = new FrameLayout(c);
        strip.setContentDescription("Arraste para redimensionar");
        View handle = new View(c);
        handle.setBackground(Ui.round(0xFF3B4A54, 2, c));
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(Ui.m(c, 32), Ui.m(c, 4), Gravity.CENTER_HORIZONTAL | Gravity.TOP);
        hlp.topMargin = Ui.m(c, 8);
        strip.addView(handle, hlp);
        outer.addView(strip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.m(c, 18)));

        peek = Ui.row(c, 0, 0);
        peek.setGravity(Gravity.CENTER);
        peek.setVisibility(View.GONE);
        Ui.add(peek, Ui.icon(c, peekIcon, 14, Ui.MUTED), 0);
        peekLabel = Ui.text(c, "", Ui.MUTED, 11);
        Ui.add(peek, peekLabel, 8);
        outer.addView(peek, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.m(c, 34)));

        body = Ui.column(c);
        outer.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        strip.setOnTouchListener(new Drag());
        peek.setOnTouchListener(new Drag());
    }

    void show(float startFrac) {
        if (root == null) return;
        InspectorOverlay.removeOverlays(root);
        InspectorOverlay.showBubble(root, false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, startFrac >= FULL ? full() : half(), Gravity.BOTTOM);
        lp.bottomMargin = InspectorOverlay.bottomInset(root);
        root.addView(outer, lp);
    }

    void close() {
        if (root == null) return;
        root.removeView(outer);
        InspectorOverlay.showBubble(root, true);
    }

    /** Dragged below the collapsed strip, or flung down from it: slides out and gives the bubble back. */
    private void dismiss() {
        outer.animate().translationY(outer.getHeight()).setDuration(160).withEndAction(this::close).start();
    }

    private int collapsed() {
        return Ui.m(activity, 18 + 34);
    }

    private int half() {
        return Math.round(root.getHeight() * HALF);
    }

    private int full() {
        int available = root.getHeight() - InspectorOverlay.topInset(root) - InspectorOverlay.bottomInset(root);
        return Math.min(available, Math.round(root.getHeight() * FULL));
    }

    private void setHeight(int h) {
        h = Math.max(collapsed(), Math.min(full(), h));
        boolean min = h <= collapsed() + Ui.m(activity, 8);
        body.setVisibility(min ? View.GONE : View.VISIBLE);
        peek.setVisibility(min ? View.VISIBLE : View.GONE);
        if (min) peekLabel.setText(peekText.get());
        ViewGroup.LayoutParams lp = outer.getLayoutParams();
        lp.height = h;
        outer.setLayoutParams(lp);
    }

    private void settle(int target) {
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(outer.getLayoutParams().height, target);
        va.setDuration(180);
        va.setInterpolator(new android.view.animation.DecelerateInterpolator());
        va.addUpdateListener(a -> setHeight((Integer) a.getAnimatedValue()));
        va.start();
    }

    private final class Drag implements View.OnTouchListener {
        private float downY;
        private int startH;
        private boolean dragging;
        private VelocityTracker vt;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            int slop = Ui.m(activity, 4);
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downY = ev.getRawY();
                    startH = outer.getLayoutParams().height;
                    dragging = false;
                    vt = VelocityTracker.obtain();
                    vt.addMovement(ev);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    vt.addMovement(ev);
                    if (dragging || Math.abs(ev.getRawY() - downY) > slop) {
                        dragging = true;
                        int raw = Math.round(startH - (ev.getRawY() - downY));
                        outer.setTranslationY(Math.max(0, collapsed() - raw));
                        setHeight(raw);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    vt.addMovement(ev);
                    vt.computeCurrentVelocity(1000);
                    float vy = vt.getYVelocity();
                    vt.recycle();
                    int h = outer.getLayoutParams().height;
                    if (!dragging) {
                        if (ev.getActionMasked() == MotionEvent.ACTION_UP) settle(h >= full() - slop ? half() : (v == peek ? half() : full()));
                        return true;
                    }
                    float below = outer.getTranslationY();
                    boolean flingDown = vy > Ui.mf(activity, 600) && startH <= collapsed() + slop;
                    if (below > collapsed() / 2f || (below > 0 && flingDown) || (h <= collapsed() && flingDown)) {
                        dismiss();
                        return true;
                    }
                    if (below > 0) outer.animate().translationY(0).setDuration(180).start();
                    settle(target(h, vy));
                    return true;
                }
                default:
                    return false;
            }
        }

        /** The next stop in a fling's direction, otherwise the nearest one. */
        private int target(int h, float vy) {
            int[] stops = {collapsed(), half(), full()};
            if (Math.abs(vy) > Ui.mf(activity, 600)) {
                if (vy < 0) { for (int st : stops) if (st > h) return st; return stops[2]; }
                for (int i = stops.length - 1; i >= 0; i--) if (stops[i] < h) return stops[i];
                return stops[0];
            }
            int best = stops[0];
            for (int st : stops) if (Math.abs(st - h) < Math.abs(best - h)) best = st;
            return best;
        }
    }
}
