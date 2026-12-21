package com.wa.harness;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.ContextThemeWrapper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.BufferedWriter;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Displays captured Raw JSON dialogs with basic syntax color formatting, async Expand/Compact
 * mode switching, clipboard copy, and timestamped file saving into WA-Harness/raw_json/.
 */
public final class WaRawJsonViewer {
    private static final int MAX_DISPLAY_CHARS = 350_000;

    private static final int COLOR_BG = Color.parseColor("#0D1117");
    private static final int COLOR_DEFAULT = Color.parseColor("#E6EDF3");
    private static final int COLOR_KEY = Color.parseColor("#79C0FF");
    private static final int COLOR_STRING = Color.parseColor("#7EE787");
    private static final int COLOR_MARKER = Color.parseColor("#D2A8FF");
    private static final int COLOR_NUMBER = Color.parseColor("#FFA657");
    private static final int COLOR_LITERAL = Color.parseColor("#FF7B72");
    private static final int COLOR_PUNCT = Color.parseColor("#8B949E");

    public interface JsonProducer {
        org.json.JSONObject produce(WaMessageJsonSerializer.SerializationOptions options) throws Exception;
    }

    private interface JsonBody {
        void writeTo(Writer out) throws Exception;
    }

    private static String produceString(JsonProducer producer, WaMessageJsonSerializer.SerializationOptions opts) {
        try {
            return producer.produce(opts).toString(2);
        } catch (Throwable t) {
            return WaMessageJsonSerializer.errorJson(t);
        }
    }

    private WaRawJsonViewer() {}

    public static String getSaveDirectoryDisplay(Context context) {
        File primary = getPrimarySaveDir();
        if (primary != null) {
            return primary.getAbsolutePath();
        }
        File fallback = getFallbackSaveDir(context);
        return fallback != null ? fallback.getAbsolutePath() : "raw_json/";
    }

    public static void show(
            Activity activity,
            String baseTitle,
            String fileTag,
            String initialJson,
            JsonProducer producer) {
        show(activity, baseTitle, fileTag, initialJson, null, producer);
    }

    public static void show(
            Activity activity,
            String baseTitle,
            String fileTag,
            String initialJson,
            CharSequence preFormattedText,
            JsonProducer producer) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        Context themedCtx = new ContextThemeWrapper(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert);
        float d = activity.getResources().getDisplayMetrics().density;

        LinearLayout container = new LinearLayout(themedCtx);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setBackgroundColor(COLOR_BG);

        LinearLayout toolbar = new LinearLayout(themedCtx);
        toolbar.setOrientation(LinearLayout.HORIZONTAL);
        toolbar.setPadding(dp(d, 10), dp(d, 8), dp(d, 10), dp(d, 6));
        toolbar.setBackgroundColor(Color.parseColor("#161B22"));

        Button expandBtn = makeActionBtn(themedCtx, d, "Expandir", "#238636", "#FFFFFF");
        Button saveBtn = makeActionBtn(themedCtx, d, "Salvar", "#1F6FEB", "#FFFFFF");
        Button fullBtn = makeActionBtn(themedCtx, d, "Salvar 100%", "#8957E5", "#FFFFFF");
        Button copyBtn = makeActionBtn(themedCtx, d, "Copiar", "#30363D", "#E6EDF3");
        addWeightedBtn(toolbar, expandBtn, dp(d, 6));
        addWeightedBtn(toolbar, saveBtn, dp(d, 6));
        addWeightedBtn(toolbar, fullBtn, dp(d, 6));
        addWeightedBtn(toolbar, copyBtn, 0);
        container.addView(toolbar);

        TextView statusTv = new TextView(themedCtx);
        statusTv.setTextColor(Color.parseColor("#8B949E"));
        statusTv.setBackgroundColor(Color.parseColor("#161B22"));
        statusTv.setTextSize(10.5f);
        statusTv.setPadding(dp(d, 12), 0, dp(d, 12), dp(d, 6));
        container.addView(statusTv);

        ScrollView scrollView = new ScrollView(themedCtx);
        scrollView.setBackgroundColor(COLOR_BG);
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scrollView.setLayoutParams(scLp);

        TextView jsonTv = new TextView(themedCtx);
        jsonTv.setTextColor(COLOR_DEFAULT);
        jsonTv.setBackgroundColor(COLOR_BG);
        jsonTv.setTextSize(11f);
        jsonTv.setTypeface(Typeface.MONOSPACE);
        int pad = dp(d, 12);
        jsonTv.setPadding(pad, pad, pad, pad);
        jsonTv.setTextIsSelectable(true);
        scrollView.addView(jsonTv);
        container.addView(scrollView);

