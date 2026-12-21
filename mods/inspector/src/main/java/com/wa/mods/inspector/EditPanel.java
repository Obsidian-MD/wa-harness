package com.wa.mods.inspector;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Edit panel: only the properties the element has (Cores / Forma), a blue dot and a ↺ on what
 * changed, live preview on the real view, Remover regra and Salvar (dimmed until something changes).
 * Color rows open the {@link ColorPickerView} in the same layer.
 */
final class EditPanel {
    private EditPanel() {}

    static void open(Selection sel) {
        new Session(sel).show();
    }

    private static final class Session {
        final Selection sel;
        final Activity activity;
        final View target;
        final boolean isText, isImage;
        final File dataDir;
        final String startId, startSig;
        final boolean existed;
        Rule work;

        // what the view showed before this panel touched it (a saved rule may already be applied)
        final int shownText, shownHint, shownBg, shownSizePx, shownVis;
        final float shownAlpha;
        // the real objects, not colors: most WhatsApp backgrounds are shaped drawables a color can't rebuild
        final android.graphics.drawable.Drawable shownBgDrawable;
        final ColorStateList shownBgTint, shownImageTint;
        final android.graphics.PorterDuff.Mode shownBgTintMode;

        Session(Selection sel) {
            this.sel = sel;
            this.activity = sel.activity;
            this.target = sel.target;
            this.dataDir = Main.dataDir();
            this.isText = target instanceof TextView;
            this.isImage = target instanceof ImageView;
            Rule fresh = new Rule(activity.getClass().getSimpleName(), Views.resEntryName(target), target.getClass().getSimpleName());
            Rule existing = RuleEngine.find(fresh.id);
            if (existing == null) {
                Rule any = RuleEngine.ruleFor(activity.getClass().getSimpleName(), target);
                if (any != null) existing = any;
            }
            existed = existing != null;
            work = existed ? copy(existing, existing.screen) : fresh;
            startId = work.id;
            startSig = sig(work);
            shownText = isText ? ((TextView) target).getCurrentTextColor() : 0;
            shownHint = isText ? ((TextView) target).getCurrentHintTextColor() : 0;
            shownBg = Views.backgroundColor(target);
            shownSizePx = isText ? Math.round(((TextView) target).getTextSize()) : 0;
            shownAlpha = target.getAlpha();
            shownVis = target.getVisibility();
            shownBgDrawable = target.getBackground();
            shownBgTint = target.getBackgroundTintList();
            shownBgTintMode = target.getBackgroundTintMode();
            shownImageTint = isImage ? ((ImageView) target).getImageTintList() : null;
        }

        void show() {
            sel.setBar(Selection.title(target), true,
                    target.getClass().getSimpleName() + " · " + InspectorOverlay.sameCount(activity, target) + " nesta tela",
                    () -> { restoreAll(); sel.showDock(); });
            build();
        }

        // --- the sheet ---

        void build() {
            Activity c = activity;
            LinearLayout sheet = new Selection.Panel(c);
            ScrollView scroll = new ScrollView(c);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout col = Ui.column(c);
            scroll.addView(col);

            LinearLayout scope = row("globe", "Escopo");
            scope.setPadding(scope.getPaddingLeft(), Ui.m(c, 12), scope.getPaddingRight(), scope.getPaddingBottom());
            Ui.add(scope, Ui.mseg(c, new String[]{"Esta tela", "Todas"}, "*".equals(work.screen) ? "Todas" : "Esta tela",
                    o -> { work = copy(work, "Todas".equals(o) ? "*" : activity.getClass().getSimpleName()); build(); }), 12);
            col.addView(scope);

            section(col, "Cores");
            if (isText) colorRow(col, "Texto", "Cor do texto", "textColor", "text");
            if (isText) colorRow(col, "Hint", "Cor do hint", "hintColor", "edit");
            colorRow(col, "Fundo", "Cor do fundo", "bgColor", "pal");
            colorRow(col, "Tint do fundo", "Tint do fundo", "bgTintColor", "opa");
            if (isImage) colorRow(col, "Tint da imagem", "Tint da imagem", "imageTintColor", "img");

            section(col, "Forma");
            if (isText) sizeRow(col);
            alphaRow(col);
            visibilityRow(col);

            sheet.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

            LinearLayout btns = Ui.row(c, 0, 12);
            btns.setPadding(Ui.m(c, 12), Ui.m(c, 10), Ui.m(c, 12), Ui.m(c, 14));
            TextView remove = Ui.button(c, "Remover regra", false, Ui.DANGER);
            remove.setOnClickListener(v -> {
                if (existed) RuleEngine.remove(startId, dataDir);
                restoreAll();
                RuleEngine.applyToActivity(activity);
                sel.close();
            });
            // nothing to remove yet; INVISIBLE keeps Salvar on the right
            remove.setVisibility(existed ? View.VISIBLE : View.INVISIBLE);
            Ui.add(btns, remove, 0);
            Ui.add(btns, Ui.spacer(c), 8);
            TextView save = Ui.button(c, "Salvar", true, 0);
            boolean dirty = !sig(work).equals(startSig) || !work.id.equals(startId);
            save.setAlpha(dirty ? 1f : 0.4f);
            save.setEnabled(dirty);
            save.setOnClickListener(v -> save());
            Ui.add(btns, save, 8);
            sheet.addView(btns);

            sel.setBottom(sheet, sel.panelLp(sheet));
        }

