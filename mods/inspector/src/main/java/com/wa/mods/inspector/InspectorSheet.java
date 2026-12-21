package com.wa.mods.inspector;

import android.app.Activity;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** The inspector sheet with Tree / Lista, search and the "Tipo" filter. */
final class InspectorSheet {
    private static final String[] TYPES = {"Todos", "Texto", "Imagem", "Botão", "Container", "Com @id", "Com regra"};
    private static String tab = "tree";
    private static final Map<String, String> query = new HashMap<>();
    private static final Map<String, String> type = new HashMap<>();
    private static final Set<View> closed = Collections.newSetFromMap(new WeakHashMap<>());

    private final Activity activity;
    private final Sheet sheet;
    private final List<InspectorOverlay.Node> nodes;
    private LinearLayout tabs, content;
    private EditText field;
    private TextView ddbValue;
    private int listCount;

    InspectorSheet(Activity activity) {
        this.activity = activity;
        this.nodes = InspectorOverlay.scan(activity);
        this.sheet = new Sheet(activity, "sheet", "tree", this::peek);
    }

    void show() {
        Activity c = activity;
        tabs = new LinearLayout(c) {
            private final Paint p = new Paint();
            { setWillNotDraw(false); p.setColor(Ui.LINE); }
            @Override protected void onDraw(Canvas canvas) {
                canvas.drawRect(0, getHeight() - Math.max(1, Ui.m(c, 1)), getWidth(), getHeight(), p);
            }
        };
        tabs.setGravity(Gravity.BOTTOM);
        tabs.setPadding(Ui.m(c, 10), Ui.m(c, 6), Ui.m(c, 10), 0);
        sheet.body.addView(tabs);

        LinearLayout bar = Ui.row(c, 0, 12);
        bar.setPadding(Ui.m(c, 12), Ui.m(c, 8), Ui.m(c, 12), Ui.m(c, 4));
        LinearLayout fld = Ui.row(c, 7, 10);
        fld.setBackground(Ui.round(Ui.RAISED, 18, c));
        Ui.add(fld, Ui.icon(c, "search", 14, Ui.MUTED), 0);
        field = new EditText(c);
        field.setBackground(null);
        field.setPadding(0, 0, 0, 0);
        field.setSingleLine(true);
        field.setIncludeFontPadding(false);
        field.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.mf(c, 11.5f));
        field.setTextColor(Ui.TEXT);
        field.setHintTextColor(Ui.MUTED);
        field.setHint("@id, classe ou texto");
        field.setLayoutParams(Ui.fill(1));
        Ui.add(fld, field, 8);
        fld.setLayoutParams(Ui.fill(1));
        Ui.add(bar, fld, 0);

        LinearLayout ddb = Ui.row(c, 7, 0);
        ddb.setPadding(Ui.m(c, 11), Ui.m(c, 7), Ui.m(c, 8), Ui.m(c, 7));
        ddb.setBackground(Ui.round(Ui.RAISED, 16, c));
        Ui.add(ddb, Ui.text(c, "Tipo:", Ui.TEXT, 11), 0);
        ddbValue = Ui.text(c, "", Ui.TEXT, 11);
        Ui.add(ddb, ddbValue, 4);
        Ui.add(ddb, Ui.icon(c, "caret", 14, Ui.MUTED), 4);
        ddb.setOnClickListener(this::openMenu);
        Ui.add(bar, ddb, 8);
        sheet.body.addView(bar);

