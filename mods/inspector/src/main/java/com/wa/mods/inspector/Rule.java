package com.wa.mods.inspector;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * One dynamic UI rule, matched by screen + @id (or class), carrying the overrides to apply and the
 * original values they replaced (for the before/after shown in the rules screen). {@code enabled}
 * pauses a rule without deleting it.
 */
final class Rule {
    final String id;
    final String screen;
    final String resourceName;
    final String viewClass;
    boolean enabled;

    int bgColor;
    int bgTintColor;
    int textColor;
    int hintColor;
    int imageTintColor;
    float textSizeSp;
    float alpha;       // -1 = unset
    String visibility; // "", VISIBLE, INVISIBLE, GONE

    final JSONObject original; // property name -> original value string

    Rule(String screen, String resourceName, String viewClass) {
        String scr = (screen == null || screen.trim().isEmpty()) ? "*" : screen.trim();
        String res = resourceName != null ? resourceName.trim() : "";
        String cls = viewClass != null ? viewClass.trim() : "";
        this.screen = scr;
        this.resourceName = res;
        this.viewClass = cls;
        this.id = scr + "|" + (!res.isEmpty() ? "@" + res : cls);
        this.enabled = true;
        this.alpha = -1f;
        this.visibility = "";
        this.original = new JSONObject();
    }

    boolean hasAnyChange() {
        return bgColor != 0 || bgTintColor != 0 || textColor != 0 || hintColor != 0
                || imageTintColor != 0 || textSizeSp > 0f || alpha >= 0f || !visibility.isEmpty();
    }

    String target() {
        return !resourceName.isEmpty() ? "@" + resourceName : viewClass;
    }

    boolean matches(String activityShortName, String entryName, String simpleClassName) {
        if (!enabled) return false;
        if (!"*".equals(screen) && !screen.equals(activityShortName)) return false;
        if (!resourceName.isEmpty()) return resourceName.equals(entryName);
        if (Views.isGenericLayoutClass(viewClass)) return false;
        return !viewClass.isEmpty() && viewClass.equals(simpleClassName);
    }

    /** Pairs of [property label, original, new] for the rules screen; only changed properties. */
    List<String[]> changes() {
        List<String[]> out = new ArrayList<>();
        if (bgColor != 0) out.add(new String[]{"background", orig("bgColor"), Views.toHexArgb(bgColor)});
        if (bgTintColor != 0) out.add(new String[]{"backgroundTint", orig("bgTintColor"), Views.toHexArgb(bgTintColor)});
        if (textColor != 0) out.add(new String[]{"textColor", orig("textColor"), Views.toHexArgb(textColor)});
        if (hintColor != 0) out.add(new String[]{"hintColor", orig("hintColor"), Views.toHexArgb(hintColor)});
        if (imageTintColor != 0) out.add(new String[]{"imageTint", orig("imageTintColor"), Views.toHexArgb(imageTintColor)});
        if (textSizeSp > 0f) out.add(new String[]{"textSize", orig("textSizeSp"), fmtSp(textSizeSp)});
        if (alpha >= 0f) out.add(new String[]{"alpha", orig("alpha"), Math.round(alpha * 100f) + "%"});
        if (!visibility.isEmpty()) out.add(new String[]{"visibility", orig("visibility"), visibility});
        return out;
    }

    private String orig(String key) {
        return original.optString(key, "—");
    }

    private static String fmtSp(float sp) {
        return String.format(Locale.US, "%.0f sp", sp);
    }

    JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("screen", screen);
        o.put("resourceName", resourceName);
        o.put("viewClass", viewClass);
        o.put("enabled", enabled);
        if (bgColor != 0) o.put("bgColor", Views.toHexArgb(bgColor));
        if (bgTintColor != 0) o.put("bgTintColor", Views.toHexArgb(bgTintColor));
        if (textColor != 0) o.put("textColor", Views.toHexArgb(textColor));
        if (hintColor != 0) o.put("hintColor", Views.toHexArgb(hintColor));
        if (imageTintColor != 0) o.put("imageTintColor", Views.toHexArgb(imageTintColor));
        if (textSizeSp > 0f) o.put("textSizeSp", textSizeSp);
        if (alpha >= 0f) o.put("alpha", alpha);
        if (!visibility.isEmpty()) o.put("visibility", visibility);
        if (original.length() > 0) o.put("original", original);
        return o;
    }

    static Rule fromJson(JSONObject o) {
        if (o == null) return null;
        String res = o.optString("resourceName", "");
        String cls = o.optString("viewClass", "");
        if (res.isEmpty() && (cls.isEmpty() || Views.isGenericLayoutClass(cls))) return null;
        Rule r = new Rule(o.optString("screen", "*"), res, cls);
        r.enabled = o.optBoolean("enabled", true);
        r.bgColor = Views.parseColorOrZero(o.optString("bgColor", ""));
        r.bgTintColor = Views.parseColorOrZero(o.optString("bgTintColor", ""));
        r.textColor = Views.parseColorOrZero(o.optString("textColor", ""));
        r.hintColor = Views.parseColorOrZero(o.optString("hintColor", ""));
        r.imageTintColor = Views.parseColorOrZero(o.optString("imageTintColor", ""));
        r.textSizeSp = (float) o.optDouble("textSizeSp", 0.0);
        r.alpha = o.has("alpha") ? (float) o.optDouble("alpha", -1.0) : -1f;
        r.visibility = o.optString("visibility", "").toUpperCase(Locale.US);
        JSONObject orig = o.optJSONObject("original");
        if (orig != null) {
            for (java.util.Iterator<String> it = orig.keys(); it.hasNext(); ) {
                String k = it.next();
                try {
                    r.original.put(k, orig.optString(k));
                } catch (JSONException ignored) {
                }
            }
        }
        return r;
    }
}
