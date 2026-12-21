package com.wa.mods.inspector;

import android.app.Activity;
import android.graphics.Rect;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;

/**
 * Selection: the dimmed screen with the element lit and tagged, and the dock with Parent / Child /
 * Sibling / Edit. Back + title + path are the first row of whichever panel is open (dock, Edit, Cor).
 * Edit and Cor reuse the same layer: they swap the header text and the bottom panel while the
 * spotlight stays.
 */
final class Selection {
    private static final String TAG = Views.OVERLAY_TAG + ":sel";
    static WeakReference<View> lastSelected = new WeakReference<>(null);

    final Activity activity;
    final ViewGroup root;
    /** Reopens the sheet the selection came from (Inspetor or Regras); null when it came from Tocar. */
    private final Runnable origin;
    View target;
    private final FrameLayout layer;
    private final SpotlightView spot;
    private CharSequence barTitle, barPath;
    private boolean barMono;
    private Runnable barBack;
    private View dockView;
    private View tagBox;
    private View bottom;

    static Selection show(Activity activity, View target, Runnable origin) {
        ViewGroup root = InspectorOverlay.decor(activity);
        if (root == null || target == null) return null;
        if (!onScreen(root, target)) {
            // a recycled or scrolled-away copy: select the copy of the same element that is on screen
            target = InspectorOverlay.findVisible(root, Views.resEntryName(target), target.getClass().getSimpleName());
            if (target == null) {
                android.widget.Toast.makeText(activity, "Elemento não está visível na tela", android.widget.Toast.LENGTH_SHORT).show();
                return null;
            }
        }
        Selection s = new Selection(activity, root, target, origin);
        s.showDock();
        return s;
    }

    private Selection(Activity activity, ViewGroup root, View target, Runnable origin) {
        this.activity = activity;
        this.root = root;
        this.origin = origin;
        InspectorOverlay.removeOverlays(root);
        InspectorOverlay.showBubble(root, false);
        layer = new FrameLayout(activity);
        layer.setTag(TAG);
        layer.setElevation(46f);
        layer.setClipChildren(false);
        spot = new SpotlightView(activity);
        // outside the open panel = that panel's back (Cor cancels, Edit restores, dock closes)
        spot.setOnClickListener(v -> { if (barBack != null) barBack.run(); else back(); });
        layer.addView(spot, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(layer, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setTarget(target);
    }

    private void setTarget(View t) {
        target = t;
        lastSelected = new WeakReference<>(t);
        Rect r = InspectorOverlay.rectInRoot(root, t);
        spot.setHole(r);
        if (tagBox != null) layer.removeView(tagBox);
        tagBox = buildTag(r);
    }

    // --- tag: "Class · WxH" pinned above the element (below when there is no room) ---

    private View buildTag(Rect r) {
        float dens = activity.getResources().getDisplayMetrics().density;
        String txt = target.getClass().getSimpleName() + " · " + Math.round(target.getWidth() / dens) + "×"
                + Math.round(target.getHeight() / dens);
        int barBottom = InspectorOverlay.topInset(root);
        TextView label = Ui.mono(activity, txt, Ui.SEL_INK, 9);
        label.setPadding(Ui.m(activity, 6), Ui.m(activity, 2), Ui.m(activity, 6), Ui.m(activity, 2));
        label.setBackground(Ui.round(Ui.SEL, 4, activity));
        label.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int lh = label.getMeasuredHeight(), gap = Ui.m(activity, 7), ah = Ui.m(activity, 4);
        boolean below = r.top - gap - lh < barBottom + Ui.m(activity, 4);

        LinearLayout box = Ui.column(activity);
        View arrow = new Widgets.TagArrow(activity, below);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(Ui.m(activity, 8), ah);
        alp.leftMargin = Ui.m(activity, 10);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (below) { box.addView(arrow, alp); box.addView(label, llp); }
        else { box.addView(label, llp); box.addView(arrow, alp); }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        int x = Math.max(0, Math.min(r.left - Ui.m(activity, 4), root.getWidth() - label.getMeasuredWidth()));
        lp.leftMargin = x;
        lp.topMargin = below ? r.bottom + gap - ah : r.top - gap - lh;
        lp.topMargin = Math.max(barBottom, Math.min(lp.topMargin, root.getHeight() - lh - ah - InspectorOverlay.bottomInset(root)));
        layer.addView(box, 1, lp);
        return box;
    }

    // --- header row ---

    static View fbar(Activity a, CharSequence title, boolean monoTitle, CharSequence path, Runnable onBack) {
        LinearLayout bar = Ui.row(a, 0, 10);
        bar.setBackground(Ui.roundStroke(0xF7111B21, Ui.BORDER, 10, a));
        bar.setElevation(Ui.mf(a, 3));
        bar.setContentDescription("Voltar");
        Ui.add(bar, Ui.icon(a, "back", 18, Ui.TEXT), 0);
        LinearLayout tt = Ui.column(a);
        TextView t = monoTitle ? Ui.mono(a, title, Ui.TEXT, 11) : Ui.text(a, title, Ui.TEXT, 12);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        tt.addView(t);
        if (path != null && path.length() > 0) Ui.add(tt, Ui.mono(a, path, Ui.MUTED, 9), 1);
        tt.setLayoutParams(Ui.fill(1));
        Ui.add(bar, tt, 10);
        bar.setOnClickListener(v -> onBack.run());
        return bar;
    }

    static FrameLayout.LayoutParams fbarLp(Activity a, ViewGroup root) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.m(a, 34), Gravity.TOP);
        int m = Ui.m(a, 8);
        lp.setMargins(m, InspectorOverlay.topInset(root) + Ui.m(a, 2), m, 0);
        return lp;
    }

