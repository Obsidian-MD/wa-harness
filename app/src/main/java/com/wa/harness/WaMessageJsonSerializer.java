package com.wa.harness;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.AssetManager;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Rect;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ImageView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.File;
import java.io.Writer;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/**
 * Serializes selected WhatsApp messages, active Status models, or full-screen
 * snapshots (Intent, Theme, Fragments, all Activity fields, and View hierarchy) into JSON.
 */
public final class WaMessageJsonSerializer {
    public static final class SerializationOptions {
        public static final SerializationOptions DEFAULT =
                new SerializationOptions(false, 4, 64, 4096, false, 700, 2500);
        public static final SerializationOptions EXPANDED =
                new SerializationOptions(true, 8, 256, 16384, true, 1800, 8000);
        /** No depth, item, byte, view-node or object limits; cycles and repeats still end as <cycle>/<ref>. */
        public static final SerializationOptions FULL =
                new SerializationOptions(true, 1_000_000, Integer.MAX_VALUE, Integer.MAX_VALUE, true,
                        Integer.MAX_VALUE, Integer.MAX_VALUE);

        public final boolean expanded;
        public final int maxDepth;
        public final int maxCollectionItems;
        public final int maxBytePreview;
        public final boolean parseEmbeddedJsonStrings;
        public final int maxViewNodes;
        public final int maxSerializedObjects;

        public SerializationOptions(
                boolean expanded,
                int maxDepth,
                int maxCollectionItems,
                int maxBytePreview,
                boolean parseEmbeddedJsonStrings,
                int maxViewNodes,
                int maxSerializedObjects) {
            this.expanded = expanded;
            this.maxDepth = maxDepth;
            this.maxCollectionItems = maxCollectionItems;
            this.maxBytePreview = maxBytePreview;
            this.parseEmbeddedJsonStrings = parseEmbeddedJsonStrings;
            this.maxViewNodes = maxViewNodes;
            this.maxSerializedObjects = maxSerializedObjects;
        }
    }

    private static final class SerializationState {
        final SerializationOptions opts;
        final IdentityHashMap<Object, Boolean> activeStack = new IdentityHashMap<>();
        final IdentityHashMap<Object, Boolean> seenObjects = new IdentityHashMap<>();
        int serializedObjects = 0;

        SerializationState(SerializationOptions opts) {
            this.opts = opts != null ? opts : SerializationOptions.DEFAULT;
        }
    }

    private static final String[] COMPANION_TABLES = {
            "message_text",
            "message_quoted",
            "message_media",
            "message_add_on",
            "message_mentions",
            "message_newsletter",
            "message_status_psa_campaign"
    };

    private static final String[] STATUS_TABLES = {
            "status",
            "status_list"
    };

    private WaMessageJsonSerializer() {}

    public static boolean isLikelyFMessage(Object candidate) {
        if (candidate == null || isSkippedFrameworkObject(candidate)
                || candidate instanceof Class<?>
                || candidate instanceof CharSequence
                || candidate instanceof Number
                || candidate instanceof Boolean
                || candidate instanceof Collection<?>
                || candidate instanceof Map<?, ?>) {
            return false;
        }
        String clsName = candidate.getClass().getName();
        if (clsName.startsWith("android.") || clsName.startsWith("androidx.")
                || clsName.startsWith("java.") || clsName.startsWith("kotlin.")) {
            return false;
        }
        SummaryInfo info = extractSummary(candidate);
        return info.keyId != null
                && !info.keyId.isEmpty()
                && info.remoteJid != null
                && info.remoteJid.contains("@")
                && info.timestamp > 1_400_000_000_000L;
    }

    public static String serializeSelection(Collection<?> selectedMessages, File sandboxRoot) {
        return serializeSelection(selectedMessages, sandboxRoot, SerializationOptions.DEFAULT);
    }

    public static String serializeSelection(
            Collection<?> selectedMessages,
            File sandboxRoot,
            SerializationOptions opts) {
        try {
            return buildSelection(selectedMessages, sandboxRoot, opts).toString(2);
        } catch (Throwable t) {
            return errorJson(t);
        }
    }

    public static JSONObject buildSelection(
            Collection<?> selectedMessages,
            File sandboxRoot,
            SerializationOptions opts) throws Exception {
        SerializationOptions effOpts = opts != null ? opts : SerializationOptions.DEFAULT;
        JSONObject root = new JSONObject();
        root.put("capturedAt", isoUtcNow());
        root.put("mode", "selection");
        root.put("expanded", effOpts.expanded);
        root.put("selectedCount", selectedMessages != null ? selectedMessages.size() : 0);

        JSONArray arr = new JSONArray();
        if (selectedMessages != null) {
            SQLiteDatabase db = openMsgstoreReadOnly(sandboxRoot);
            try {
                for (Object msg : selectedMessages) {
                    if (msg != null) {
                        arr.put(serializeSingleMessage(msg, db, effOpts));
                    }
                }
            } finally {
                if (db != null) {
                    db.close();
                }
            }
        }
        root.put("messages", arr);
        return root;
    }

