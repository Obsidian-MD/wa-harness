package com.wa.mods.inspector;

import android.app.Activity;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The floating bubble and its expanded bar, the touch picker, and the view-tree
 * scanning shared by the inspector screens.
 */
final class InspectorOverlay {
    private static final String BUBBLE = Views.OVERLAY_TAG + ":bubble";
    private static final String BAR = Views.OVERLAY_TAG + ":toolbar";
    private static float lastX = -1, lastY = -1; // keeps the bubble where the user left it

    private InspectorOverlay() {}

    // --- bubble ---

    static void attachBubble(Activity activity) {
        ViewGroup root = decor(activity);
        if (root == null || root.findViewWithTag(BUBBLE) != null) return;
        int count = RuleEngine.activeCountForScreen(activity.getClass().getSimpleName());

        // 3px of room above/right of the 40px circle so the badge (right:-3, top:-3) is not clipped
        FrameLayout bubble = new FrameLayout(activity);
        bubble.setTag(BUBBLE);
        bubble.setClipChildren(false);
        bubble.setContentDescription("Inspetor de tela");
        int d = Ui.m(activity, 40), o = Ui.m(activity, 3);
        FrameLayout circle = new FrameLayout(activity);
        circle.setBackground(Ui.oval(Ui.RAISED));
        circle.addView(Ui.icon(activity, "cross", 18, Ui.TEXT),
                new FrameLayout.LayoutParams(Ui.m(activity, 18), Ui.m(activity, 18), Gravity.CENTER));
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(d, d, Gravity.BOTTOM | Gravity.START);
        bubble.addView(circle, clp);
        if (count > 0) {
            TextView badge = badge(activity, count, 16);
            bubble.addView(badge, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.m(activity, 16), Gravity.TOP | Gravity.END));
        }