    /** Back + title + path go inside the panel that opens (dock, Edit, Cor), as its first row. */
    void setBar(CharSequence title, boolean mono, CharSequence path, Runnable onBack) {
        barTitle = title;
        barMono = mono;
        barPath = path;
        barBack = onBack;
    }

    private View header(boolean padded) {
        Activity a = activity;
        LinearLayout h = Ui.row(a, 0, 0);
        if (padded) h.setPadding(Ui.m(a, 8), Ui.m(a, 8), Ui.m(a, 16), Ui.m(a, 4));
        FrameLayout back = new FrameLayout(a);
        back.setContentDescription("Voltar");
        back.addView(Ui.icon(a, "back", 18, Ui.TEXT), new FrameLayout.LayoutParams(Ui.m(a, 18), Ui.m(a, 18), Gravity.CENTER));
        back.setBackground(Ui.round(0x14FFFFFF, 15, a));
        back.setOnClickListener(v -> barBack.run());
        back.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(a, 30), Ui.m(a, 30)));
        Ui.add(h, back, 0);
        LinearLayout tt = Ui.column(a);
        TextView t = barMono ? Ui.mono(a, barTitle, Ui.TEXT, 11) : Ui.medium(a, barTitle, Ui.TEXT, 12);
        t.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        tt.addView(t);
        if (barPath != null && barPath.length() > 0) Ui.add(tt, Ui.mono(a, barPath, Ui.MUTED, 9), 1);
        tt.setLayoutParams(Ui.fill(1));
        Ui.add(h, tt, 8);
        return h;
    }

    void setBottom(View v, FrameLayout.LayoutParams lp) {
        if (bottom != null) layer.removeView(bottom);
        bottom = v;
        if (barBack != null && v instanceof LinearLayout) {
            View hd = header(v != dockView);
            if (v == dockView) ((LinearLayout) v).addView(hd, 0);
            else ((LinearLayout) v).addView(hd, 0, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        layer.addView(v, lp);
    }

    /**
     * Edit and Cor: a floating card centered on the screen, 16px from the sides,
     * as tall as its content up to the space between the system bars. It swallows every touch, so a
     * tap on an empty spot inside it never reaches the spotlight (which would close the selection).
     */
    static final class Panel extends LinearLayout {
        int maxHeight = Integer.MAX_VALUE;

        Panel(android.content.Context c) {
            super(c);
            setOrientation(VERTICAL);
            setClickable(true);
            setFocusable(true);
        }

        @Override
        protected void onMeasure(int w, int h) {
            int size = Math.min(MeasureSpec.getSize(h), maxHeight);
            super.onMeasure(w, MeasureSpec.makeMeasureSpec(size, MeasureSpec.AT_MOST));
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent ev) {
            super.onTouchEvent(ev);
            return true;
        }
    }

    FrameLayout.LayoutParams panelLp(View panel) {
        int m = Ui.m(activity, 16);
        int top = InspectorOverlay.topInset(root) + m, nav = InspectorOverlay.bottomInset(root) + m;
        if (panel instanceof Panel) ((Panel) panel).maxHeight = root.getHeight() - top - nav;
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        lp.setMargins(m, top, m, nav);
        panel.setBackground(Ui.roundStroke(Ui.SHEET, 0xFF2C3A42, 16, activity));
        panel.setClipToOutline(true);
        panel.setElevation(Ui.mf(activity, 8));
        return lp;
    }

    void close() {
        root.removeView(layer);
        InspectorOverlay.showBubble(root, true);
    }

    void back() {
        close();
        if (origin != null) origin.run();
    }

    static boolean onScreen(ViewGroup root, View v) {
        Rect vis = new Rect();
        if (!v.isShown() || !v.getGlobalVisibleRect(vis) || vis.isEmpty()) return false;
        return InspectorOverlay.rectInRoot(root, v).intersect(new Rect(0, 0, root.getWidth(), root.getHeight()));
    }

    static String title(View v) {
        String res = Views.resEntryName(v);
        return res.isEmpty() ? v.getClass().getSimpleName() : "@" + res;
    }

    private String path() {
        StringBuilder sb = new StringBuilder();
        Object p = target.getParent();
        for (int i = 0; i < 3 && p instanceof View && p != root; i++, p = ((View) p).getParent()) {
            String part = title((View) p);
            sb.insert(0, sb.length() == 0 ? part : part + " › ");
        }
        return sb.toString();
    }

    // --- dock ---

    void showDock() {
        setBar(title(target), true, path(), this::back);
        dockView = buildDock();
        setBottom(dockView, dockLp());
    }

    private FrameLayout.LayoutParams dockLp() {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM);
        int m = Ui.m(activity, 8);
        lp.setMargins(m, 0, m, Ui.m(activity, 10) + InspectorOverlay.bottomInset(root));
        return lp;
    }

    private View buildDock() {
        Activity a = activity;
        LinearLayout dock = Ui.column(a);
        dock.setBackground(Ui.roundStroke(Ui.SHEET, 0xFF2C3A42, 14, a));
        dock.setPadding(Ui.m(a, 12), Ui.m(a, 10), Ui.m(a, 12), Ui.m(a, 10));
        dock.setElevation(Ui.mf(a, 6));
        dock.setClickable(true);

        float dens = a.getResources().getDisplayMetrics().density;
        int same = InspectorOverlay.sameCount(a, target);
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.BOTTOM);
        TextView cls = Ui.mono(a, target.getClass().getSimpleName(), Ui.TEXT, 11);
        cls.setTypeface(android.graphics.Typeface.create(Ui.MONO, 500, false));
        top.addView(cls, Ui.fill(1));
        String size = Math.round(target.getWidth() / dens) + "×" + Math.round(target.getHeight() / dens)
                + (same > 1 ? " · " + same + " iguais" : "");
        Ui.add(top, Ui.mono(a, size, Ui.MUTED, 10), 8);
        dock.addView(top);

        LinearLayout meta = Ui.row(a, 0, 0);
        StringBuilder sb = new StringBuilder();
        if (Views.hasText(target)) {
            String t = ((TextView) target).getText().toString().replace('\n', ' ');
            sb.append('"').append(t.length() > 28 ? t.substring(0, 28) + "…" : t).append('"');
        }
        if (target instanceof TextView) {
            float sp = ((TextView) target).getTextSize() / a.getResources().getDisplayMetrics().scaledDensity;
            if (sb.length() > 0) sb.append(" · ");
            sb.append(Math.round(sp)).append(" sp");
        }
        Rule rule = RuleEngine.ruleFor(a.getClass().getSimpleName(), target);
        if (rule != null && sb.length() > 0) sb.append(" ·");
        if (sb.length() > 0) Ui.add(meta, Ui.text(a, sb, Ui.MUTED, 10), 0);
        if (rule != null) {
            java.util.List<Integer> cols = RuleEngine.colorsOf(rule);
            if (!cols.isEmpty()) Ui.add(meta, Ui.swatch(a, cols.get(0), 10), 6);
            Ui.add(meta, Ui.text(a, "1 regra", Ui.MUTED, 10), cols.isEmpty() ? 6 : 6);
        }
        if (meta.getChildCount() > 0) {
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.topMargin = Ui.m(a, 3);
            dock.addView(meta, mlp);
        }

        View parent = target.getParent() instanceof View && target.getParent() != root ? (View) target.getParent() : null;
        View child = firstChild(target);
        View sibling = siblingOf(target);
        LinearLayout nav = new LinearLayout(a);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = Ui.m(a, 8);
        dock.addView(nav, nlp);
        navBtn(nav, "up", 0, "Parent", parent != null, false, () -> retarget(parent));
        navBtn(nav, "down", 0, "Child", child != null, false, () -> retarget(child));
        navBtn(nav, "up", 90, "Sibling", sibling != null, false, () -> retarget(sibling));
        navBtn(nav, "edit", 0, "Edit", true, true, () -> EditPanel.open(this));
        return dock;
    }

    private void retarget(View v) {
        setTarget(v);
        showDock();
    }

    private void navBtn(LinearLayout nav, String icon, float rot, String label, boolean enabled, boolean pri, Runnable onClick) {
        Activity a = activity;
        LinearLayout b = Ui.column(a);
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.setPadding(0, Ui.m(a, 6), 0, Ui.m(a, 6));
        b.setBackground(Ui.round(pri ? Ui.ON_FILL : 0xFF1A262D, 8, a));
        b.setAlpha(enabled ? 1f : 0.35f);
        int fg = pri ? Ui.ON_TEXT : Ui.MUTED;
        View ic = Ui.icon(a, icon, 14, fg);
        ic.setRotation(rot);
        b.addView(ic);
        Ui.add(b, Ui.text(a, label, fg, 9.5f), 3);
        if (!enabled) b.setContentDescription(label + " indisponível");
        if (enabled) b.setOnClickListener(v -> onClick.run());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        if (nav.getChildCount() > 0) lp.leftMargin = Ui.m(a, 6);
        nav.addView(b, lp);
    }

    private static View firstChild(View v) {
        if (!(v instanceof ViewGroup)) return null;
        ViewGroup g = (ViewGroup) v;
        for (int i = 0; i < g.getChildCount(); i++) {
            View c = g.getChildAt(i);
            if (c.getVisibility() == View.VISIBLE && c.getWidth() > 0 && c.getHeight() > 0) return c;
        }
        return null;
    }

    private static View siblingOf(View target) {
        if (!(target.getParent() instanceof ViewGroup)) return null;
        ViewGroup p = (ViewGroup) target.getParent();
        int idx = p.indexOfChild(target);
        for (int off = 1; off < p.getChildCount(); off++) {
            View cand = p.getChildAt((idx + off) % p.getChildCount());
            if (cand != target && cand.getVisibility() == View.VISIBLE && cand.getWidth() > 0 && cand.getHeight() > 0
                    && !InspectorOverlay.isOverlay(cand)) return cand;
        }
        return null;
    }

    float textSp(TextView tv) {
        return tv.getTextSize() / activity.getResources().getDisplayMetrics().scaledDensity;
    }

    static float px(Activity a, float sp) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, a.getResources().getDisplayMetrics());
    }
}
