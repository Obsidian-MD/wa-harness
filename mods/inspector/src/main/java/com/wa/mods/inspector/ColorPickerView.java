package com.wa.mods.inspector;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.List;
import java.util.Locale;

/**
 * Color picker: original | new swatch with the #AARRGGBB field and Padrão; Grade / Espectro /
 * Valores (HSL or RGB); the fixed alpha track; Na tela / Recentes / Salvas swatches with "+" to save
 * and long-press to delete. Reports every change so the element previews it live.
 */
final class ColorPickerView extends LinearLayout {
    interface Listener {
        void onColor(int argb, boolean isDefault);
    }

    private static final int[] GRID_HUES = {0, 24, 45, 60, 120, 160, 190, 205, 260, 300};
    private static final float[] GRID_TONES = {.92f, .8f, .66f, .52f, .38f, .24f};

    private float h, s, v, a = 1f;
    private boolean isDefault;
    private boolean rgbMode;
    private String view = "grid";
    private String ptab = "saved";
    private boolean updating;

    private final int originalColor;
    private final List<Integer> screenColors;
    private final File dataDir;
    private final Listener listener;

    private View newHalf;
    private EditText hex;
    private LinearLayout seg, ptabs;
    private FrameLayout paneHost;
    private Flow pal;
    private GridSwatches grid;
    private Widgets.SvSquare sv;
    private Widgets.Track hue, alpha;
    private final Widgets.Track[] chan = new Widgets.Track[3];
    private final EditText[] chanIn = new EditText[3];
    private final TextView[] chanLb = new TextView[3];
    private EditText alphaIn;

    ColorPickerView(Context c, int start, boolean startDefault, int originalColor,
                    List<Integer> screenColors, File dataDir, Listener listener) {
        super(c);
        this.originalColor = originalColor;
        this.screenColors = screenColors;
        this.dataDir = dataDir;
        this.listener = listener;
        setOrientation(VERTICAL);
        setClipChildren(false);
        setFrom(start != 0 ? start : 0xFFFFFFFF);
        isDefault = startDefault;

        header(c);
        seg = new LinearLayout(c);
        LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMargins(Ui.m(c, 12), Ui.m(c, 10), Ui.m(c, 12), 0);
        addView(seg, slp);
        buildSeg();

        paneHost = new FrameLayout(c);
        paneHost.setClipChildren(false);
        LayoutParams plp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.m(c, 164));
        plp.topMargin = Ui.m(c, 10);
        addView(paneHost, plp);
        buildPane();

        alpha = new Widgets.Track(c, true, x -> { a = x; isDefault = false; render(null); });
        alphaIn = stepInput(c);
        alphaIn.addTextChangedListener(watch(t -> {
            try {
                a = ColorMath.clampf(Float.parseFloat(t.replace("%", "").trim()), 0, 100) / 100f;
                isDefault = false;
                render("a");
            } catch (NumberFormatException ignored) {
            }
        }));
        LinearLayout al = sliderRow(c, Ui.medium(c, "A", Ui.MUTED, 11), alpha, alphaIn);
        al.setPadding(Ui.m(c, 14), Ui.m(c, 2), Ui.m(c, 14), 0);
        addView(al);

        ptabs = new LinearLayout(c);
        ptabs.setPadding(Ui.m(c, 9), 0, Ui.m(c, 9), 0);
        addView(ptabs);
        buildPtabs();

        // each swatch carries a 4px inset for the selection ring, which also makes the gap between swatches
        pal = new Flow(c, 0);
        pal.setPadding(Ui.m(c, 10), Ui.m(c, 6), Ui.m(c, 10), 0);
        addView(pal, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        render(null);
    }

    // --- header ---

