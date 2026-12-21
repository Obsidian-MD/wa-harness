package com.wa.harness.mods;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * The only thing the loader reads out of a mod or pack. Agnostic on purpose: it never looks at the
 * payload. {@code kind} is {@code "mod"} or {@code "pack"}; a mod names its {@code entry} (a dex class)
 * or {@code entrySo} (a native lib) and the pack {@code type}s it handles; a pack names its {@code type}.
 */
public final class ModManifest {
    public static final int CURRENT_API = 1;

    public final String kind;
    public final String id;
    public final String name;
    public final String version;
    public final String author;
    public final int api;
    public final String entry;
    public final String entrySo;
    public final String type;
    public final List<String> packTypes;

    private ModManifest(JSONObject j, String fallbackId) {
        kind = j.optString("kind", "mod");
        String rawId = j.optString("id", "").trim();
        id = rawId.isEmpty() ? fallbackId : rawId;
        name = j.optString("name", id);
        version = j.optString("version", "1.0.0");
        author = j.optString("author", "");
        api = j.optInt("api", 1);
        entry = j.optString("entry", "");
        entrySo = j.optString("entrySo", "");
        type = j.optString("type", "");
        packTypes = new ArrayList<>();
        JSONArray arr = j.optJSONArray("packTypes");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String t = arr.optString(i, "").trim();
                if (!t.isEmpty()) packTypes.add(t);
            }
        }
    }

    public static ModManifest parse(String json, String fallbackId) throws JSONException {
        return new ModManifest(new JSONObject(json), fallbackId);
    }

    public boolean isPack() {
        return "pack".equals(kind);
    }

    public boolean handles(String packType) {
        return packTypes.contains(packType);
    }
}
