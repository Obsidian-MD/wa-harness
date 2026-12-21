package com.wa.mods.capture.hooks;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * One hook from a pack file. A target is either an exact class + method (all overloads unless
 * "params" lists JVM descriptors) or an "anchorString" that the method body loads with
 * const-string, optionally narrowed by "class".
 */
final class WaHookSpec {
    final String packId;
    final String channel;
    final String name;
    final String className;
    final String methodName;
    final List<String> params;
    final String anchorString;
    final boolean all;
    final boolean captureArgs;
    final boolean captureReturn;
    final boolean captureThis;
    final int stackDepth;
    final int maxDepth;
    /** "value" (default) or "protocolNode": serialize one value as a stanza tree. */
    final String format;
    /** For protocolNode: "arg0" or "return". */
    final String node;
    /** For protocolNode: only these root tags are emitted (empty = all). */
    final List<String> tags;
    /** For protocolNode: skip nodes that belong to a tree already emitted on this thread. */
    final boolean rootOnly;
    /** Event kind for protocolNode events (defaults to the hook name). */
    final String kind;

    private WaHookSpec(String packId, String channel, JSONObject hook) {
        this.packId = packId;
        this.channel = hook.optString("channel", channel);
        this.name = hook.optString("name", "hook");
        JSONObject target = hook.optJSONObject("target");
        if (target == null) target = new JSONObject();
        className = emptyToNull(target.optString("class", null));
        methodName = emptyToNull(target.optString("method", null));
        anchorString = emptyToNull(target.optString("anchorString", null));
        all = target.optBoolean("all", false);
        JSONArray p = target.optJSONArray("params");
        List<String> list = null;
        if (p != null) {
            list = new ArrayList<>();
            for (int i = 0; i < p.length(); i++) list.add(p.optString(i));
        }
        params = list == null ? null : Collections.unmodifiableList(list);
        JSONObject capture = hook.optJSONObject("capture");
        if (capture == null) capture = new JSONObject();
        captureArgs = capture.optBoolean("args", true);
        captureReturn = capture.optBoolean("return", true);
        captureThis = capture.optBoolean("this", false);
        stackDepth = capture.optInt("stack", 0);
        maxDepth = capture.optInt("maxDepth", 3);
        format = capture.optString("format", "value");
        node = capture.optString("node", "return");
        List<String> t = new ArrayList<>();
        JSONArray tagArr = capture.optJSONArray("tags");
        for (int i = 0; tagArr != null && i < tagArr.length(); i++) t.add(tagArr.optString(i));
        tags = Collections.unmodifiableList(t);
        rootOnly = capture.optBoolean("rootOnly", false);
        kind = hook.optString("kind", name);
    }

    String id() {
        return packId + "/" + name;
    }

    String describeTarget() {
        if (anchorString != null) {
            return "anchor:\"" + anchorString + "\"" + (className == null ? "" : " em " + className);
        }
        return className + "#" + methodName + (params == null ? "" : params.toString());
    }

    static List<WaHookSpec> fromPack(JSONObject pack) {
        List<WaHookSpec> out = new ArrayList<>();
        String id = pack.optString("id", "pack");
        String channel = pack.optString("channel", "method");
        JSONArray hooks = pack.optJSONArray("hooks");
        for (int i = 0; hooks != null && i < hooks.length(); i++) {
            JSONObject h = hooks.optJSONObject(i);
            if (h != null && h.optBoolean("enabled", true)) out.add(new WaHookSpec(id, channel, h));
        }
        return out;
    }

    private static String emptyToNull(String s) {
        return s == null || s.isEmpty() ? null : s;
    }
}
