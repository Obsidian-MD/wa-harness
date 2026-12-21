package com.wa.mods.capture;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Parsed trace.json (in the mod's data dir). A missing or unreadable file means capture is off.
 * Unknown sections stay available through {@link #section(String)}, so new capture fronts
 * can read their own options without changes here.
 */
public final class WaTraceConfig {
    public static final WaTraceConfig DISABLED = new WaTraceConfig(new JSONObject());

    public final boolean enabled;
    public final Map<String, Boolean> channels;
    /** Cap for all event files together; rotation splits it across {@link #fileCount} files. */
    public final int fileTotalMb;
    /** Cap for the bot avatar folder (videos + JSON); the oldest files go first. */
    public final int botAvatarMaxMb;
    public final int fileCount;
    public final boolean fileSink;
    public final int ringEvents;
    public final boolean logcat;
    public final int queueSize;
    public final JSONArray filters;
    private final JSONObject raw;

    WaTraceConfig(JSONObject json) {
        raw = json;
        enabled = json.optBoolean("enabled", false);
        Map<String, Boolean> map = new LinkedHashMap<>();
        JSONObject ch = json.optJSONObject("channels");
        if (ch != null) {
            JSONArray names = ch.names();
            for (int i = 0; names != null && i < names.length(); i++) {
                String name = names.optString(i);
                map.put(name, ch.optBoolean(name, false));
            }
        }
        channels = Collections.unmodifiableMap(map);
        JSONObject sinks = json.optJSONObject("sinks");
        if (sinks == null) sinks = new JSONObject();
        JSONObject file = sinks.optJSONObject("file");
        fileSink = file != null || !sinks.has("file");
        fileTotalMb = file == null ? 64 : file.optInt("totalMb", 64);
        fileCount = file == null ? 4 : file.optInt("files", 4);
        JSONObject ring = sinks.optJSONObject("ring");
        ringEvents = ring == null ? 2000 : ring.optInt("events", 2000);
        logcat = sinks.optBoolean("logcat", false);
        queueSize = json.optInt("queueSize", 8192);
        JSONObject bot = json.optJSONObject("botavatar");
        botAvatarMaxMb = bot == null ? 256 : bot.optInt("maxMb", 256);
        JSONArray f = json.optJSONArray("filters");
        filters = f == null ? new JSONArray() : f;
    }

    public boolean channelOn(String channel) {
        if (!enabled) return false;
        Boolean on = channels.get(channel);
        if (on != null) return on;
        Boolean all = channels.get("*");
        return all != null && all;
    }

    public JSONObject section(String name) {
        JSONObject s = raw.optJSONObject(name);
        return s == null ? new JSONObject() : s;
    }

    public JSONObject toJson() {
        return raw;
    }
}