        final String[] currentJson = new String[] { initialJson != null ? initialJson : "{}" };
        final boolean[] isExpanded = new boolean[] { false };
        final boolean[] isLoading = new boolean[] { false };

        AlertDialog dialog = new AlertDialog.Builder(themedCtx)
                .setTitle(baseTitle)
                .setView(container)
                .setNegativeButton("Fechar", null)
                .create();

        Runnable refreshView = () -> {
            String raw = currentJson[0];
            jsonTv.setText(preFormattedText != null ? preFormattedText : buildDisplayText(raw));
            int lines = countLines(raw);
            String modeLabel = isExpanded[0] ? "Expandido (depth=8)" : "Padrão (depth=4)";
            statusTv.setText(modeLabel + " • " + raw.length() + " chars • " + lines + " linhas");
            dialog.setTitle(baseTitle + (isExpanded[0] ? " [Expandido]" : ""));
            expandBtn.setText(isExpanded[0] ? "Compactar" : "Expandir");
        };
        refreshView.run();

        Handler mainHandler = new Handler(Looper.getMainLooper());
        expandBtn.setOnClickListener(v -> {
            if (isLoading[0] || producer == null) {
                return;
            }
            final boolean targetExpanded = !isExpanded[0];
            isLoading[0] = true;
            expandBtn.setEnabled(false);
            statusTv.setText(targetExpanded
                    ? "Expandindo objetos e JSONs embutidos..."
                    : "Recalculando modo padrão...");

            new Thread(() -> {
                WaMessageJsonSerializer.SerializationOptions opts = targetExpanded
                        ? WaMessageJsonSerializer.SerializationOptions.EXPANDED
                        : WaMessageJsonSerializer.SerializationOptions.DEFAULT;
                String nextJson = produceString(producer, opts);
                CharSequence formatted = buildDisplayText(nextJson);
                mainHandler.post(() -> {
                    isLoading[0] = false;
                    expandBtn.setEnabled(true);
                    if (activity.isFinishing() || activity.isDestroyed() || !dialog.isShowing()) {
                        return;
                    }
                    isExpanded[0] = targetExpanded;
                    currentJson[0] = nextJson;
                    jsonTv.setText(formatted);
                    int lines = countLines(nextJson);
                    String modeLabel = targetExpanded ? "Expandido (depth=8)" : "Padrão (depth=4)";
                    statusTv.setText(modeLabel + " • " + nextJson.length() + " chars • " + lines + " linhas");
                    dialog.setTitle(baseTitle + (targetExpanded ? " [Expandido]" : ""));
                    expandBtn.setText(targetExpanded ? "Compactar" : "Expandir");
                });
            }, "wa-raw-json-expand").start();
        });

        saveBtn.setOnClickListener(v -> saveJsonToDedicatedDir(activity, fileTag, isExpanded[0], currentJson[0]));

        fullBtn.setOnClickListener(v -> {
            if (isLoading[0] || producer == null) {
                return;
            }
            isLoading[0] = true;
            fullBtn.setEnabled(false);
            expandBtn.setEnabled(false);
            CharSequence previousStatus = statusTv.getText();
            statusTv.setText("Gerando JSON 100% expandido (sem limite de profundidade)...");
            Context app = activity.getApplicationContext();
            // Deep object graphs recurse once per level, so the default thread stack is not enough.
            new Thread(null, () -> {
                File out = null;
                Throwable err = null;
                try {
                    org.json.JSONObject tree = producer.produce(WaMessageJsonSerializer.SerializationOptions.FULL);
                    out = writeJson(app, fileTag + "_100", w -> WaMessageJsonSerializer.writeTree(tree, w));
                } catch (Throwable t) {
                    err = t;
                }
                File saved = out;
                Throwable failure = err;
                mainHandler.post(() -> {
                    isLoading[0] = false;
                    fullBtn.setEnabled(true);
                    expandBtn.setEnabled(true);
                    if (saved != null) {
                        Toast.makeText(app, "Salvo 100% em:\n" + saved.getAbsolutePath(), Toast.LENGTH_LONG).show();
                    } else {
                        Toast.makeText(app, "Erro ao salvar JSON: " + failure, Toast.LENGTH_LONG).show();
                    }
                    if (!activity.isFinishing() && !activity.isDestroyed() && dialog.isShowing()) {
                        statusTv.setText(saved != null
                                ? "100% salvo • " + (saved.length() / 1024) + " KB • " + saved.getName()
                                : previousStatus);
                    }
                });
            }, "wa-raw-json-full", 512L * 1024 * 1024).start();
        });