    public static String serializeFullActivity(
            Activity activity,
            File sandboxRoot,
            SerializationOptions opts) {
        JSONObject viewTree = captureViewHierarchy(activity, (opts != null ? opts : SerializationOptions.DEFAULT).maxViewNodes);
        return serializeFullActivity(activity, viewTree, sandboxRoot, opts);
    }

    public static String serializeFullActivity(
            Activity activity,
            JSONObject preCapturedViewHierarchy,
            File sandboxRoot,
            SerializationOptions opts) {
        try {
            return buildFullActivity(activity, preCapturedViewHierarchy, sandboxRoot, opts).toString(2);
        } catch (Throwable t) {
            return errorJson(t);
        }
    }

    public static JSONObject buildFullActivity(
            Activity activity,
            JSONObject preCapturedViewHierarchy,
            File sandboxRoot,
            SerializationOptions opts) throws Exception {
        SerializationOptions effOpts = opts != null ? opts : SerializationOptions.DEFAULT;
        JSONObject root = new JSONObject();
        root.put("capturedAt", isoUtcNow());
        root.put("mode", "full_screen");
        root.put("expanded", effOpts.expanded);
        if (activity == null) {
            root.put("error", "Activity nula");
            return root;
        }

        root.put("activityClass", activity.getClass().getName());
        JSONArray supers = new JSONArray();
        for (Class<?> c = activity.getClass().getSuperclass(); c != null && c != Object.class; c = c.getSuperclass()) {
            supers.put(c.getName());
        }
        root.put("superclasses", supers);

        SerializationState state = new SerializationState(effOpts);
        state.seenObjects.put(activity, Boolean.TRUE);
        state.activeStack.put(activity, Boolean.TRUE);

        Intent intent = activity.getIntent();
        root.put("intent", serializeIntent(intent, state));
        root.put("theme", captureThemeInfo(activity, sandboxRoot, state));

        String intentJid = intent != null ? intent.getStringExtra("jid") : null;
        if (intentJid != null && !intentJid.isEmpty()) {
            SQLiteDatabase db = openMsgstoreReadOnly(sandboxRoot);
            if (db != null) {
                try {
                    attachChatRowByJid(root, db, intentJid);
                } finally {
                    db.close();
                }
            }
        }

        root.put("fragments", serializeAllFragments(activity, state));
        root.put("activityFields", serializeActivityFields(activity, state));
        root.put("viewHierarchy", preCapturedViewHierarchy != null
                ? preCapturedViewHierarchy
                : JSONObject.NULL);
        return root;
    }

    public static String errorJson(Throwable t) {
        return "{\"error\":\"" + String.valueOf(t).replace("\"", "'") + "\"}";
    }

    /** Past this nesting the indent stops growing, or a 500-level graph becomes mostly spaces. */
    private static final int MAX_INDENT_LEVELS = 40;

    /** Streams an org.json tree to {@code out}, indented with a capped width, so a huge tree never becomes one String. */
    public static void writeTree(Object node, Writer out) throws Exception {
        writeNode(out, node, 0);
        out.write('\n');
        out.flush();
    }

    private static void newline(Writer w, int depth) throws Exception {
        w.write('\n');
        for (int i = Math.min(depth, MAX_INDENT_LEVELS); i > 0; i--) {
            w.write("  ");
        }
    }

    private static void writeNode(Writer w, Object node, int depth) throws Exception {
        if (node == null || node == JSONObject.NULL) {
            w.write("null");
        } else if (node instanceof JSONObject) {
            JSONObject o = (JSONObject) node;
            if (o.length() == 0) {
                w.write("{}");
                return;
            }
            w.write('{');
            boolean first = true;
            for (Iterator<String> it = o.keys(); it.hasNext(); ) {
                String k = it.next();
                if (!first) {
                    w.write(',');
                }
                first = false;
                newline(w, depth + 1);
                w.write(JSONObject.quote(k));
                w.write(": ");
                writeNode(w, o.opt(k), depth + 1);
            }
            newline(w, depth);
            w.write('}');
        } else if (node instanceof JSONArray) {
            JSONArray a = (JSONArray) node;
            if (a.length() == 0) {
                w.write("[]");
                return;
            }
            w.write('[');
            for (int i = 0; i < a.length(); i++) {
                if (i > 0) {
                    w.write(',');
                }
                newline(w, depth + 1);
                writeNode(w, a.opt(i), depth + 1);
            }
            newline(w, depth);
            w.write(']');
        } else if (node instanceof Boolean) {
            w.write(node.toString());
        } else if (node instanceof Number && isFinite((Number) node)) {
            w.write(JSONObject.numberToString((Number) node));
        } else {
            w.write(JSONObject.quote(String.valueOf(node)));
        }
    }