        ScrollView scroll = new ScrollView(c);
        content = Ui.column(c);
        scroll.addView(content);
        sheet.body.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int d) {}
            @Override public void afterTextChanged(Editable e) {
                query.put(tab, e.toString().trim().toLowerCase(Locale.ROOT));
                render();
            }
        });
        selectTab(tab);
        sheet.show(Sheet.HALF);
    }

    private String peek() {
        if (tab.equals("list")) return "Lista · " + listCount;
        View hot = Selection.lastSelected.get();
        if (hot != null) return "Tree · " + Selection.title(hot);
        return nodes.isEmpty() ? "Tree" : "Tree · " + Selection.title(nodes.get(0).view);
    }

    private void selectTab(String t) {
        tab = t;
        buildTabs();
        String q = query.containsKey(t) ? query.get(t) : "";
        if (!field.getText().toString().equals(q)) field.setText(q);
        render();
    }

    private void buildTabs() {
        Activity c = activity;
        tabs.removeAllViews();
        for (String[] it : new String[][]{{"tree", "Tree"}, {"list", "Lista"}}) {
            boolean on = tab.equals(it[0]);
            LinearLayout t = new LinearLayout(c) {
                private final Paint p = new Paint();
                { setWillNotDraw(false); p.setColor(Ui.GREEN); }
                @Override protected void onDraw(Canvas canvas) {
                    if (on) canvas.drawRect(0, getHeight() - Ui.m(c, 2), getWidth(), getHeight(), p);
                }
            };
            t.setGravity(Gravity.CENTER_VERTICAL);
            t.setPadding(Ui.m(c, 10), Ui.m(c, 8), Ui.m(c, 10), Ui.m(c, 9));
            Ui.add(t, Ui.icon(c, it[0], 14, on ? Ui.TEXT : Ui.MUTED), 0);
            Ui.add(t, Ui.text(c, it[1], on ? Ui.TEXT : Ui.MUTED, 12), 6);
            t.setOnClickListener(v -> selectTab(it[0]));
            Ui.add(tabs, t, 4);
        }
        tabs.addView(Ui.spacer(c));
        LinearLayout tap = Ui.row(c, 5, 10);
        tap.setBackground(Ui.roundStroke(0, Ui.BORDER, 14, c));
        Ui.add(tap, Ui.icon(c, "touch", 14, Ui.TEXT), 0);
        Ui.add(tap, Ui.text(c, "Tocar", Ui.TEXT, 11.5f), 6);
        tap.setOnClickListener(v -> { sheet.close(); InspectorOverlay.startTouchPicker(activity); });
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.bottomMargin = Ui.m(c, 5);
        tabs.addView(tap, tlp);
    }

    private String currentType() {
        return type.containsKey(tab) ? type.get(tab) : "Todos";
    }

    private void openMenu(View anchor) {
        Activity c = activity;
        LinearLayout menu = Ui.column(c);
        menu.setPadding(0, Ui.m(c, 4), 0, Ui.m(c, 4));
        menu.setBackground(Ui.round(Ui.RAISED, 10, c));
        menu.setMinimumWidth(Ui.m(c, 150));
        PopupWindow pw = new PopupWindow(menu, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, true);
        pw.setElevation(Ui.mf(c, 12));
        pw.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        String cur = currentType();
        for (String t : TYPES) {
            LinearLayout r = Ui.row(c, 8, 12);
            View ck = Ui.icon(c, "check", 14, Ui.GREEN);
            ck.setVisibility(t.equals(cur) ? View.VISIBLE : View.INVISIBLE);
            Ui.add(r, ck, 0);
            TextView lb = Ui.text(c, t, Ui.TEXT, 11.5f);
            lb.setLayoutParams(Ui.fill(1));
            Ui.add(r, lb, 8);
            Ui.add(r, Ui.text(c, String.valueOf(countOf(t)), Ui.MUTED, 10.5f), 8);
            r.setOnClickListener(v -> { type.put(tab, t); pw.dismiss(); render(); });
            menu.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        menu.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        pw.showAsDropDown(anchor, anchor.getWidth() - menu.getMeasuredWidth(), Ui.m(c, 4));
    }

    private int countOf(String t) {
        int n = 0;
        for (InspectorOverlay.Node node : nodes) if (typeOk(node, t)) n++;
        return n;
    }

    private static boolean typeOk(InspectorOverlay.Node n, String t) {
        switch (t) {
            case "Todos": return true;
            case "Com @id": return !n.resName.isEmpty();
            case "Com regra": return n.rule != null;
            default: return n.type.equals(t);
        }
    }

    private static boolean textOk(InspectorOverlay.Node n, String q) {
        if (q == null || q.isEmpty()) return true;
        return (!n.resName.isEmpty() && ("@" + n.resName).toLowerCase(Locale.ROOT).contains(q))
                || n.simpleClass.toLowerCase(Locale.ROOT).contains(q)
                || n.text.toLowerCase(Locale.ROOT).contains(q);
    }

    private void render() {
        ddbValue.setText(currentType());
        content.removeAllViews();
        if (tab.equals("tree")) renderTree(); else renderList();
        if (content.getChildCount() == 0) content.addView(empty(activity, "Nada nesta tela casa com a busca."));
    }

    static TextView empty(Activity c, String s) {
        TextView e = Ui.text(c, s, Ui.MUTED, 11.5f);
        e.setGravity(Gravity.CENTER);
        int p = Ui.m(c, 24);
        e.setPadding(Ui.m(c, 16), p, Ui.m(c, 16), p);
        e.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return e;
    }

    // --- Tree ---

    private void renderTree() {
        Activity c = activity;
        String q = query.containsKey("tree") ? query.get("tree") : "", t = currentType();
        boolean filtering = !q.isEmpty() || !t.equals("Todos");
        Set<Integer> keep = new HashSet<>();
        for (int i = 0; i < nodes.size(); i++) {
            InspectorOverlay.Node n = nodes.get(i);
            if (filtering && !(typeOk(n, t) && textOk(n, q))) continue;
            keep.add(i);
            int d = n.depth;
            for (int j = i - 1; j >= 0 && d > 0; j--) {
                if (nodes.get(j).depth < d) { keep.add(j); d = nodes.get(j).depth; }
            }
        }
        View hot = Selection.lastSelected.get();
        int hideBelow = Integer.MAX_VALUE;
        content.setPadding(0, Ui.m(c, 4), 0, Ui.m(c, 4));
        for (int i = 0; i < nodes.size(); i++) {
            InspectorOverlay.Node n = nodes.get(i);
            if (n.depth > hideBelow) continue;
            hideBelow = Integer.MAX_VALUE;
            if (!keep.contains(i)) continue;
            boolean kids = i + 1 < nodes.size() && nodes.get(i + 1).depth > n.depth;
            boolean isClosed = !filtering && closed.contains(n.view);
            if (isClosed) hideBelow = n.depth;

            final int depth = n.depth;
            LinearLayout r = new LinearLayout(c) {
                private final Paint p = new Paint();
                { setWillNotDraw(false); p.setColor(0xFF26333A); }
                @Override protected void onDraw(Canvas canvas) {
                    float w = Math.max(1, Ui.m(c, 1));
                    for (int g = 1; g <= depth; g++) {
                        float x = Ui.mf(c, 14 + (g - 1) * 11);
                        canvas.drawRect(x, 0, x + w, getHeight(), p);
                    }
                }
            };
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(Ui.m(c, 10 + depth * 11), Ui.m(c, 5), Ui.m(c, 12), Ui.m(c, 5));
            if (n.view == hot) r.setBackgroundColor(Ui.SEL_FILL);

            TextView ar = Ui.text(c, kids ? (isClosed ? "▸" : "▾") : "", Ui.MUTED, 10.5f);
            ar.setGravity(Gravity.CENTER);
            ar.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(c, 10), ViewGroup.LayoutParams.WRAP_CONTENT));
            Ui.add(r, ar, 0);
            if (!n.resName.isEmpty()) Ui.add(r, monoHi(c, "@" + n.resName, q, Ui.ID_BLUE), 6);
            Ui.add(r, monoHi(c, n.simpleClass, q, Ui.MUTED), 6);
            if (n.rule != null) {
                List<Integer> cols = RuleEngine.colorsOf(n.rule);
                View dot = new View(c);
                dot.setBackground(Ui.oval(cols.isEmpty() ? Ui.GREEN : cols.get(0)));
                dot.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(c, 7), Ui.m(c, 7)));
                Ui.add(r, dot, 6);
            }
            if (kids && !filtering) {
                // the whole indent + arrow strip toggles the branch, so it is easy to hit
                r.setOnTouchListener((v, ev) -> {
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP
                            && ev.getX() < r.getPaddingLeft() + ar.getWidth() + Ui.m(c, 8)) {
                        if (!closed.remove(n.view)) closed.add(n.view);
                        render();
                        return true;
                    }
                    return false;
                });
            }
            r.setOnClickListener(v -> pick(n.view));
            content.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    private static TextView monoHi(Activity c, String s, String q, int color) {
        TextView tv = Ui.mono(c, hi(s, q), color, 10.5f);
        tv.setEllipsize(null);
        return tv;
    }

    /** Search highlight: the matched part of the search in bold text color. */
    static CharSequence hi(String s, String q) {
        if (q == null || q.isEmpty()) return s;
        int i = s.toLowerCase(Locale.ROOT).indexOf(q);
        if (i < 0) return s;
        SpannableStringBuilder b = new SpannableStringBuilder(s);
        b.setSpan(new ForegroundColorSpan(Ui.TEXT), i, i + q.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        b.setSpan(new StyleSpan(Typeface.BOLD), i, i + q.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return b;
    }

    // --- Lista ---

    private void renderList() {
        Activity c = activity;
        content.setPadding(0, 0, 0, 0);
        String q = query.containsKey("list") ? query.get("list") : "", t = currentType();
        Map<String, Object[]> seen = new LinkedHashMap<>();
        for (InspectorOverlay.Node n : nodes) {
            if (!typeOk(n, t) || !textOk(n, q)) continue;
            String k = n.resName + "|" + n.simpleClass;
            Object[] e = seen.get(k);
            if (e != null) { e[1] = (Integer) e[1] + 1; continue; }
            seen.put(k, new Object[]{n, 1});
        }
        listCount = seen.size();
        View hot = Selection.lastSelected.get();
        for (Object[] e : seen.values()) {
            InspectorOverlay.Node n = (InspectorOverlay.Node) e[0];
            int count = (Integer) e[1];
            LinearLayout r = Ui.row(c, 8, 16);
            r.setMinimumHeight(Ui.m(c, 44));
            if (hot != null && Views.resEntryName(hot).equals(n.resName) && hot.getClass().getSimpleName().equals(n.simpleClass)) {
                r.setBackgroundColor(Ui.SEL_FILL);
            }
            FrameLayout typ = new FrameLayout(c);
            typ.setBackground(Ui.round(0xFF1C2A31, 6, c));
            typ.addView(Ui.icon(c, InspectorOverlay.typeIcon(n.type), 14, Ui.MUTED),
                    new FrameLayout.LayoutParams(Ui.m(c, 14), Ui.m(c, 14), Gravity.CENTER));
            typ.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(c, 22), Ui.m(c, 22)));
            Ui.add(r, typ, 0);

            LinearLayout lt = Ui.column(c);
            lt.setLayoutParams(Ui.fill(1));
            lt.addView(n.resName.isEmpty() ? Ui.mono(c, hi(n.simpleClass, q), Ui.MUTED, 12)
                    : Ui.mono(c, hi("@" + n.resName, q), Ui.TEXT, 12));
            StringBuilder l2 = new StringBuilder(n.resName.isEmpty() ? n.type : n.simpleClass);
            if (!n.text.isEmpty()) l2.append(" · \"").append(n.text).append('"');
            l2.append(" · ").append(n.size());
            if (count > 1) l2.append(" · ").append(count).append(" iguais");
            Ui.add(lt, Ui.text(c, hi(l2.toString(), q), Ui.MUTED, 10), 2);
            Ui.add(r, lt, 12);

            if (n.rule != null) {
                List<Integer> cols = RuleEngine.colorsOf(n.rule);
                if (!cols.isEmpty()) Ui.add(r, Ui.swatch(c, cols.get(0), 16), 12);
            }
            r.setOnTouchListener(new Highlight(n.view));
            r.setOnClickListener(v -> pick(n.view));
            content.addView(r, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
    }

    /** While a Lista row is pressed, the element it names is highlighted on the screen. */
    private final class Highlight implements View.OnTouchListener {
        private final View target;
        private SpotlightView spot;

        Highlight(View target) {
            this.target = target;
        }

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            ViewGroup root = sheet.root;
            int a = ev.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN && spot == null && target.isAttachedToWindow()) {
                spot = new SpotlightView(activity);
                spot.setTag(Views.OVERLAY_TAG + ":hl");
                spot.setHole(InspectorOverlay.rectInRoot(root, target));
                spot.setElevation(49f);
                root.addView(spot, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            } else if ((a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) && spot != null) {
                root.removeView(spot);
                spot = null;
            }
            return false;
        }
    }

    private void pick(View v) {
        if (!v.isAttachedToWindow()) return;
        sheet.close();
        Selection.show(activity, v, () -> new InspectorSheet(activity).show());
    }
}