        copyBtn.setOnClickListener(v -> {
            ClipboardManager cm = activity.getSystemService(ClipboardManager.class);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("wa_raw_json", currentJson[0]));
                Toast.makeText(activity, "Raw JSON copiado", Toast.LENGTH_SHORT).show();
            }
        });

        dialog.show();
    }

    public static File saveJsonToDedicatedDir(
            Context context,
            String fileTag,
            boolean expanded,
            String jsonContent) {
        try {
            String json = jsonContent != null ? jsonContent : "{}";
            File out = writeJson(context, fileTag + (expanded ? "_exp" : ""), w -> w.write(json));
            Toast.makeText(context, "Salvo em:\n" + out.getAbsolutePath(), Toast.LENGTH_LONG).show();
            return out;
        } catch (Throwable t) {
            Toast.makeText(context, "Erro ao salvar JSON: " + t.getMessage(), Toast.LENGTH_LONG).show();
            return null;
        }
    }

    /** Saves JSON text to the raw_json dir with no UI (safe off the main thread). Null on failure. */
    public static File saveJsonQuiet(Context context, String fileTag, String json) {
        try {
            String s = json != null ? json : "{}";
            return writeJson(context, fileTag, w -> w.write(s));
        } catch (Throwable t) {
            return null;
        }
    }

    /** The raw_json directory a sibling file (e.g. a copied .mp4) should go next to. Null if none usable. */
    public static File rawJsonDir(Context context) {
        for (File dir : new File[] { getPrimarySaveDir(), getFallbackSaveDir(context) }) {
            if (dir != null && (dir.isDirectory() || dir.mkdirs())) {
                return dir;
            }
        }
        return null;
    }

    /** Writes the JSON to the first usable save dir; safe off the main thread (no UI). */
    private static File writeJson(Context context, String fileTag, JsonBody body) throws Exception {
        String ts = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
        String fileName = ts + "_" + sanitizeFilename(fileTag) + ".json";

        File[] candidates = new File[] { getPrimarySaveDir(), getFallbackSaveDir(context) };
        IOException lastErr = null;
        for (File dir : candidates) {
            if (dir == null) {
                continue;
            }
            try {
                if (!dir.exists() && !dir.mkdirs()) {
                    continue;
                }
                File out = new File(dir, fileName);
                try (Writer w = new BufferedWriter(new OutputStreamWriter(
                        new FileOutputStream(out, false), StandardCharsets.UTF_8), 1 << 16)) {
                    body.writeTo(w);
                }
                return out;
            } catch (IOException e) {
                lastErr = e;
            }
        }
        throw lastErr != null ? lastErr : new IOException("sem permissão");
    }

    private static File getPrimarySaveDir() {
        File docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
        if (docs == null) {
            docs = new File("/sdcard/Documents");
        }
        return new File(docs, "WA-Harness/raw_json");
    }

    private static File getFallbackSaveDir(Context context) {
        Context host = WaRuntime.get().getHostContext();
        Context effective = host != null ? host : context;
        if (effective != null) {
            File ext = effective.getExternalFilesDir("raw_json");
            if (ext != null) {
                return ext;
            }
            return new File(effective.getFilesDir(), "wa_sandbox/raw_json");
        }
        File sandbox = WaRuntime.get().getSandboxRoot();
        return sandbox != null ? new File(sandbox, "raw_json") : null;
    }

    /**
     * Builds syntax-colored display text capped smoothly at MAX_DISPLAY_CHARS while
     * keeping the full unmodified JSON intact for Save and Copy actions.
     */
    public static CharSequence buildDisplayText(String json) {
        if (json == null || json.isEmpty()) {
            return "";
        }
        if (json.length() <= MAX_DISPLAY_CHARS) {
            return formatJsonSpannable(json);
        }
        String slice = json.substring(0, MAX_DISPLAY_CHARS)
                + "\n\n... [Exibindo 350.000 de " + json.length()
                + " chars — use Salvar ou Copiar para o JSON 100% completo]";
        return formatJsonSpannable(slice);
    }

    /**
     * Single-pass linear syntax highlighter for JSON keys, strings, markers, numbers, and literals.
     */
    public static CharSequence formatJsonSpannable(String json) {
        if (json == null || json.isEmpty()) {
            return "";
        }
        SpannableStringBuilder sb = new SpannableStringBuilder(json);
        int len = json.length();
        int i = 0;

        while (i < len) {
            char ch = json.charAt(i);
            if (ch == '"') {
                int start = i;
                i++;
                boolean escaped = false;
                while (i < len) {
                    char c = json.charAt(i);
                    if (escaped) {
                        escaped = false;
                    } else if (c == '\\') {
                        escaped = true;
                    } else if (c == '"') {
                        i++;
                        break;
                    }
                    i++;
                }
                int end = i;
                int look = end;
                while (look < len && Character.isWhitespace(json.charAt(look))) {
                    look++;
                }
                boolean isKey = look < len && json.charAt(look) == ':';
                int color;
                if (isKey) {
                    color = COLOR_KEY;
                } else if (isDiagnosticMarker(json, start + 1, end - 1)) {
                    color = COLOR_MARKER;
                } else {
                    color = COLOR_STRING;
                }
                sb.setSpan(new ForegroundColorSpan(color), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                continue;
            }

            if (ch == '-' || (ch >= '0' && ch <= '9')) {
                int start = i;
                i++;
                while (i < len) {
                    char c = json.charAt(i);
                    if ((c >= '0' && c <= '9') || c == '.' || c == 'e' || c == 'E' || c == '+' || c == '-') {
                        i++;
                    } else {
                        break;
                    }
                }
                sb.setSpan(new ForegroundColorSpan(COLOR_NUMBER), start, i, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                continue;
            }

            if (ch == 't' && json.startsWith("true", i) && isBoundary(json, i + 4)) {
                sb.setSpan(new ForegroundColorSpan(COLOR_LITERAL), i, i + 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                i += 4;
                continue;
            }
            if (ch == 'f' && json.startsWith("false", i) && isBoundary(json, i + 5)) {
                sb.setSpan(new ForegroundColorSpan(COLOR_LITERAL), i, i + 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                i += 5;
                continue;
            }
            if (ch == 'n' && json.startsWith("null", i) && isBoundary(json, i + 4)) {
                sb.setSpan(new ForegroundColorSpan(COLOR_LITERAL), i, i + 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                i += 4;
                continue;
            }

            if (ch == '{' || ch == '}' || ch == '[' || ch == ']') {
                sb.setSpan(new ForegroundColorSpan(COLOR_PUNCT), i, i + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            i++;
        }
        return sb;
    }

    private static boolean isDiagnosticMarker(String s, int from, int to) {
        if (to - from < 3 || s.charAt(from) != '<') {
            return false;
        }
        return s.startsWith("<cycle:", from)
                || s.startsWith("<ref:", from)
                || s.startsWith("<budgetReached:", from)
                || s.startsWith("<maxDepth:", from)
                || s.startsWith("<skipped:", from)
                || s.startsWith("<class:", from)
                || s.startsWith("<truncated", from)
                || s.startsWith("<error:", from);
    }

    private static boolean isBoundary(String s, int idx) {
        if (idx >= s.length()) {
            return true;
        }
        char next = s.charAt(idx);
        return !Character.isLetterOrDigit(next) && next != '_';
    }

    private static String sanitizeFilename(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "Screen";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isLetterOrDigit(c) || c == '-' || c == '_') {
                sb.append(c);
            } else {
                sb.append('_');
            }
        }
        return sb.length() > 48 ? sb.substring(0, 48) : sb.toString();
    }

    private static int countLines(String s) {
        if (s == null || s.isEmpty()) {
            return 0;
        }
        int count = 1;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == '\n') {
                count++;
            }
        }
        return count;
    }

    private static Button makeActionBtn(Context ctx, float d, String text, String bgHex, String fgHex) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(12f);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.parseColor(fgHex));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(d, 8));
        b.setBackground(bg);
        b.setPadding(dp(d, 8), dp(d, 6), dp(d, 8), dp(d, 6));
        return b;
    }

    private static void addWeightedBtn(LinearLayout row, View child, int rightMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = rightMarginPx;
        child.setLayoutParams(lp);
        row.addView(child);
    }

    private static int dp(float density, int v) {
        return Math.round(v * density);
    }
}