    private void header(Context c) {
        LinearLayout head = Ui.row(c, 0, 14);
        head.setPadding(Ui.m(c, 14), Ui.m(c, 14), Ui.m(c, 14), 0);

        LinearLayout cmp = new LinearLayout(c);
        cmp.setBackground(new Ui.CheckerDrawable(c, 8));
        cmp.setForeground(Ui.roundStroke(0, Ui.BORDER, 8, c));
        cmp.setClipToOutline(true);
        cmp.setContentDescription("Original · Nova");
        View orig = new View(c);
        orig.setBackgroundColor(originalColor != 0 ? originalColor : 0x00000000);
        newHalf = new View(c);
        cmp.addView(orig, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        cmp.addView(newHalf, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        cmp.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View vw, android.graphics.Outline o) {
                o.setRoundRect(0, 0, vw.getWidth(), vw.getHeight(), Ui.mf(c, 8));
            }
        });
        cmp.setLayoutParams(new LayoutParams(Ui.m(c, 68), Ui.m(c, 34)));
        Ui.add(head, cmp, 0);

        hex = new EditText(c);
        hex.setTypeface(Ui.MONO);
        hex.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.mf(c, 11.5f));
        hex.setTextColor(Ui.TEXT);
        hex.setHintTextColor(Ui.MUTED);
        hex.setHint("Original");
        hex.setSingleLine(true);
        hex.setIncludeFontPadding(false);
        hex.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        hex.setContentDescription("Cor em #AARRGGBB");
        int p8 = Ui.m(c, 8);
        hex.setPadding(p8, p8, p8, p8);
        hex.setBackground(Ui.round(Ui.RAISED, 8, c));
        hex.setLayoutParams(Ui.fill(1));
        hex.addTextChangedListener(watch(t -> {
            int col = parse(t);
            boolean bad = col == 0 && !t.trim().isEmpty();
            hex.setBackground(bad ? Ui.roundStroke(Ui.RAISED, Ui.DANGER, 8, c) : Ui.round(Ui.RAISED, 8, c));
            if (col == 0) return;
            setFrom(col);
            isDefault = false;
            render("hex");
        }));
        hex.setOnFocusChangeListener((x, has) -> { if (!has) render(null); });
        hex.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE);
        // hide the keyboard but keep focus here: clearFocus() would hand it to a WhatsApp field underneath
        hex.setOnEditorActionListener((x, id, e) -> {
            render(null);
            ((android.view.inputmethod.InputMethodManager) getContext().getSystemService(Context.INPUT_METHOD_SERVICE))
                    .hideSoftInputFromWindow(hex.getWindowToken(), 0);
            return true;
        });
        Ui.add(head, hex, 8);

        TextView def = Ui.text(c, "Padrão", Ui.TEXT, 11);
        def.setPadding(Ui.m(c, 10), Ui.m(c, 7), Ui.m(c, 10), Ui.m(c, 7));
        def.setBackground(Ui.roundStroke(0, Ui.BORDER, 8, c));
        def.setOnClickListener(x -> { isDefault = true; render(null); });
        Ui.add(head, def, 8);
        addView(head);
    }

    // --- mode tabs: Grade / Espectro / Valores ---

    private void buildSeg() {
        Context c = getContext();
        seg.removeAllViews();
        seg.setBackground(Ui.roundStroke(0, Ui.BORDER, 16, c));
        seg.setClipToOutline(true);
        String[][] items = {{"grid", "Grade"}, {"spec", "Espectro"}, {"vals", "Valores"}};
        for (String[] it : items) {
            boolean on = view.equals(it[0]);
            TextView t = Ui.text(c, it[1], on ? Ui.ON_TEXT : Ui.MUTED, 11);
            t.setGravity(Gravity.CENTER);
            t.setPadding(0, Ui.m(c, 6), 0, Ui.m(c, 6));
            if (on) t.setBackgroundColor(Ui.ON_FILL);
            t.setOnClickListener(x -> { view = it[0]; buildSeg(); buildPane(); render(null); });
            seg.addView(t, Ui.fill(1));
        }
    }

    private void buildPane() {
        Context c = getContext();
        paneHost.removeAllViews();
        grid = null;
        sv = null;
        hue = null;
        for (int i = 0; i < 3; i++) { chan[i] = null; chanIn[i] = null; chanLb[i] = null; }
        LinearLayout col = Ui.column(c);
        col.setClipChildren(false);
        paneHost.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (view.equals("grid")) {
            grid = new GridSwatches(c);
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            lp.setMargins(Ui.m(c, 14), 0, Ui.m(c, 14), 0);
            col.addView(grid, lp);
        } else if (view.equals("spec")) {
            sv = new Widgets.SvSquare(c, (x, y) -> { s = x; v = 1 - y; isDefault = false; render(null); });
            LayoutParams lp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.m(c, 128));
            lp.setMargins(Ui.m(c, 14), 0, Ui.m(c, 14), 0);
            col.addView(sv, lp);
            hue = new Widgets.Track(c, false, x -> { h = x * 360f; isDefault = false; render(null); });
            LayoutParams hlp = new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Ui.m(c, 14));
            hlp.setMargins(Ui.m(c, 14), Ui.m(c, 12), Ui.m(c, 14), 0);
            col.addView(hue, hlp);
        } else {
            LinearLayout mode = new LinearLayout(c);
            mode.setBackground(Ui.roundStroke(0, Ui.BORDER, 16, c));
            mode.setClipToOutline(true);
            for (String m : new String[]{"HSL", "RGB"}) {
                boolean on = rgbMode == m.equals("RGB");
                TextView t = Ui.text(c, m, on ? Ui.ON_TEXT : Ui.MUTED, 11);
                t.setGravity(Gravity.CENTER);
                t.setPadding(0, Ui.m(c, 6), 0, Ui.m(c, 6));
                if (on) t.setBackgroundColor(Ui.ON_FILL);
                t.setOnClickListener(x -> { rgbMode = m.equals("RGB"); buildPane(); render(null); });
                mode.addView(t, Ui.fill(1));
            }
            LayoutParams mlp = new LayoutParams(Ui.m(c, 110), ViewGroup.LayoutParams.WRAP_CONTENT);
            mlp.setMargins(Ui.m(c, 14), 0, Ui.m(c, 14), Ui.m(c, 2));
            col.addView(mode, mlp);
            for (int i = 0; i < 3; i++) {
                final int idx = i;
                chan[i] = new Widgets.Track(c, false, x -> { setChan(idx, x * max(idx)); render(null); });
                chanIn[i] = stepInput(c);
                chanIn[i].addTextChangedListener(watch(t -> {
                    try {
                        setChan(idx, ColorMath.clampf(Float.parseFloat(t.replaceAll("[^0-9.]", "")), 0, max(idx)));
                        render(String.valueOf(idx));
                    } catch (NumberFormatException ignored) {
                    }
                }));
                chanLb[i] = Ui.medium(c, "", Ui.MUTED, 11);
                LinearLayout r = sliderRow(c, chanLb[i], chan[i], chanIn[i]);
                r.setPadding(Ui.m(c, 14), Ui.m(c, 9), Ui.m(c, 14), 0);
                col.addView(r);
            }
        }
    }

    /** Slider row: 14px label | track | 46px input, gap 8. */
    private LinearLayout sliderRow(Context c, TextView label, Widgets.Track track, EditText input) {
        LinearLayout r = Ui.row(c, 0, 0);
        r.setClipChildren(false);
        label.setLayoutParams(new LayoutParams(Ui.m(c, 14), ViewGroup.LayoutParams.WRAP_CONTENT));
        r.addView(label);
        Ui.add(r, track, 8);
        input.setLayoutParams(new LayoutParams(Ui.m(c, 46), ViewGroup.LayoutParams.WRAP_CONTENT));
        Ui.add(r, input, 8);
        return r;
    }

    private EditText stepInput(Context c) {
        EditText e = new EditText(c);
        e.setTypeface(Ui.MONO);
        e.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.mf(c, 10.5f));
        e.setTextColor(Ui.TEXT);
        e.setGravity(Gravity.CENTER);
        e.setSingleLine(true);
        e.setIncludeFontPadding(false);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setPadding(0, Ui.m(c, 5), 0, Ui.m(c, 5));
        e.setBackground(Ui.round(Ui.RAISED, 6, c));
        return e;
    }

    // --- palette tabs and swatches ---

    private void buildPtabs() {
        Context c = getContext();
        ptabs.removeAllViews();
        String[][] items = {{"screen", "Na tela"}, {"recent", "Recentes"}, {"saved", "Salvas"}};
        for (String[] it : items) {
            boolean on = ptab.equals(it[0]);
            // the 12px top padding and 7px sides live inside each tab so the touch target is larger
            LinearLayout tab = Ui.column(c);
            tab.setPadding(Ui.m(c, 7), Ui.m(c, 12), Ui.m(c, 7), 0);
            TextView t = Ui.text(c, it[1], on ? Ui.TEXT : Ui.MUTED, 10);
            t.setPadding(0, 0, 0, Ui.m(c, 3));
            // WRAP_CONTENT: a vertical LinearLayout defaults children to MATCH_PARENT, which in a
            // wrap_content column collapses the label to zero width
            tab.addView(t, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            View line = new View(c);
            line.setBackgroundColor(on ? Ui.TEXT : 0);
            tab.addView(line, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(Ui.mf(c, 1.5f)))));
            tab.setOnClickListener(x -> { ptab = it[0]; buildPtabs(); renderPal(); });
            ptabs.addView(tab);
        }
    }

    private void renderPal() {
        Context c = getContext();
        pal.removeAllViews();
        List<Integer> cols = ptab.equals("screen") ? screenColors
                : ptab.equals("recent") ? SavedColors.recent(dataDir) : SavedColors.list(dataDir);
        int now = current();
        int inset = Ui.m(c, 4);
        int sz = Ui.m(c, 22) + 2 * inset;
        for (Integer col : cols) {
            if (col == null) continue;
            View sw = new View(c);
            Ui.SwatchDrawable d = new Ui.SwatchDrawable(c, col);
            d.selected = !isDefault && col == now;
            sw.setBackground(new android.graphics.drawable.InsetDrawable(d, inset));
            sw.setContentDescription(Ui.hex(col));
            sw.setOnClickListener(x -> { setFrom(col); isDefault = false; render(null); });
            if (ptab.equals("saved")) {
                sw.setOnLongClickListener(x -> { SavedColors.remove(dataDir, col); renderPal(); return true; });
            }
            pal.addView(sw, new ViewGroup.LayoutParams(sz, sz));
        }
        if (ptab.equals("saved")) {
            FrameLayout add = new FrameLayout(c);
            add.setBackground(new android.graphics.drawable.InsetDrawable(new DashedCircle(c), inset));
            add.setContentDescription("Salvar a cor atual");
            add.addView(Ui.icon(c, "add", 14, Ui.TEXT), new FrameLayout.LayoutParams(Ui.m(c, 14), Ui.m(c, 14), Gravity.CENTER));
            add.setOnClickListener(x -> { SavedColors.add(dataDir, current()); renderPal(); });
            pal.addView(add, new ViewGroup.LayoutParams(sz, sz));
        }
    }

    // --- state ---

    private float max(int i) {
        return rgbMode ? 255 : (i == 0 ? 360 : 100);
    }

    private void setFrom(int col) {
        a = Color.alpha(col) / 255f;
        float[] hsv = ColorMath.rgbToHsv(Color.red(col), Color.green(col), Color.blue(col));
        h = hsv[0]; s = hsv[1]; v = hsv[2];
    }

    private void setFromRgb(int r, int g, int b) {
        float[] hsv = ColorMath.rgbToHsv(r, g, b);
        h = hsv[0]; s = hsv[1]; v = hsv[2];
        isDefault = false;
    }

    private void setChan(int i, float val) {
        int[] rgb = ColorMath.hsvToRgb(h, s, v);
        if (rgbMode) {
            rgb[i] = Math.round(val);
            setFromRgb(rgb[0], rgb[1], rgb[2]);
            return;
        }
        float[] hsl = ColorMath.rgbToHsl(rgb[0], rgb[1], rgb[2]);
        hsl[i] = i == 0 ? val : val / 100f;
        int[] n = ColorMath.hslToRgb(hsl[0], hsl[1], hsl[2]);
        setFromRgb(n[0], n[1], n[2]);
        if (i == 0) h = val; // keep the hue even where it is undefined (greys)
    }

    int current() {
        int[] rgb = ColorMath.hsvToRgb(h, s, v);
        return Color.argb(Math.round(a * 255), rgb[0], rgb[1], rgb[2]);
    }

    private void render(String skip) {
        int[] rgb = ColorMath.hsvToRgb(h, s, v);
        int solid = Color.rgb(rgb[0], rgb[1], rgb[2]);
        int cur = current();
        newHalf.setBackgroundColor(isDefault ? (originalColor != 0 ? originalColor : 0) : cur);
        updating = true;
        if (!"hex".equals(skip)) hex.setText(isDefault ? "" : String.format(Locale.US, "#%08X", cur));
        if (!"a".equals(skip)) alphaIn.setText(Math.round(a * 100) + "%");
        updating = false;
        alpha.set(new int[]{solid & 0x00FFFFFF, solid}, a, cur);
        if (sv != null) {
            sv.set(h, s, v, solid);
            hue.set(new int[]{0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000},
                    h / 360f, Color.HSVToColor(new float[]{h, 1, 1}));
        }
        if (grid != null) grid.selected = isDefault ? 0 : (cur | 0xFF000000);
        if (grid != null) grid.invalidate();
        if (chan[0] != null) {
            float[] hsl = ColorMath.rgbToHsl(rgb[0], rgb[1], rgb[2]);
            String[] labels = rgbMode ? new String[]{"R", "G", "B"} : new String[]{"H", "S", "L"};
            for (int i = 0; i < 3; i++) {
                float val = rgbMode ? rgb[i] : (i == 0 ? h : hsl[i] * 100);
                String unit = rgbMode ? "" : (i == 0 ? "°" : "%");
                chanLb[i].setText(labels[i]);
                int[] grad;
                if (rgbMode) {
                    int[] lo = rgb.clone(), hi = rgb.clone();
                    lo[i] = 0;
                    hi[i] = 255;
                    grad = new int[]{Color.rgb(lo[0], lo[1], lo[2]), Color.rgb(hi[0], hi[1], hi[2])};
                } else if (i == 0) {
                    grad = new int[]{0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000};
                } else if (i == 1) {
                    grad = new int[]{hsl(h, 0, hsl[2]), hsl(h, 1, hsl[2])};
                } else {
                    grad = new int[]{Color.BLACK, hsl(h, hsl[1], .5f), Color.WHITE};
                }
                chan[i].set(grad, val / max(i), solid);
                if (!String.valueOf(i).equals(skip)) {
                    updating = true;
                    chanIn[i].setText(Math.round(val) + unit);
                    updating = false;
                }
            }
        }
        renderPal();
        listener.onColor(isDefault ? originalColor : cur, isDefault);
    }

    private static int hsl(float h, float s, float l) {
        int[] c = ColorMath.hslToRgb(h, s, l);
        return Color.rgb(c[0], c[1], c[2]);
    }

    private TextWatcher watch(java.util.function.Consumer<String> fn) {
        return new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence q, int x, int y, int z) {}
            @Override public void onTextChanged(CharSequence q, int x, int y, int z) {}
            @Override public void afterTextChanged(Editable e) { if (!updating) fn.accept(e.toString()); }
        };
    }

    /** #RRGGBB or #AARRGGBB; 0 when invalid (fully transparent black is not a pickable result). */
    static int parse(String t) {
        if (t == null) return 0;
        t = t.trim().replace("#", "");
        if (t.matches("[0-9a-fA-F]{6}")) t = "FF" + t;
        if (!t.matches("[0-9a-fA-F]{8}")) return 0;
        return (int) Long.parseLong(t, 16);
    }

    static int parseArgb(String t) {
        return parse(t);
    }

    static String argbHex(int c) {
        return String.format(Locale.US, "#%08X", c);
    }

    /** Tone grid: 10 x 6 cells, gap 3, radius 4; the current color gets a 2px white outline. */
    private final class GridSwatches extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int[] colors = new int[GRID_HUES.length * GRID_TONES.length];
        int selected;

        GridSwatches(Context c) {
            super(c);
            int i = 0;
            for (float tone : GRID_TONES) {
                for (int hh : GRID_HUES) colors[i++] = hsl(hh, hh == 0 && tone > .9f ? 0 : .7f, tone);
            }
        }

        /** Square cells that fit both the width (10 columns) and the pane height (6 rows). */
        private float cell() {
            float gap = Ui.mf(getContext(), 3);
            return Math.min((getWidth() - 9 * gap) / 10f, (getHeight() - 5 * gap) / 6f);
        }

        private float left() {
            float gap = Ui.mf(getContext(), 3);
            return (getWidth() - (10 * cell() + 9 * gap)) / 2f;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            float gap = Ui.mf(getContext(), 3), cs = cell(), r = Ui.mf(getContext(), 4), x0 = left();
            for (int i = 0; i < colors.length; i++) {
                float x = x0 + (i % 10) * (cs + gap), y = (i / 10) * (cs + gap);
                p.setStyle(Paint.Style.FILL);
                p.setColor(colors[i]);
                canvas.drawRoundRect(x, y, x + cs, y + cs, r, r, p);
                if (colors[i] == selected) {
                    float o = Ui.mf(getContext(), 1), w = Ui.mf(getContext(), 2);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(w);
                    p.setColor(Color.WHITE);
                    canvas.drawRoundRect(new RectF(x - o - w / 2, y - o - w / 2, x + cs + o + w / 2, y + cs + o + w / 2), r, r, p);
                }
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            if (ev.getActionMasked() != MotionEvent.ACTION_UP) return true;
            float gap = Ui.mf(getContext(), 3), cs = cell();
            int col = (int) ((ev.getX() - left()) / (cs + gap)), row = (int) (ev.getY() / (cs + gap));
            int i = row * 10 + col;
            if (ev.getX() >= left() && col >= 0 && col < 10 && i >= 0 && i < colors.length) {
                setFrom(colors[i]);
                a = 1f;
                isDefault = false;
                render(null);
            }
            return true;
        }
    }

    /** Add-swatch button: 22px circle with a 1px dashed muted border. */
    private static final class DashedCircle extends android.graphics.drawable.Drawable {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        DashedCircle(Context c) {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.mf(c, 1));
            p.setColor(Ui.MUTED);
            p.setPathEffect(new android.graphics.DashPathEffect(new float[]{Ui.mf(c, 3), Ui.mf(c, 2)}, 0));
        }

        @Override
        public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), Math.min(b.width(), b.height()) / 2f - p.getStrokeWidth(), p);
        }

        @Override public void setAlpha(int x) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    }

    /** `display:flex; flex-wrap:wrap; gap` for equal-size children. */
    private static final class Flow extends ViewGroup {
        private final int gap;

        Flow(Context c, int gap) {
            super(c);
            this.gap = gap;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec), inner = w - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                ch.measure(MeasureSpec.makeMeasureSpec(ch.getLayoutParams().width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(ch.getLayoutParams().height, MeasureSpec.EXACTLY));
                if (x > 0 && x + ch.getMeasuredWidth() > inner) { x = 0; y += rowH + gap; rowH = 0; }
                x += ch.getMeasuredWidth() + gap;
                rowH = Math.max(rowH, ch.getMeasuredHeight());
            }
            setMeasuredDimension(w, getPaddingTop() + y + rowH + getPaddingBottom());
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int inner = r - l - getPaddingLeft() - getPaddingRight();
            int x = 0, y = 0, rowH = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                if (x > 0 && x + ch.getMeasuredWidth() > inner) { x = 0; y += rowH + gap; rowH = 0; }
                ch.layout(getPaddingLeft() + x, getPaddingTop() + y,
                        getPaddingLeft() + x + ch.getMeasuredWidth(), getPaddingTop() + y + ch.getMeasuredHeight());
                x += ch.getMeasuredWidth() + gap;
                rowH = Math.max(rowH, ch.getMeasuredHeight());
            }
        }
    }
}