    private static boolean isFinite(Number n) {
        double v = n.doubleValue();
        return !Double.isNaN(v) && !Double.isInfinite(v);
    }

    public static JSONObject captureViewHierarchy(Activity activity, int maxNodes) {
        if (activity == null || activity.getWindow() == null || activity.getWindow().getDecorView() == null) {
            return null;
        }
        try {
            int[] counter = new int[] { 0 };
            return captureViewNode(activity.getWindow().getDecorView(), counter, Math.max(200, maxNodes));
        } catch (Throwable t) {
            try {
                return new JSONObject().put("error", t.toString());
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static JSONObject captureViewNode(View view, int[] counter, int maxNodes) throws Exception {
        if (view == null) {
            return null;
        }
        Object tag = view.getTag();
        if (WaViews.OVERLAY_TAG.equals(tag)
                || WaCompanionHttpServer.QR_BANNER_TAG.equals(tag)) {
            return null;
        }
        if (counter[0] >= maxNodes) {
            return new JSONObject().put("_truncated", "maxViewNodes=" + maxNodes);
        }
        counter[0]++;

        JSONObject node = new JSONObject();
        String resName = WaViews.getResourceEntryNameSafe(view);
        if (!resName.isEmpty()) {
            node.put("id", "@" + resName);
        } else if (view.getId() != View.NO_ID && view.getId() != 0) {
            node.put("id", String.format(Locale.US, "0x%08x", view.getId()));
        }
        node.put("class", view.getClass().getName());

        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        node.put("bounds", "[" + loc[0] + "," + loc[1] + "][" + (loc[0] + view.getWidth()) + "," + (loc[1] + view.getHeight()) + "]");
        node.put("width", view.getWidth());
        node.put("height", view.getHeight());
        int vis = view.getVisibility();
        node.put("visibility", vis == View.VISIBLE ? "VISIBLE" : (vis == View.INVISIBLE ? "INVISIBLE" : "GONE"));
        if (view.getAlpha() < 0.999f) {
            node.put("alpha", view.getAlpha());
        }
        if (view.isClickable()) node.put("clickable", true);
        if (view.isSelected()) node.put("selected", true);
        if (view.isActivated()) node.put("activated", true);

        if (view instanceof TextView) {
            TextView tv = (TextView) view;
            CharSequence txt = tv.getText();
            if (txt != null && txt.length() > 0) {
                String s = txt.toString();
                node.put("text", s.length() > 300 ? s.substring(0, 300) + "..." : s);
            }
            CharSequence hint = tv.getHint();
            if (hint != null && hint.length() > 0) {
                node.put("hint", hint.toString());
            }
            node.put("textColor", WaViews.toHexArgb(tv.getCurrentTextColor()));
            float density = view.getResources().getDisplayMetrics().density;
            if (density > 0f) {
                node.put("textSizeSp", Math.round((tv.getTextSize() / density) * 10f) / 10f);
            }
        }
        CharSequence cd = view.getContentDescription();
        if (cd != null && cd.length() > 0) {
            node.put("contentDesc", cd.toString());
        }
        Drawable bg = view.getBackground();
        if (bg instanceof ColorDrawable) {
            node.put("bgColor", WaViews.toHexArgb(((ColorDrawable) bg).getColor()));
        } else if (bg != null) {
            node.put("bgDrawable", bg.getClass().getName());
        }
        ColorStateList bgTint = view.getBackgroundTintList();
        if (bgTint != null) {
            node.put("bgTint", WaViews.toHexArgb(bgTint.getDefaultColor()));
        }
        if (view instanceof ImageView) {
            ColorStateList imgTint = ((ImageView) view).getImageTintList();
            if (imgTint != null) {
                node.put("imageTint", WaViews.toHexArgb(imgTint.getDefaultColor()));
            }
        }
        if (tag != null) {
            node.put("tagClass", tag.getClass().getName());
        }

        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            if (vg.getChildCount() > 0) {
                JSONArray children = new JSONArray();
                for (int i = 0; i < vg.getChildCount(); i++) {
                    JSONObject childJson = captureViewNode(vg.getChildAt(i), counter, maxNodes);
                    if (childJson != null) {
                        children.put(childJson);
                    }
                    if (counter[0] >= maxNodes) {
                        break;
                    }
                }
                node.put("children", children);
            }
        }
        return node;
    }

    private static JSONObject serializeIntent(
            Intent intent,
            SerializationState state) throws Exception {
        JSONObject out = new JSONObject();
        if (intent == null) {
            return out;
        }
        out.put("action", intent.getAction() != null ? intent.getAction() : JSONObject.NULL);
        out.put("data", intent.getDataString() != null ? intent.getDataString() : JSONObject.NULL);
        out.put("type", intent.getType() != null ? intent.getType() : JSONObject.NULL);
        out.put("flags", String.format(Locale.US, "0x%08x", intent.getFlags()));
        out.put("component", intent.getComponent() != null ? intent.getComponent().flattenToShortString() : JSONObject.NULL);
        Bundle extras = intent.getExtras();
        if (extras != null) {
            out.put("extras", serializeBundle(extras, 0, state));
        }
        return out;
    }

    private static JSONObject serializeBundle(
            Bundle bundle,
            int depth,
            SerializationState state) throws Exception {
        JSONObject out = new JSONObject();
        if (bundle == null) {
            return out;
        }
        try {
            ClassLoader waCl = WaRuntime.get().getWaClassLoader();
            if (waCl != null) {
                bundle.setClassLoader(waCl);
            }
            for (String key : bundle.keySet()) {
                try {
                    Object val = bundle.get(key);
                    out.put(key, serializeValue(val, depth + 1, state));
                } catch (Throwable t) {
                    out.put(key, "<bundleError:" + t.getClass().getSimpleName() + ">");
                }
            }
        } catch (Throwable t) {
            out.put("_bundleReadError", t.toString());
        }
        return out;
    }

    private static JSONObject captureThemeInfo(
            Activity activity,
            File sandboxRoot,
            SerializationState state) throws Exception {
        JSONObject theme = new JSONObject();
        if (sandboxRoot != null) {
            try {
                theme.put("waHarnessThemeJson", WaModPackageManager.loadThemeJson(sandboxRoot));
            } catch (Throwable ignored) {
            }
        }
        theme.put("dynamicRulesCount", 0);
        Window w = activity.getWindow();
        if (w != null) {
            JSONObject winJson = new JSONObject();
            winJson.put("statusBarColor", WaViews.toHexArgb(w.getStatusBarColor()));
            winJson.put("navigationBarColor", WaViews.toHexArgb(w.getNavigationBarColor()));
            View decor = w.getDecorView();
            if (decor != null && decor.getBackground() instanceof ColorDrawable) {
                winJson.put("decorBgColor",
                        WaViews.toHexArgb(((ColorDrawable) decor.getBackground()).getColor()));
            }
            theme.put("window", winJson);
        }
        return theme;
    }

    private static void attachChatRowByJid(JSONObject root, SQLiteDatabase db, String jid) {
        try (Cursor c = db.rawQuery(
                "SELECT c.*, j.raw_string AS _jid_raw FROM chat c "
                        + "LEFT JOIN jid j ON c.jid_row_id = j._id WHERE j.raw_string = ? LIMIT 1",
                new String[] { jid })) {
            if (c.moveToFirst()) {
                root.put("msgstoreChat", cursorRowToJson(c));
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONArray serializeAllFragments(
            Activity activity,
            SerializationState state) throws Exception {
        JSONArray out = new JSONArray();
        List<Object> frags = WaMessageInspectorHook.collectAllSupportFragments(activity);
        int limit = Math.min(frags.size(), 32);
        for (int i = 0; i < limit; i++) {
            Object frag = frags.get(i);
            if (frag == null) {
                continue;
            }
            JSONObject fJson = new JSONObject();
            fJson.put("_class", frag.getClass().getName());
            Object tagVal = WaMessageInspectorHook.readFieldInHierarchyPublic(frag, "mTag");
            if (tagVal != null) fJson.put("mTag", tagVal);
            Object visHint = WaMessageInspectorHook.readFieldInHierarchyPublic(frag, "mUserVisibleHint");
            if (visHint instanceof Boolean) fJson.put("mUserVisibleHint", visHint);
            Object viewObj = WaMessageInspectorHook.readFieldInHierarchyPublic(frag, "mView");
            if (viewObj instanceof View) {
                String res = WaViews.getResourceEntryNameSafe((View) viewObj);
                fJson.put("rootView", res.isEmpty() ? viewObj.getClass().getSimpleName() : "@" + res);
            }
            state.seenObjects.put(frag, Boolean.TRUE);
            state.activeStack.put(frag, Boolean.TRUE);
            try {
                fJson.put("fields", serializeObject(frag, 0, state));
            } finally {
                state.activeStack.remove(frag);
            }
            out.put(fJson);
        }
        return out;
    }

    private static JSONObject serializeActivityFields(
            Activity activity,
            SerializationState state) throws Exception {
        JSONObject out = new JSONObject();
        out.put("_class", activity.getClass().getName());
        for (Class<?> c = activity.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String owner = c.getName();
            if (owner.startsWith("android.") || owner.startsWith("androidx.") || owner.startsWith("java.")) {
                continue;
            }
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                String key = c == activity.getClass()
                        ? field.getName()
                        : c.getSimpleName() + "." + field.getName();
                try {
                    field.setAccessible(true);
                    Object val = field.get(activity);
                    out.put(key, serializeValue(val, 1, state));
                } catch (Throwable t) {
                    out.put(key, "<error:" + t.getClass().getSimpleName() + ">");
                }
            }
        }
        return out;
    }

    private static JSONObject serializeSingleMessage(
            Object msg,
            SQLiteDatabase db,
            SerializationOptions opts) throws Exception {
        JSONObject entry = new JSONObject();
        entry.put("javaClass", msg.getClass().getName());

        SummaryInfo summary = extractSummary(msg);
        JSONObject summaryJson = new JSONObject();
        summaryJson.put("keyId", summary.keyId != null ? summary.keyId : JSONObject.NULL);
        summaryJson.put("remoteJid", summary.remoteJid != null ? summary.remoteJid : JSONObject.NULL);
        summaryJson.put("fromMe", summary.fromMe != null ? summary.fromMe : JSONObject.NULL);
        summaryJson.put("timestamp", summary.timestamp > 0 ? summary.timestamp : JSONObject.NULL);
        summaryJson.put("messageType", summary.messageType >= 0 ? summary.messageType : JSONObject.NULL);
        entry.put("summary", summaryJson);

        // Place SQLite rows right after summary so they remain easily visible without scrolling past maps.
        if (db != null && summary.keyId != null && !summary.keyId.isEmpty()) {
            attachMsgstoreData(entry, db, summary.keyId);
        } else if (db == null) {
            entry.put("msgstoreRow", JSONObject.NULL);
            entry.put("msgstoreNote", "msgstore.db nao encontrado ou indisponivel");
        }

        SerializationState state = new SerializationState(opts);
        state.seenObjects.put(msg, Boolean.TRUE);
        state.activeStack.put(msg, Boolean.TRUE);
        try {
            entry.put("inMemoryFields", serializeObject(msg, 0, state));
        } finally {
            state.activeStack.remove(msg);
        }
        return entry;
    }

    private static void attachMsgstoreData(JSONObject entry, SQLiteDatabase db, String keyId) {
        try {
            boolean foundMain = false;
            try (Cursor c = db.rawQuery("SELECT * FROM message WHERE key_id = ? LIMIT 1", new String[] { keyId })) {
                if (c.moveToFirst()) {
                    foundMain = true;
                    JSONObject row = cursorRowToJson(c);
                    entry.put("msgstoreRow", row);

                    long rowId = row.optLong("_id", -1L);
                    if (rowId > 0) {
                        JSONObject related = new JSONObject();
                        for (String table : COMPANION_TABLES) {
                            JSONArray rows = queryCompanionTable(db, table, "message_row_id", rowId);
                            if (rows != null && rows.length() > 0) {
                                related.put(table, rows);
                            }
                        }
                        if (related.length() > 0) {
                            entry.put("msgstoreRelated", related);
                        }
                    }
                }
            }
            if (!foundMain) {
                entry.put("msgstoreRow", JSONObject.NULL);
                JSONObject statusMatches = new JSONObject();
                for (String table : STATUS_TABLES) {
                    JSONArray rows = queryTableByKey(db, table, keyId);
                    if (rows != null && rows.length() > 0) {
                        statusMatches.put(table, rows);
                    }
                }
                if (statusMatches.length() > 0) {
                    entry.put("msgstoreStatusRows", statusMatches);
                }
            }
        } catch (Throwable t) {
            try {
                entry.put("msgstoreError", t.toString());
            } catch (Throwable ignored) {
            }
        }
    }

    private static JSONArray queryCompanionTable(SQLiteDatabase db, String table, String col, long rowId) {
        try (Cursor c = db.rawQuery(
                "SELECT * FROM " + table + " WHERE " + col + " = ? LIMIT 5",
                new String[] { String.valueOf(rowId) })) {
            JSONArray out = new JSONArray();
            while (c.moveToNext()) {
                out.put(cursorRowToJson(c));
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONArray queryTableByKey(SQLiteDatabase db, String table, String keyId) {
        try (Cursor c = db.rawQuery(
                "SELECT * FROM " + table + " WHERE key_id = ? LIMIT 5",
                new String[] { keyId })) {
            JSONArray out = new JSONArray();
            while (c.moveToNext()) {
                out.put(cursorRowToJson(c));
            }
            return out;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONObject cursorRowToJson(Cursor c) throws Exception {
        JSONObject obj = new JSONObject();
        int cols = c.getColumnCount();
        for (int i = 0; i < cols; i++) {
            String name = c.getColumnName(i);
            switch (c.getType(i)) {
                case Cursor.FIELD_TYPE_NULL:
                    obj.put(name, JSONObject.NULL);
                    break;
                case Cursor.FIELD_TYPE_INTEGER:
                    obj.put(name, c.getLong(i));
                    break;
                case Cursor.FIELD_TYPE_FLOAT:
                    obj.put(name, c.getDouble(i));
                    break;
                case Cursor.FIELD_TYPE_STRING:
                    obj.put(name, c.getString(i));
                    break;
                case Cursor.FIELD_TYPE_BLOB:
                    obj.put(name, encodeBytes(c.getBlob(i), SerializationOptions.DEFAULT));
                    break;
                default:
                    obj.put(name, JSONObject.NULL);
                    break;
            }
        }
        return obj;
    }

    private static SQLiteDatabase openMsgstoreReadOnly(File sandboxRoot) {
        if (sandboxRoot == null) {
            return null;
        }
        File dbFile = new File(sandboxRoot, "databases/msgstore.db");
        if (!dbFile.isFile()) {
            return null;
        }
        try {
            return SQLiteDatabase.openDatabase(
                    dbFile.getAbsolutePath(),
                    null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** Serializes any object graph (fields, collections, embedded JSON) with the given options. */
    public static Object buildValue(Object value, SerializationOptions opts) throws Exception {
        SerializationState state = new SerializationState(opts != null ? opts : SerializationOptions.EXPANDED);
        return serializeValue(value, 0, state);
    }

    private static Object serializeValue(
            Object value,
            int depth,
            SerializationState state) throws Exception {
        if (value == null) {
            return JSONObject.NULL;
        }
        // Always inline real org.json.JSONObject / JSONArray completely regardless of depth or budget
        // so structured JSON fields (like GenAI/ViewModel responses) are never truncated as <maxDepth:...>.
        if (value instanceof JSONObject) {
            return cloneJsonObject((JSONObject) value, 0);
        }
        if (value instanceof JSONArray) {
            return cloneJsonArray((JSONArray) value, 0);
        }
        if (value instanceof Boolean || value instanceof Number) {
            return value;
        }
        if (value instanceof String) {
            String str = (String) value;
            if (state.opts.parseEmbeddedJsonStrings && looksLikeJsonContainer(str)) {
                Object parsed = tryParseEmbeddedJson(str);
                if (parsed != null) {
                    return parsed;
                }
            }
            return str;
        }
        if (value instanceof Character || value instanceof Enum<?>) {
            return value.toString();
        }
        if (value instanceof CharSequence) {
            return value.toString();
        }
        if (value instanceof Class<?>) {
            return "<class:" + ((Class<?>) value).getName() + ">";
        }
        if (value instanceof byte[]) {
            return encodeBytes((byte[]) value, state.opts);
        }
        if (value instanceof Bundle) {
            return depth >= state.opts.maxDepth + 2
                    ? "<maxDepth:Bundle>"
                    : serializeBundle((Bundle) value, depth, state);
        }
        if (isSkippedFrameworkObject(value)) {
            return "<skipped:" + value.getClass().getSimpleName() + ">";
        }
        if (state.activeStack.containsKey(value)) {
            return "<cycle:" + value.getClass().getSimpleName() + ">";
        }
        if (state.seenObjects.containsKey(value)) {
            return "<ref:" + value.getClass().getSimpleName()
                    + "@" + Integer.toHexString(System.identityHashCode(value)) + ">";
        }
        if (depth >= state.opts.maxDepth) {
            return "<maxDepth:" + value.getClass().getName() + ":" + safeToString(value) + ">";
        }
        if (state.serializedObjects >= state.opts.maxSerializedObjects) {
            return "<budgetReached:" + value.getClass().getSimpleName() + ">";
        }

        state.serializedObjects++;
        state.seenObjects.put(value, Boolean.TRUE);
        state.activeStack.put(value, Boolean.TRUE);
        try {
            Class<?> cls = value.getClass();
            if (cls.isArray()) {
                int len = Array.getLength(value);
                JSONArray arr = new JSONArray();
                int limit = Math.min(len, state.opts.maxCollectionItems);
                for (int i = 0; i < limit; i++) {
                    arr.put(serializeValue(Array.get(value, i), depth + 1, state));
                }
                if (len > state.opts.maxCollectionItems) {
                    arr.put("<truncated total=" + len + ">");
                }
                return arr;
            }
            if (value instanceof Collection<?>) {
                Collection<?> col = (Collection<?>) value;
                JSONArray arr = new JSONArray();
                int count = 0;
                for (Object item : col) {
                    if (count >= state.opts.maxCollectionItems) {
                        arr.put("<truncated total=" + col.size() + ">");
                        break;
                    }
                    arr.put(serializeValue(item, depth + 1, state));
                    count++;
                }
                return arr;
            }
            if (value instanceof Map<?, ?>) {
                Map<?, ?> map = (Map<?, ?>) value;
                JSONObject obj = new JSONObject();
                int count = 0;
                for (Map.Entry<?, ?> entry : map.entrySet()) {
                    if (count >= state.opts.maxCollectionItems) {
                        obj.put("_truncated", "total=" + map.size());
                        break;
                    }
                    obj.put(String.valueOf(entry.getKey()),
                            serializeValue(entry.getValue(), depth + 1, state));
                    count++;
                }
                return obj;
            }
            return serializeObject(value, depth, state);
        } finally {
            state.activeStack.remove(value);
        }
    }

    private static boolean looksLikeJsonContainer(String s) {
        if (s == null || s.length() < 2 || s.length() > 200_000) {
            return false;
        }
        String t = s.trim();
        return (t.startsWith("{") && t.endsWith("}")) || (t.startsWith("[") && t.endsWith("]"));
    }

    private static Object tryParseEmbeddedJson(String raw) {
        try {
            Object parsed = new JSONTokener(raw.trim()).nextValue();
            if (parsed instanceof JSONObject) {
                return cloneJsonObject((JSONObject) parsed, 0);
            }
            if (parsed instanceof JSONArray) {
                return cloneJsonArray((JSONArray) parsed, 0);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static JSONObject cloneJsonObject(JSONObject src, int jsonDepth) throws Exception {
        if (jsonDepth > 24) {
            return new JSONObject().put("_maxJsonDepth", true);
        }
        JSONObject copy = new JSONObject();
        Iterator<String> keys = src.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object v = src.opt(k);
            if (v instanceof JSONObject) {
                copy.put(k, cloneJsonObject((JSONObject) v, jsonDepth + 1));
            } else if (v instanceof JSONArray) {
                copy.put(k, cloneJsonArray((JSONArray) v, jsonDepth + 1));
            } else {
                copy.put(k, v != null ? v : JSONObject.NULL);
            }
        }
        return copy;
    }

    private static JSONArray cloneJsonArray(JSONArray src, int jsonDepth) throws Exception {
        if (jsonDepth > 24) {
            return new JSONArray().put("_maxJsonDepth");
        }
        JSONArray copy = new JSONArray();
        for (int i = 0; i < src.length(); i++) {
            Object v = src.opt(i);
            if (v instanceof JSONObject) {
                copy.put(cloneJsonObject((JSONObject) v, jsonDepth + 1));
            } else if (v instanceof JSONArray) {
                copy.put(cloneJsonArray((JSONArray) v, jsonDepth + 1));
            } else {
                copy.put(v != null ? v : JSONObject.NULL);
            }
        }
        return copy;
    }

    private static JSONObject serializeObject(
            Object obj,
            int depth,
            SerializationState state) throws Exception {
        JSONObject out = new JSONObject();
        out.put("_class", obj.getClass().getName());
        for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            Field[] fields = c.getDeclaredFields();
            for (Field field : fields) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                String key = c == obj.getClass()
                        ? field.getName()
                        : c.getSimpleName() + "." + field.getName();
                try {
                    field.setAccessible(true);
                    Object val = field.get(obj);
                    out.put(key, serializeValue(val, depth + 1, state));
                } catch (Throwable t) {
                    out.put(key, "<error:" + t.getClass().getSimpleName() + ">");
                }
            }
        }
        return out;
    }

    private static JSONObject encodeBytes(byte[] data, SerializationOptions opts) throws Exception {
        JSONObject obj = new JSONObject();
        obj.put("_type", "byte[]");
        if (data == null) {
            obj.put("length", 0);
            obj.put("base64", JSONObject.NULL);
            return obj;
        }
        obj.put("length", data.length);
        int limit = opts != null ? opts.maxBytePreview : SerializationOptions.DEFAULT.maxBytePreview;
        int slice = Math.min(data.length, limit);
        obj.put("base64", Base64.encodeToString(data, 0, slice, Base64.NO_WRAP));
        if (data.length > limit) {
            obj.put("truncated", true);
        }
        return obj;
    }

    private static boolean isSkippedFrameworkObject(Object obj) {
        return obj instanceof Context
                || obj instanceof View
                || obj instanceof Drawable
                || obj instanceof ClassLoader
                || obj instanceof Thread
                || obj instanceof Handler
                || obj instanceof Looper
                || obj instanceof Resources
                || obj instanceof AssetManager
                || obj instanceof Method
                || obj instanceof Field
                // Runtime bookkeeping: Cleaner is a process-wide linked list thousands of nodes deep.
                || obj instanceof java.lang.ref.PhantomReference
                || obj.getClass().getName().startsWith("libcore.util.NativeAllocationRegistry");
    }

    private static String safeToString(Object value) {
        try {
            String s = String.valueOf(value);
            return s.length() > 160 ? s.substring(0, 160) + "..." : s;
        } catch (Throwable t) {
            return "<toStringError>";
        }
    }

    private static final class SummaryInfo {
        String keyId;
        String remoteJid;
        Boolean fromMe;
        long timestamp = -1L;
        int messageType = -1;
    }

    private static SummaryInfo extractSummary(Object msg) {
        SummaryInfo info = new SummaryInfo();
        String directKeyId = null;
        String directJid = null;
        for (Class<?> c = msg.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String clsName = c.getName();
            if (clsName.startsWith("android.") || clsName.startsWith("java.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(msg);
                    if (val == null) {
                        continue;
                    }
                    if (val instanceof Long) {
                        long v = (Long) val;
                        if (v > 1_400_000_000_000L && v < 4_000_000_000_000L && info.timestamp < 0) {
                            info.timestamp = v;
                        }
                    } else if (val instanceof Integer && info.messageType < 0 && "A08".equals(f.getName())) {
                        info.messageType = (Integer) val;
                    } else if (val instanceof String) {
                        String s = (String) val;
                        if (directKeyId == null && isLikelyKeyIdString(s)) {
                            directKeyId = s;
                        }
                    } else if (!val.getClass().isPrimitive()
                            && !(val instanceof Collection<?>)
                            && !(val instanceof Map<?, ?>)) {
                        String valCls = val.getClass().getName();
                        if (directJid == null && valCls.contains("Jid")) {
                            String j = extractJidRawString(val);
                            if (j != null && j.contains("@")) {
                                directJid = j;
                            }
                        }
                        tryExtractMessageKey(val, info);
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (info.remoteJid == null && directJid != null) {
            info.remoteJid = directJid;
        }
        if (info.keyId == null && info.remoteJid != null && info.timestamp > 0 && directKeyId != null) {
            info.keyId = directKeyId;
        }
        return info;
    }

    private static boolean isLikelyKeyIdString(String s) {
        if (s == null || s.length() < 10 || s.length() > 64) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            boolean ok = (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9')
                    || (ch >= 'a' && ch <= 'z')
                    || ch == '_' || ch == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static void tryExtractMessageKey(Object candidate, SummaryInfo info) {
        if (info.keyId != null && info.remoteJid != null && info.fromMe != null) {
            return;
        }
        String maybeId = null;
        String maybeJid = null;
        Boolean maybeFromMe = null;
        int fieldCount = 0;

        for (Class<?> c = candidate.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            String ownerName = c.getName();
            if (ownerName.startsWith("android.") || ownerName.startsWith("androidx.") || ownerName.startsWith("java.")) {
                break;
            }
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) {
                    continue;
                }
                fieldCount++;
                if (fieldCount > 12) {
                    return;
                }
                try {
                    f.setAccessible(true);
                    Object val = f.get(candidate);
                    if (val == null) {
                        continue;
                    }
                    if (val instanceof String) {
                        String s = (String) val;
                        if (!s.isEmpty() && !s.contains("@")) {
                            if (maybeId == null || isLikelyKeyIdString(s)) {
                                maybeId = s;
                            }
                        } else if (s.contains("@") && maybeJid == null) {
                            maybeJid = s;
                        }
                    } else if (val instanceof Boolean) {
                        maybeFromMe = (Boolean) val;
                    } else {
                        String clsName = val.getClass().getName();
                        if (clsName.contains("Jid") || clsName.startsWith("X.")) {
                            String jidStr = extractJidRawString(val);
                            if (jidStr != null && (jidStr.contains("@") || clsName.contains("Jid"))) {
                                maybeJid = jidStr;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }

        if (maybeId != null && maybeFromMe != null && maybeJid != null && maybeJid.contains("@")) {
            info.keyId = maybeId;
            info.fromMe = maybeFromMe;
            info.remoteJid = maybeJid;
        }
    }

    private static String extractJidRawString(Object jid) {
        try {
            Method m = jid.getClass().getMethod("getRawString");
            Object res = m.invoke(jid);
            if (res instanceof String) {
                return (String) res;
            }
        } catch (Throwable ignored) {
        }
        try {
            Field userField = jid.getClass().getField("user");
            Object u = userField.get(jid);
            if (u instanceof String && !((String) u).isEmpty()) {
                return u + "@" + jid.getClass().getSimpleName();
            }
        } catch (Throwable ignored) {
        }
        return safeToString(jid);
    }

    private static String isoUtcNow() {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        fmt.setTimeZone(TimeZone.getTimeZone("UTC"));
        return fmt.format(new Date());
    }
}
