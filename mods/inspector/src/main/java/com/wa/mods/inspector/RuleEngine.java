package com.wa.mods.inspector;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Holds the inspector's rules: the user's own (editable, persisted to {@code data/rules.json}) plus
 * read-only rules from enabled {@code wa.inspector.rules} packs. Applies them to live view trees.
 */
final class RuleEngine {
    private static final Object LOCK = new Object();
    private static volatile List<Rule> userRules = Collections.emptyList();
    private static volatile List<Rule> packRules = Collections.emptyList();
    private static volatile List<Rule> combined = Collections.emptyList();

    private RuleEngine() {}

    static List<Rule> userRules() {
        return userRules;
    }

    static List<Rule> allRules() {
        return combined;
    }

    static boolean hasRules() {
        return !combined.isEmpty();
    }

    static int activeCountForScreen(String screen) {
        int n = 0;
        for (Rule r : combined) {
            if (r.enabled && ("*".equals(r.screen) || r.screen.equals(screen))) n++;
        }
        return n;
    }

    static void loadUser(File dataDir) {
        userRules = Collections.unmodifiableList(readRules(new File(dataDir, "rules.json")));
        rebuild();
    }

    static void setPackRules(List<File> packRuleFiles) {
        List<Rule> all = new ArrayList<>();
        for (File f : packRuleFiles) all.addAll(readRules(f));
        packRules = Collections.unmodifiableList(all);
        rebuild();
    }

    private static void rebuild() {
        List<Rule> all = new ArrayList<>(packRules);
        all.addAll(userRules);
        combined = Collections.unmodifiableList(all);
    }

    static void upsert(Rule rule, File dataDir) {
        synchronized (LOCK) {
            List<Rule> updated = new ArrayList<>();
            boolean replaced = false;
            for (Rule r : userRules) {
                if (r.id.equals(rule.id)) {
                    updated.add(rule);
                    replaced = true;
                } else {
                    updated.add(r);
                }
            }
            if (!replaced) updated.add(rule);
            userRules = Collections.unmodifiableList(updated);
            rebuild();
            writeRules(new File(dataDir, "rules.json"), userRules);
        }
    }

    static void setEnabled(String id, boolean enabled, File dataDir) {
        synchronized (LOCK) {
            for (Rule r : userRules) {
                if (r.id.equals(id)) r.enabled = enabled;
            }
            rebuild();
            writeRules(new File(dataDir, "rules.json"), userRules);
        }
    }

    static void remove(String id, File dataDir) {
        synchronized (LOCK) {
            List<Rule> updated = new ArrayList<>();
            for (Rule r : userRules) if (!r.id.equals(id)) updated.add(r);
            userRules = Collections.unmodifiableList(updated);
            rebuild();
            writeRules(new File(dataDir, "rules.json"), userRules);
        }
    }

    static void clearUser(File dataDir) {
        synchronized (LOCK) {
            userRules = Collections.emptyList();
            rebuild();
            writeRules(new File(dataDir, "rules.json"), userRules);
        }
    }

    static Rule find(String id) {
        for (Rule r : combined) if (r.id.equals(id)) return r;
        return null;
    }

    /** The enabled rule that applies to this view on this screen, if any. */
    static Rule ruleFor(String screen, View view) {
        String res = Views.resEntryName(view), cls = view.getClass().getSimpleName();
        for (Rule r : combined) if (r.matches(screen, res, cls)) return r;
        return null;
    }

    /** The colors a rule sets, for the swatches next to it. */
    static List<Integer> colorsOf(Rule r) {
        List<Integer> out = new java.util.ArrayList<>();
        for (int c : new int[]{r.textColor, r.bgColor, r.bgTintColor, r.imageTintColor, r.hintColor}) {
            if (c != 0) out.add(c);
        }
        return out;
    }

    // --- application ---

    static void applyToActivity(Activity activity) {
        if (activity == null || activity.getWindow() == null) return;
        View decor = activity.getWindow().getDecorView();
        if (decor != null && !combined.isEmpty()) {
            final View root = decor;
            decor.post(() -> applyToTree(activity.getClass().getSimpleName(), root));
        }
    }

    static void applyToTree(String screen, View root) {
        if (root == null || combined.isEmpty()) return;
        applyRecursive(screen == null || screen.isEmpty() ? "*" : screen, root);
    }

    private static void applyRecursive(String screen, View view) {
        if (view == null) return;
        Object tag = view.getTag();
        if (tag instanceof String && ((String) tag).startsWith(Views.OVERLAY_TAG)) return;
        String resName = Views.resEntryName(view);
        String cls = view.getClass().getSimpleName();
        for (Rule r : combined) {
            if (r.matches(screen, resName, cls)) applyRule(view, r);
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) applyRecursive(screen, vg.getChildAt(i));
        }
    }

    static void applyRule(View view, Rule r) {
        if (view == null || r == null || !r.enabled) return;
        if (r.bgColor != 0) view.setBackgroundColor(r.bgColor);
        if (r.bgTintColor != 0) {
            view.setBackgroundTintMode(PorterDuff.Mode.SRC_IN);
            view.setBackgroundTintList(ColorStateList.valueOf(r.bgTintColor));
        }
        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            if (r.textColor != 0) tv.setTextColor(r.textColor);
            if (r.hintColor != 0) tv.setHintTextColor(r.hintColor);
            if (r.textSizeSp > 0f) tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, r.textSizeSp);
        }
        if (view instanceof ImageView && r.imageTintColor != 0) {
            ((ImageView) view).setImageTintList(ColorStateList.valueOf(r.imageTintColor));
        }
        if (r.alpha >= 0f) view.setAlpha(r.alpha);
        if ("VISIBLE".equals(r.visibility)) view.setVisibility(View.VISIBLE);
        else if ("INVISIBLE".equals(r.visibility)) view.setVisibility(View.INVISIBLE);
        else if ("GONE".equals(r.visibility)) view.setVisibility(View.GONE);
    }

    // --- io ---

    static List<Rule> readRules(File file) {
        List<Rule> out = new ArrayList<>();
        if (!file.isFile()) return out;
        try {
            JSONObject root = new JSONObject(readUtf8(file));
            JSONArray arr = root.optJSONArray("rules");
            if (arr == null) arr = root.optJSONArray("dynamicRules");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    Rule r = Rule.fromJson(arr.optJSONObject(i));
                    if (r != null) out.add(r);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    static void writeRules(File file, List<Rule> rules) {
        try {
            JSONArray arr = new JSONArray();
            for (Rule r : rules) arr.put(r.toJson());
            JSONObject root = new JSONObject();
            root.put("rules", arr);
            File parent = file.getParentFile();
            if (parent != null) //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            try (FileOutputStream fos = new FileOutputStream(file, false)) {
                fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static String readUtf8(File file) throws Exception {
        try (FileInputStream fis = new FileInputStream(file); ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toString("UTF-8");
        }
    }
}