        void save() {
            recordOriginals();
            if (existed && !work.id.equals(startId)) RuleEngine.remove(startId, dataDir);
            if (work.hasAnyChange()) RuleEngine.upsert(work, dataDir);
            else if (existed) RuleEngine.remove(work.id, dataDir);
            sel.showDock();
        }

        // --- rows ---

        LinearLayout row(String icon, String label) {
            LinearLayout r = Ui.row(activity, 5, 16);
            r.setMinimumHeight(Ui.m(activity, 34));
            Ui.add(r, Ui.icon(activity, icon, 18, Ui.MUTED), 0);
            TextView l = Ui.text(activity, label, Ui.TEXT, 12);
            l.setLayoutParams(Ui.fill(1));
            Ui.add(r, l, 12);
            return r;
        }

        void section(LinearLayout col, String title) {
            TextView tv = Ui.text(activity, title, Ui.MUTED, 11);
            tv.setPadding(Ui.m(activity, 50), Ui.m(activity, 8), Ui.m(activity, 16), Ui.m(activity, 2));
            col.addView(tv);
        }

        /** Changed value: the value preceded by the 6px accent dot. */
        View value(String text, boolean changed, boolean mono) {
            LinearLayout box = Ui.row(activity, 0, 0);
            if (changed) {
                View dot = new View(activity);
                dot.setBackground(Ui.oval(Ui.SEL));
                dot.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(activity, 6), Ui.m(activity, 6)));
                Ui.add(box, dot, 0);
            }
            TextView t = mono ? Ui.mono(activity, text, Ui.MUTED, 11) : Ui.text(activity, text, Ui.MUTED, 11);
            Ui.add(box, t, 5);
            return box;
        }

        void reset(LinearLayout r, boolean changed, Runnable onReset) {
            FrameLayout b = new FrameLayout(activity);
            b.setContentDescription("Voltar ao original");
            b.addView(Ui.icon(activity, "reset", 15, Ui.MUTED),
                    new FrameLayout.LayoutParams(Ui.m(activity, 15), Ui.m(activity, 15), Gravity.CENTER));
            b.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(activity, 22), Ui.m(activity, 22)));
            // INVISIBLE keeps the slot, so the values and chevrons line up across rows
            b.setVisibility(changed ? View.VISIBLE : View.INVISIBLE);
            b.setEnabled(changed);
            b.setOnClickListener(v -> { onReset.run(); build(); });
            Ui.add(r, b, 12);
        }

        void colorRow(LinearLayout col, String label, String title, String prop, String icon) {
            int now = colorProp(prop);
            int orig = originalColor(prop);
            int shown = now != 0 ? now : orig;
            boolean changed = now != 0 && now != orig;
            LinearLayout r = row(icon, label);
            LinearLayout end = Ui.row(activity, 0, 0);
            if (shown != 0) {
                Ui.add(end, value(Ui.hex(shown), changed, true), 0);
                Ui.add(end, Ui.swatch(activity, shown, 16), 6);
            } else {
                Ui.add(end, Ui.text(activity, "Original", Ui.MUTED, 11), 0);
            }
            Ui.add(end, Ui.icon(activity, "chev", 14, Ui.MUTED), 6);
            Ui.add(r, end, 12);
            reset(r, changed, () -> { setColorProp(prop, 0); restoreColor(prop); });
            r.setOnClickListener(v -> openColor(title, prop));
            col.addView(r);
        }

        void sizeRow(LinearLayout col) {
            float orig = originalSize();
            float cur = work.textSizeSp > 0 ? work.textSizeSp : orig;
            boolean changed = work.textSizeSp > 0 && Math.round(work.textSizeSp) != Math.round(orig);
            LinearLayout r = row("size", "Tamanho");
            Ui.add(r, stepper(Math.round(cur) + " sp", changed, d -> {
                float next = Math.max(6, Math.min(40, Math.round(cur) + d));
                work.textSizeSp = next;
                ((TextView) target).setTextSize(TypedValue.COMPLEX_UNIT_SP, next);
            }), 12);
            reset(r, changed, () -> {
                work.textSizeSp = 0;
                ((TextView) target).setTextSize(TypedValue.COMPLEX_UNIT_SP, orig);
            });
            col.addView(r);
        }

        void alphaRow(LinearLayout col) {
            int orig = Math.round(originalAlpha() * 100);
            int cur = work.alpha >= 0 ? Math.round(work.alpha * 100) : orig;
            boolean changed = work.alpha >= 0 && cur != orig;
            LinearLayout r = row("opa", "Opacidade");
            Ui.add(r, stepper(cur + "%", changed, d -> {
                int next = Math.max(0, Math.min(100, cur + d * 10));
                work.alpha = next / 100f;
                target.setAlpha(work.alpha);
            }), 12);
            reset(r, changed, () -> { work.alpha = -1f; target.setAlpha(orig / 100f); });
            col.addView(r);
        }

        void visibilityRow(LinearLayout col) {
            String orig = originalVisibility();
            String cur = work.visibility.isEmpty() ? orig : work.visibility;
            boolean changed = !work.visibility.isEmpty() && !work.visibility.equals(orig);
            LinearLayout r = row("eye", "Exibição");
            Ui.add(r, Ui.mseg(activity, new String[]{"VISIBLE", "INVISIBLE", "GONE"}, cur, o -> {
                work.visibility = o.equals(orig) ? "" : o;
                // keep the element in place while editing: GONE previews as INVISIBLE
                target.setVisibility("VISIBLE".equals(o) ? View.VISIBLE : View.INVISIBLE);
                build();
            }), 12);
            reset(r, changed, () -> { work.visibility = ""; target.setVisibility(shownVis); });
            col.addView(r);
        }

        /** Stepper: [−] value [+] with 22px buttons. */
        View stepper(String text, boolean changed, java.util.function.IntConsumer step) {
            LinearLayout s = Ui.row(activity, 0, 0);
            s.addView(stepBtn("−", "Diminuir", () -> { step.accept(-1); build(); }));
            LinearLayout mid = Ui.row(activity, 0, 0);
            mid.setGravity(Gravity.CENTER);
            mid.setMinimumWidth(Ui.m(activity, 40));
            if (changed) {
                View dot = new View(activity);
                dot.setBackground(Ui.oval(Ui.SEL));
                dot.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(activity, 6), Ui.m(activity, 6)));
                Ui.add(mid, dot, 0);
            }
            Ui.add(mid, Ui.mono(activity, text, Ui.TEXT, 11), 5);
            Ui.add(s, mid, 2);
            Ui.add(s, stepBtn("+", "Aumentar", () -> { step.accept(1); build(); }), 2);
            return s;
        }

        TextView stepBtn(String g, String desc, Runnable onClick) {
            TextView tv = Ui.text(activity, g, Ui.TEXT, 13);
            tv.setGravity(Gravity.CENTER);
            tv.setContentDescription(desc);
            tv.setLayoutParams(new LinearLayout.LayoutParams(Ui.m(activity, 22), Ui.m(activity, 22)));
            tv.setBackground(Ui.round(Ui.RAISED, 6, activity));
            tv.setOnClickListener(v -> onClick.run());
            return tv;
        }

        // --- color picker ---

        void openColor(String title, String prop) {
            int before = colorProp(prop);
            int orig = originalColor(prop);
            sel.setBar(title, false, Selection.title(target), () -> { cancelColor(prop, before); });
            LinearLayout sheet = new Selection.Panel(activity);
            sheet.setClipChildren(false);
            ColorPickerView picker = new ColorPickerView(activity, before != 0 ? before : orig, before == 0, orig,
                    screenColors(), dataDir, (argb, def) -> {
                        if (def) { setColorProp(prop, 0); restoreColor(prop); }
                        else { setColorProp(prop, argb); previewColor(prop, argb); }
                    });
            sheet.addView(picker, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
            LinearLayout btns = Ui.row(activity, 0, 12);
            btns.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            btns.setPadding(Ui.m(activity, 12), Ui.m(activity, 10), Ui.m(activity, 12), Ui.m(activity, 14));
            TextView cancel = Ui.button(activity, "Cancelar", false, Ui.GREEN);
            cancel.setOnClickListener(v -> cancelColor(prop, before));
            Ui.add(btns, cancel, 0);
            TextView apply = Ui.button(activity, "Aplicar", true, 0);
            apply.setOnClickListener(v -> {
                int chosen = colorProp(prop);
                if (chosen != 0) SavedColors.addRecent(dataDir, chosen);
                show();
            });
            Ui.add(btns, apply, 8);
            sheet.addView(btns);
            sel.setBottom(sheet, sel.panelLp(sheet));
        }

        void cancelColor(String prop, int before) {
            setColorProp(prop, before);
            if (before != 0) previewColor(prop, before);
            else restoreColor(prop);
            show();
        }

        // --- originals ---

        int originalColor(String prop) {
            String o = work.original.optString(prop, "");
            if (!o.isEmpty() && !"—".equals(o)) return Views.parseColorOrZero(o);
            if (colorProp(prop) != 0 && existed) return 0; // set by a rule saved without its original
            switch (prop) {
                case "textColor": return shownText;
                case "hintColor": return shownHint;
                case "bgColor": return shownBg;
                default: return 0;
            }
        }

        float originalSize() {
            String o = work.original.optString("textSizeSp", "");
            try {
                if (!o.isEmpty()) return Float.parseFloat(o.replace("sp", "").trim());
            } catch (NumberFormatException ignored) {
            }
            return shownSizePx / activity.getResources().getDisplayMetrics().scaledDensity;
        }

        float originalAlpha() {
            String o = work.original.optString("alpha", "");
            try {
                if (!o.isEmpty()) return Float.parseFloat(o.replace("%", "").trim()) / 100f;
            } catch (NumberFormatException ignored) {
            }
            return shownAlpha;
        }

        String originalVisibility() {
            String o = work.original.optString("visibility", "");
            return !o.isEmpty() ? o : visName(shownVis);
        }

        void recordOriginals() {
            for (String p : new String[]{"textColor", "hintColor", "bgColor", "bgTintColor", "imageTintColor"}) {
                if (colorProp(p) != 0 && !work.original.has(p)) {
                    int o = originalColor(p);
                    put(p, o != 0 ? Views.toHexArgb(o) : "original");
                }
            }
            if (work.textSizeSp > 0 && !work.original.has("textSizeSp")) put("textSizeSp", Math.round(originalSize()) + " sp");
            if (work.alpha >= 0 && !work.original.has("alpha")) put("alpha", Math.round(originalAlpha() * 100) + "%");
            if (!work.visibility.isEmpty() && !work.original.has("visibility")) put("visibility", originalVisibility());
        }

        void put(String k, String v) {
            try {
                work.original.put(k, v);
            } catch (Exception ignored) {
            }
        }

        // --- live preview ---

        void previewColor(String prop, int argb) {
            switch (prop) {
                case "textColor": if (isText) ((TextView) target).setTextColor(argb); break;
                case "hintColor": if (isText) ((TextView) target).setHintTextColor(argb); break;
                case "bgColor": target.setBackgroundColor(argb); break;
                case "bgTintColor":
                    target.setBackgroundTintMode(android.graphics.PorterDuff.Mode.SRC_IN);
                    target.setBackgroundTintList(ColorStateList.valueOf(argb));
                    break;
                case "imageTintColor": if (isImage) ((ImageView) target).setImageTintList(ColorStateList.valueOf(argb)); break;
                default: break;
            }
        }

        void restoreColor(String prop) {
            int o = originalColor(prop);
            switch (prop) {
                case "textColor": if (isText) ((TextView) target).setTextColor(o != 0 ? o : shownText); break;
                case "hintColor": if (isText) ((TextView) target).setHintTextColor(o != 0 ? o : shownHint); break;
                case "bgColor": if (o != 0) target.setBackgroundColor(o); else target.setBackground(shownBgDrawable); break;
                case "bgTintColor": restoreBgTint(); break;
                case "imageTintColor": if (isImage) ((ImageView) target).setImageTintList(shownImageTint); break;
                default: break;
            }
        }

        void restoreBgTint() {
            target.setBackgroundTintList(shownBgTint);
            if (shownBgTintMode != null) target.setBackgroundTintMode(shownBgTintMode);
        }

        /** Undo every preview: back to what the screen showed, then re-apply saved rules. */
        void restoreAll() {
            if (isText) {
                ((TextView) target).setTextColor(shownText);
                ((TextView) target).setHintTextColor(shownHint);
                ((TextView) target).setTextSize(TypedValue.COMPLEX_UNIT_PX, shownSizePx);
            }
            target.setBackground(shownBgDrawable);
            restoreBgTint();
            if (isImage) ((ImageView) target).setImageTintList(shownImageTint);
            target.setAlpha(shownAlpha);
            target.setVisibility(shownVis);
            RuleEngine.applyToActivity(activity);
        }

        // --- working rule ---

        int colorProp(String p) {
            switch (p) {
                case "textColor": return work.textColor;
                case "hintColor": return work.hintColor;
                case "bgColor": return work.bgColor;
                case "bgTintColor": return work.bgTintColor;
                case "imageTintColor": return work.imageTintColor;
                default: return 0;
            }
        }

        void setColorProp(String p, int c) {
            switch (p) {
                case "textColor": work.textColor = c; break;
                case "hintColor": work.hintColor = c; break;
                case "bgColor": work.bgColor = c; break;
                case "bgTintColor": work.bgTintColor = c; break;
                case "imageTintColor": work.imageTintColor = c; break;
                default: break;
            }
        }

        static String visName(int v) {
            return v == View.VISIBLE ? "VISIBLE" : v == View.INVISIBLE ? "INVISIBLE" : "GONE";
        }

        static String sig(Rule r) {
            return r.screen + r.textColor + "," + r.hintColor + "," + r.bgColor + "," + r.bgTintColor + ","
                    + r.imageTintColor + "," + r.textSizeSp + "," + r.alpha + "," + r.visibility;
        }

        static Rule copy(Rule from, String screen) {
            Rule to = new Rule(screen, from.resourceName, from.viewClass);
            to.enabled = from.enabled;
            to.bgColor = from.bgColor;
            to.bgTintColor = from.bgTintColor;
            to.textColor = from.textColor;
            to.hintColor = from.hintColor;
            to.imageTintColor = from.imageTintColor;
            to.textSizeSp = from.textSizeSp;
            to.alpha = from.alpha;
            to.visibility = from.visibility;
            for (java.util.Iterator<String> it = from.original.keys(); it.hasNext(); ) {
                String k = it.next();
                try {
                    to.original.put(k, from.original.optString(k));
                } catch (Exception ignored) {
                }
            }
            return to;
        }

        List<Integer> screenColors() {
            Set<Integer> cols = new LinkedHashSet<>();
            collectColors(sel.root, cols, 0);
            return new ArrayList<>(cols);
        }

        void collectColors(View v, Set<Integer> out, int depth) {
            if (v == null || depth > 40 || out.size() >= 9 || InspectorOverlay.isOverlay(v)) return;
            int tc = Views.textColor(v);
            if (tc != 0 && Color.alpha(tc) > 0) out.add(tc);
            int bc = Views.backgroundColor(v);
            if (bc != 0 && Color.alpha(bc) > 0) out.add(bc);
            if (v instanceof ViewGroup) {
                ViewGroup vg = (ViewGroup) v;
                for (int i = 0; i < vg.getChildCount(); i++) collectColors(vg.getChildAt(i), out, depth + 1);
            }
        }
    }
}