        // elevation only keeps it above WhatsApp's FAB; no outline means no shadow
        bubble.setElevation(Ui.mf(activity, 5));
        bubble.setOutlineProvider(null);
        bubble.setVisibility(View.INVISIBLE);
        root.addView(bubble, new FrameLayout.LayoutParams(d + o, d + o, Gravity.TOP | Gravity.START));
        bubble.post(() -> {
            // starts on the right edge at mid-height
            if (lastX >= 0) place(root, bubble, lastX, lastY);
            else place(root, bubble, root.getWidth() - Ui.m(activity, 16) - d, (root.getHeight() - bubble.getHeight()) / 2f);
            bubble.setVisibility(View.VISIBLE);
        });
        attachDragAndTap(activity, root, bubble);
    }

    /** The rule-count badge: pill, accent fill, 9px bold dark text. */
    static TextView badge(Activity a, int n, float minMock) {
        TextView b = Ui.text(a, String.valueOf(n), Ui.SEL_INK, 9);
        b.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setMinWidth(Ui.m(a, minMock));
        b.setPadding(Ui.m(a, 4), 0, Ui.m(a, 4), 0);
        b.setBackground(Ui.round(Ui.SEL, minMock / 2f, a));
        return b;
    }

    private static void place(ViewGroup root, View v, float x, float y) {
        float maxX = root.getWidth() - v.getWidth(), minY = topInset(root);
        float maxY = root.getHeight() - bottomInset(root) - v.getHeight();
        v.setX(Math.max(0, Math.min(x, maxX)));
        v.setY(Math.max(minY, Math.min(y, maxY)));
    }

    private static void attachDragAndTap(Activity activity, ViewGroup root, View bubble) {
        int slop = Ui.m(activity, 6);
        float[] down = new float[4];
        boolean[] dragging = {false};
        bubble.setOnTouchListener((v, ev) -> {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down[0] = ev.getRawX(); down[1] = ev.getRawY();
                    down[2] = v.getX(); down[3] = v.getY();
                    dragging[0] = false;
                    return true;
                case MotionEvent.ACTION_MOVE:
                    float dx = ev.getRawX() - down[0], dy = ev.getRawY() - down[1];
                    if (dragging[0] || Math.abs(dx) > slop || Math.abs(dy) > slop) {
                        dragging[0] = true;
                        place(root, v, down[2] + dx, down[3] + dy);
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    if (dragging[0]) {
                        // snap to the nearest side edge, 16px in
                        int o = Ui.m(activity, 3), m16 = Ui.m(activity, 16);
                        boolean right = v.getX() + v.getWidth() / 2f > root.getWidth() / 2f;
                        float tx = right ? root.getWidth() - m16 - v.getWidth() + o : m16;
                        v.animate().x(tx).setDuration(160).withEndAction(() -> {
                            lastX = v.getX();
                            lastY = v.getY();
                        }).start();
                    } else {
                        expand(activity, root, v);
                    }
                    return true;
                default:
                    return false;
            }
        });
    }

    // --- expanded bar ---

    private static void expand(Activity activity, ViewGroup root, View bubble) {
        removeTag(root, BAR);
        int count = RuleEngine.activeCountForScreen(activity.getClass().getSimpleName());
        LinearLayout bar = new LinearLayout(activity);
        bar.setTag(BAR);
        bar.setOrientation(LinearLayout.VERTICAL);
        bar.setClipChildren(false);
        int p = Ui.m(activity, 4);
        bar.setPadding(p, p, p, p);
        bar.setBackground(Ui.roundStroke(0xF5111B21, Ui.BORDER, 24, activity));
        bar.setElevation(Ui.mf(activity, 6));
        bar.setOutlineProvider(null);

        Runnable collapse = () -> {
            root.removeView(bar);
            bubble.setVisibility(View.VISIBLE);
        };
        View touch = barItem(activity, "touch", "Tocar", false, 0, () -> { collapse.run(); startTouchPicker(activity); });
        View tree = barItem(activity, "tree", "Inspetor", false, 0, () -> { collapse.run(); new InspectorSheet(activity).show(); });
        View rules = barItem(activity, "pal", "Regras", false, count, () -> { collapse.run(); new RulesSheet(activity).show(); });
        View hr = new View(activity);
        hr.setBackgroundColor(Ui.BORDER);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.m(activity, 1)));
        hlp.setMargins(Ui.m(activity, 6), Ui.m(activity, 2), Ui.m(activity, 6), Ui.m(activity, 2));
        hr.setLayoutParams(hlp);
        View close = barItem(activity, "close", "Fechar", true, 0, collapse);

        // the circle becomes the close button; near the top the bar opens downward instead
        int itemsH = Ui.m(activity, 36) * 4 + Ui.m(activity, 2) * 3 + Ui.m(activity, 5) + 2 * p;
        boolean down = bubble.getY() + bubble.getHeight() - itemsH < topInset(root) + Ui.m(activity, 8);
        View[] order = down ? new View[]{close, hr, rules, tree, touch} : new View[]{touch, tree, rules, hr, close};
        for (int i = 0; i < order.length; i++) {
            if (order[i] == hr) bar.addView(hr);
            else Ui.add(bar, order[i], i > 0 && order[i - 1] == hr ? 0 : 2);
        }

        bubble.setVisibility(View.INVISIBLE);
        bar.setVisibility(View.INVISIBLE);
        root.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START));
        int o = Ui.m(activity, 3);
        bar.post(() -> {
            float right = bubble.getX() + bubble.getWidth() - o;    // circle's right edge
            float circleTop = bubble.getY() + o, circleBottom = bubble.getY() + bubble.getHeight();
            float x = right - bar.getWidth();
            float y = down ? circleTop : circleBottom - bar.getHeight();
            place(root, bar, x, y);
            bar.setVisibility(View.VISIBLE);
        });
    }

    private static View barItem(Activity a, String icon, String desc, boolean raised, int badge, Runnable onClick) {
        FrameLayout item = new FrameLayout(a);
        item.setClipChildren(false);
        int s = Ui.m(a, 36);
        item.setLayoutParams(new LinearLayout.LayoutParams(s, s));
        item.setContentDescription(desc);
        if (raised) item.setBackground(Ui.oval(Ui.RAISED));
        item.addView(Ui.icon(a, icon, 18, Ui.TEXT), new FrameLayout.LayoutParams(Ui.m(a, 18), Ui.m(a, 18), Gravity.CENTER));
        if (badge > 0) {
            TextView b = badge(a, badge, 15);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.m(a, 15), Gravity.TOP | Gravity.END);
            blp.rightMargin = -Ui.m(a, 2);
            item.addView(b, blp);
        }
        item.setOnClickListener(v -> onClick.run());
        return item;
    }

    // --- touch picker ---

    static void startTouchPicker(Activity activity) {
        ViewGroup root = decor(activity);
        if (root == null) return;
        removeOverlays(root);
        FrameLayout picker = new FrameLayout(activity);
        picker.setTag(Views.OVERLAY_TAG + ":picker");
        picker.setBackgroundColor(0x1A000000);
        picker.setElevation(48f);
        picker.addView(Selection.fbar(activity, "Tocar", false, "Toque em um elemento da tela",
                () -> root.removeView(picker)), Selection.fbarLp(activity, root));
        picker.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                int x = Math.round(ev.getRawX()), y = Math.round(ev.getRawY());
                root.removeView(picker);
                List<View> hits = rankedViewsAt(activity, root, x, y);
                if (!hits.isEmpty()) Selection.show(activity, hits.get(0), null);
            }
            return true;
        });
        root.addView(picker, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    // --- scanning ---

    static final class Node {
        final View view;
        final int depth;         // depth among listed nodes, not raw view depth
        final String resName;
        final String simpleClass;
        final String text;
        final int widthDp;
        final int heightDp;
        final String type;      // Texto / Imagem / Botão / Container
        final Rule rule;

        Node(View view, int depth, String resName, String simpleClass, String text, int widthDp, int heightDp, String type, Rule rule) {
            this.view = view;
            this.depth = depth;
            this.resName = resName;
            this.simpleClass = simpleClass;
            this.text = text;
            this.widthDp = widthDp;
            this.heightDp = heightDp;
            this.type = type;
            this.rule = rule;
        }

        String size() {
            return widthDp + "×" + heightDp;
        }
    }

    static List<Node> scan(Activity activity) {
        List<Node> out = new ArrayList<>();
        ViewGroup root = decor(activity);
        if (root != null) scanTree(activity.getClass().getSimpleName(), root, 0, out);
        return out;
    }

    private static void scanTree(String screen, View view, int depth, List<Node> out) {
        if (view == null || isOverlay(view)) return;
        int w = view.getWidth(), h = view.getHeight();
        boolean visible = view.getVisibility() == View.VISIBLE && w > 0 && h > 0;
        int childDepth = depth;
        if (visible) {
            String res = Views.resEntryName(view);
            String cls = view.getClass().getSimpleName();
            boolean worth = !res.isEmpty() || !Views.isGenericLayoutClass(cls) || Views.hasText(view) || Views.hasImage(view)
                    || depth == 0;
            if (worth) {
                String text = Views.hasText(view) ? ((TextView) view).getText().toString().replace('\n', ' ') : "";
                if (text.length() > 40) text = text.substring(0, 40);
                float dens = view.getResources().getDisplayMetrics().density;
                out.add(new Node(view, depth, res, cls, text, Math.round(w / dens), Math.round(h / dens),
                        classify(view), RuleEngine.ruleFor(screen, view)));
                childDepth = depth + 1;
            }
        }
        if (view instanceof ViewGroup && view.getVisibility() == View.VISIBLE) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) scanTree(screen, vg.getChildAt(i), childDepth, out);
        }
    }

    static String classify(View v) {
        if (Views.hasText(v)) return "Texto";
        if (Views.hasImage(v)) return "Imagem";
        if (v.isClickable()) return "Botão";
        return "Container";
    }

    static String typeIcon(String type) {
        switch (type) {
            case "Texto": return "text";
            case "Imagem": return "img";
            case "Botão": return "touch";
            default: return "box";
        }
    }

    /** How many on-screen views share this view's @id and class ("N iguais"). */
    static int sameCount(Activity activity, View target) {
        String res = Views.resEntryName(target), cls = target.getClass().getSimpleName();
        int n = 0;
        for (Node node : scan(activity)) if (node.resName.equals(res) && node.simpleClass.equals(cls)) n++;
        return Math.max(1, n);
    }

    private static List<View> rankedViewsAt(Activity activity, View root, int x, int y) {
        int sw = activity.getResources().getDisplayMetrics().widthPixels;
        int sh = activity.getResources().getDisplayMetrics().heightPixels;
        List<Object[]> cands = new ArrayList<>();
        collectHits(root, 0, x, y, sw, sh, cands);
        Collections.sort(cands, (a, b) -> {
            boolean pa = (boolean) a[4], pb = (boolean) b[4];
            if (pa != pb) return pa ? -1 : 1;
            int ac = Long.compare((long) a[2], (long) b[2]);
            if (ac != 0) return ac;
            return Integer.compare((int) b[1], (int) a[1]);
        });
        List<View> out = new ArrayList<>();
        for (Object[] c : cands) out.add((View) c[0]);
        return out;
    }

    private static void collectHits(View view, int depth, int x, int y, int sw, int sh, List<Object[]> out) {
        if (view == null || view.getVisibility() != View.VISIBLE || view.getAlpha() <= 0.01f || isOverlay(view)) return;
        int w = view.getWidth(), h = view.getHeight();
        if (w <= 0 || h <= 0) return;
        // the visible rect, not the location: views of hidden pager pages sit under the finger but are clipped away
        android.graphics.Rect vis = new android.graphics.Rect();
        if (!view.getGlobalVisibleRect(vis)) return;
        if (vis.contains(x, y)) {
            String res = Views.resEntryName(view);
            String cls = view.getClass().getSimpleName();
            boolean full = w >= Math.round(sw * 0.92f) && h >= Math.round(sh * 0.88f);
            boolean empty = full && !Views.hasText(view) && !Views.hasImage(view) && Views.backgroundColor(view) == 0;
            if (!empty && !"statusBarBackground".equals(res) && !"navigationBarBackground".equals(res)) {
                boolean preferred = !Views.isGenericLayoutClass(cls) || !res.isEmpty() || Views.hasText(view) || Views.hasImage(view);
                out.add(new Object[]{view, depth, (long) w * h, res, preferred});
            }
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) collectHits(vg.getChildAt(i), depth + 1, x, y, sw, sh, out);
        }
    }

    // --- helpers ---

    static boolean isOverlay(View v) {
        return v.getTag() instanceof String && ((String) v.getTag()).startsWith(Views.OVERLAY_TAG);
    }

    static ViewGroup decor(Activity a) {
        if (a == null || a.getWindow() == null) return null;
        View d = a.getWindow().getDecorView();
        return d instanceof ViewGroup ? (ViewGroup) d : null;
    }

    /** Height of the system navigation bar, so bottom panels sit above it. */
    static int bottomInset(ViewGroup root) {
        try {
            android.view.WindowInsets wi = root.getRootWindowInsets();
            if (wi != null) return wi.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    static int topInset(ViewGroup root) {
        try {
            android.view.WindowInsets wi = root.getRootWindowInsets();
            if (wi != null) return wi.getInsets(android.view.WindowInsets.Type.statusBars()).top;
        } catch (Throwable ignored) {
        }
        return 0;
    }

    static void removeTag(ViewGroup root, String tag) {
        if (root == null) return;
        View v = root.findViewWithTag(tag);
        if (v != null) root.removeView(v);
    }

    /** Closes every inspector panel on the screen except the bubble itself. */
    static void removeOverlays(ViewGroup root) {
        if (root == null) return;
        for (int i = root.getChildCount() - 1; i >= 0; i--) {
            View v = root.getChildAt(i);
            if (isOverlay(v) && !BUBBLE.equals(v.getTag())) root.removeViewAt(i);
        }
        View b = root.findViewWithTag(BUBBLE);
        if (b != null) b.setVisibility(View.VISIBLE);
    }

    /** The bubble hides while a sheet or a selection is open. */
    static void showBubble(ViewGroup root, boolean show) {
        View b = root == null ? null : root.findViewWithTag(BUBBLE);
        if (b != null) b.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    static Rect rectInRoot(ViewGroup root, View target) {
        int[] rl = new int[2], loc = new int[2];
        root.getLocationOnScreen(rl);
        target.getLocationOnScreen(loc);
        return new Rect(loc[0] - rl[0], loc[1] - rl[1],
                loc[0] - rl[0] + target.getWidth(), loc[1] - rl[1] + target.getHeight());
    }

    /**
     * The on-screen view matching @id (or, with an empty id, the class) whose visible part is largest.
     * Recycled or off-page copies (other ViewPager tabs, rows scrolled away) are skipped, so a selection
     * never lands outside the screen.
     */
    static View findVisible(ViewGroup root, String entry, String cls) {
        View[] best = {null};
        int[] area = {0};
        Rect screen = new Rect(0, 0, root.getWidth(), root.getHeight());
        visitVisible(root, root, entry, cls, screen, best, area);
        return best[0];
    }

    private static void visitVisible(ViewGroup root, View v, String entry, String cls, Rect screen, View[] best, int[] area) {
        if (v == null || isOverlay(v) || v.getVisibility() != View.VISIBLE) return;
        boolean hit = entry.isEmpty() ? v.getClass().getSimpleName().equals(cls) : entry.equals(Views.resEntryName(v));
        if (hit && v.isShown()) {
            Rect vis = new Rect();
            if (v.getGlobalVisibleRect(vis)) {
                Rect r = rectInRoot(root, v);
                if (r.intersect(screen) && vis.width() * vis.height() > area[0]) {
                    area[0] = vis.width() * vis.height();
                    best[0] = v;
                }
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) visitVisible(root, vg.getChildAt(i), entry, cls, screen, best, area);
        }
    }
}
