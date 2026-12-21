package com.wa.mods.inspector;

import android.app.Activity;
import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Rule rows, shared by the bubble's "Regras" sheet and the mod's settings screen:
 * type icon, mono @id, "screen · Class", swatch stack and the pause switch; tapping opens the technical
 * property names (original → new) and the Ver / Editar / Remover chips.
 */
final class RuleRows {
    private static final Set<String> open = new HashSet<>();

    /** Colors for the host screen, which may be light. */
    static final class Palette {
        final int text, muted, bg;

        Palette(boolean dark) {
            text = dark ? Ui.TEXT : 0xFF111B21;
            muted = dark ? Ui.MUTED : 0xFF667781;
            bg = dark ? Ui.BG : 0xFFFFFFFF;
        }
    }

    private RuleRows() {}

    static boolean matches(Rule r, String q) {
        if (q == null || q.isEmpty()) return true;
        StringBuilder all = new StringBuilder(r.target()).append(where(r));
        for (String[] ch : r.changes()) all.append(ch[0]);
        return all.toString().toLowerCase(Locale.ROOT).contains(q);
    }

    static String where(Rule r) {
        String screen = "*".equals(r.screen) ? "Todas" : r.screen;
        return r.viewClass.isEmpty() ? screen : screen + " · " + r.viewClass;
    }

    static String icon(Rule r) {
        if (r.textColor != 0 || r.hintColor != 0 || r.textSizeSp > 0) return "text";
        if (r.imageTintColor != 0) return "img";
        return "box";
    }

    /**
     * @param screen the WhatsApp screen the rows are shown over, or null in settings (no Ver / Editar,
     *               since there is no element on screen to select)
     */
    static View build(Context c, Rule r, String q, Palette pal, Activity screen, Runnable onChanged) {
        boolean paused = !r.enabled;
        LinearLayout col = Ui.column(c);
        col.setPadding(Ui.m(c, 16), Ui.m(c, 8), Ui.m(c, 16), Ui.m(c, 8));
        col.setMinimumHeight(Ui.m(c, 44));

        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.TOP);
        View ic = Ui.icon(c, icon(r), 18, paused ? pal.muted : Ui.GREEN);
        ((LinearLayout.LayoutParams) ic.getLayoutParams()).topMargin = Ui.m(c, 2);
        Ui.add(top, ic, 0);

        LinearLayout lt = Ui.column(c);
        lt.setLayoutParams(Ui.fill(1));
        TextView l1 = Ui.mono(c, InspectorSheet.hi(r.target(), q), pal.text, 12);
        if (paused) l1.setAlpha(.5f);
        lt.addView(l1);
        Ui.add(lt, Ui.text(c, where(r) + (paused ? " · pausada" : ""), pal.muted, 10), 2);
        Ui.add(top, lt, 12);

        LinearLayout end = Ui.row(c, 0, 0);
        ((LinearLayout.LayoutParams) ensureLp(end)).topMargin = Ui.m(c, 2);
        List<Integer> cols = RuleEngine.colorsOf(r);
        if (!cols.isEmpty()) {
            View stack = Widgets.swatchStack(c, cols, pal.bg);
            if (paused) stack.setAlpha(.5f);
            Ui.add(end, stack, 0);
        }
        Ui.add(end, new Widgets.Toggle(c, r.enabled, on -> {
            RuleEngine.setEnabled(r.id, on, Main.dataDir());
            onChanged.run();
        }), 6);
        Ui.add(top, end, 12);
        col.addView(top);

        if (open.contains(r.id)) {
            LinearLayout props = Ui.column(c);
            props.setPadding(Ui.m(c, 30), 0, 0, 0);
            LinearLayout kv = Ui.column(c);
            for (String[] ch : r.changes()) {
                LinearLayout line = new LinearLayout(c);
                Ui.add(line, Ui.text(c, ch[0], pal.muted, 10), 0);
                android.text.SpannableStringBuilder b = new android.text.SpannableStringBuilder(ch[1] + " ");
                int s = b.length();
                b.append("→");
                b.setSpan(new android.text.style.ForegroundColorSpan(pal.muted), s, b.length(), 0);
                b.append(" ").append(ch[2]);
                Ui.add(line, Ui.mono(c, b, pal.text, 10), 10);
                Ui.add(kv, line, 3);
            }
            props.addView(kv);
            ((LinearLayout.LayoutParams) ensureLp(kv)).topMargin = Ui.m(c, 8);

            LinearLayout chips = new LinearLayout(c);
            chips.setPadding(0, Ui.m(c, 8), 0, 0);
            if (screen != null) {
                Ui.add(chips, chip(c, "cross", "Ver", pal.text, () -> select(screen, r, false)), 0);
                Ui.add(chips, chip(c, "edit", "Editar", pal.text, () -> select(screen, r, true)), 6);
            }
            Ui.add(chips, chip(c, "del", "Remover", Ui.DANGER, () -> {
                RuleEngine.remove(r.id, Main.dataDir());
                open.remove(r.id);
                onChanged.run();
            }), 6);
            props.addView(chips);
            col.addView(props);
        }
        col.setOnClickListener(v -> {
            if (!open.remove(r.id)) open.add(r.id);
            onChanged.run();
        });
        return col;
    }

    private static ViewGroup.LayoutParams ensureLp(View v) {
        if (!(v.getLayoutParams() instanceof LinearLayout.LayoutParams)) {
            v.setLayoutParams(new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return v.getLayoutParams();
    }

    /** Chip: 10.5px, padding 4/9, radius 8, 1px border, 14px icon. */
    private static View chip(Context c, String icon, String label, int color, Runnable onClick) {
        LinearLayout ch = Ui.row(c, 4, 9);
        ch.setBackground(Ui.roundStroke(0, Ui.BORDER, 8, c));
        Ui.add(ch, Ui.icon(c, icon, 14, color), 0);
        Ui.add(ch, Ui.text(c, label, color, 10.5f), 5);
        ch.setOnClickListener(v -> onClick.run());
        return ch;
    }

    private static void select(Activity a, Rule r, boolean edit) {
        android.view.ViewGroup root = InspectorOverlay.decor(a);
        View target = root == null ? null : InspectorOverlay.findVisible(root, r.resourceName, r.viewClass);
        if (target == null) {
            android.widget.Toast.makeText(a, "Elemento não está visível nesta tela", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        Selection s = Selection.show(a, target, () -> new RulesSheet(a).show());
        if (edit && s != null) EditPanel.open(s);
    }
}
