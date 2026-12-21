package com.wa.mods.capture;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * One captured event. Immutable; serialized once, on the dispatcher thread, as a single JSON line.
 */
public final class WaTraceEvent {
    public final long ts;
    public final String channel;
    public final String kind;
    public final String source;
    public final String thread;
    public final Object payload;

    WaTraceEvent(String channel, String kind, String source, Object payload) {
        this.ts = System.currentTimeMillis();
        this.channel = channel;
        this.kind = kind;
        this.source = source;
        this.thread = Thread.currentThread().getName();
        this.payload = payload;
    }

    public String toJsonLine() {
        JSONObject o = new JSONObject();
        try {
            o.put("ts", ts);
            o.put("channel", channel);
            o.put("kind", kind);
            o.put("source", source == null ? JSONObject.NULL : source);
            o.put("thread", thread);
            o.put("payload", payload == null ? JSONObject.NULL : payload);
        } catch (JSONException ignored) {
        }
        return o.toString();
    }
}
