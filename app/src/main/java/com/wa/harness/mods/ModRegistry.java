package com.wa.harness.mods;

import android.app.Activity;
import android.graphics.Typeface;
import android.util.Log;
import android.util.SparseIntArray;

import com.wa.mods.api.ActivityListener;
import com.wa.mods.api.PackHandler;
import com.wa.mods.api.Screen;
import com.wa.mods.api.StateSupplier;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Holds what each enabled mod registered, so the harness can dispatch to it and undo it on disable.
 * The harness reads aggregate views (categories, entries, activity listeners, merged resources)
 * without knowing which mod they came from.
 */
public final class ModRegistry {
    private static final String TAG = "WaHarness";
    private static final ModRegistry INSTANCE = new ModRegistry();

    public static ModRegistry get() {
        return INSTANCE;
    }

    public static final class Category {
        public final String id;
        public final String title;
        public final int order;

        Category(String id, String title, int order) {
            this.id = id;
            this.title = title;
            this.order = order;
        }
    }

    public static final class Entry {
        public final String modId;
        public final String categoryId;
        public final String key;
        public final String title;
        public final String icon;
        public final StateSupplier state;
        public final Screen screen;

        Entry(String modId, String categoryId, String key, String title, String icon, StateSupplier state, Screen screen) {
            this.modId = modId;
            this.categoryId = categoryId;
            this.key = key;
            this.title = title;
            this.icon = icon;
            this.state = state;
            this.screen = screen;
        }
    }

    /** One loaded mod's registrations. Cleared and dropped when the mod is disabled. */
    static final class Loaded {
        final String id;
        final List<ActivityListener> listeners = new ArrayList<>();
        final Map<String, Category> categories = new LinkedHashMap<>();
        final List<Entry> entries = new ArrayList<>();
        final Map<String, PackHandler> packHandlers = new LinkedHashMap<>();
        SparseIntArray colorOverrides;
        Typeface typeface;
        Runnable onDisable;
        /** Harness-side undo (hooks, native listener), run after the mod's own onDisable. */
        final List<Runnable> cleanups = new ArrayList<>();

        Loaded(String id) {
            this.id = id;
        }
    }

    private final Map<String, Loaded> loaded = new LinkedHashMap<>();

    synchronized Loaded open(String modId) {
        Loaded l = new Loaded(modId);
        loaded.put(modId, l);
        return l;
    }

    synchronized void close(String modId) {
        Loaded l = loaded.remove(modId);
        if (l != null && l.onDisable != null) {
            try {
                l.onDisable.run();
            } catch (Throwable t) {
                Log.w(TAG, "[Mod] onDisable " + modId, t);
            }
        }
        if (l != null) {
            for (Runnable r : l.cleanups) {
                try {
                    r.run();
                } catch (Throwable t) {
                    Log.w(TAG, "[Mod] cleanup " + modId, t);
                }
            }
        }
    }

    public synchronized boolean isEnabled(String modId) {
        return loaded.containsKey(modId);
    }

    // --- aggregate views, read by the harness ---

    public synchronized List<Category> categories() {
        Map<String, Category> merged = new LinkedHashMap<>();
        for (Loaded l : loaded.values()) {
            for (Category c : l.categories.values()) {
                merged.putIfAbsent(c.id, c);
            }
        }
        List<Category> out = new ArrayList<>(merged.values());
        Collections.sort(out, Comparator.comparingInt((Category c) -> c.order).thenComparing(c -> c.title));
        return out;
    }

    public synchronized List<Entry> entriesFor(String categoryId) {
        List<Entry> out = new ArrayList<>();
        for (Loaded l : loaded.values()) {
            for (Entry e : l.entries) {
                if (e.categoryId.equals(categoryId)) out.add(e);
            }
        }
        Collections.sort(out, Comparator.comparing(e -> e.title));
        return out;
    }

    public synchronized Entry entry(String modId, String key) {
        Loaded l = loaded.get(modId);
        if (l != null) {
            for (Entry e : l.entries) {
                if (e.key.equals(key)) return e;
            }
        }
        return null;
    }

    public synchronized void dispatchCreated(Activity a) {
        for (Loaded l : snapshot()) for (ActivityListener li : l.listeners) safe(li, a, 0);
    }

    public synchronized void dispatchResumed(Activity a) {
        for (Loaded l : snapshot()) for (ActivityListener li : l.listeners) safe(li, a, 1);
    }

    public synchronized void dispatchDestroyed(Activity a) {
        for (Loaded l : snapshot()) for (ActivityListener li : l.listeners) safe(li, a, 2);
    }

    /** Merged color overrides of every enabled mod; later mods win on a clash. */
    public synchronized SparseIntArray mergedColorOverrides() {
        SparseIntArray out = new SparseIntArray();
        for (Loaded l : loaded.values()) {
            if (l.colorOverrides == null) continue;
            for (int i = 0; i < l.colorOverrides.size(); i++) {
                out.put(l.colorOverrides.keyAt(i), l.colorOverrides.valueAt(i));
            }
        }
        return out;
    }

    public synchronized Typeface activeTypeface() {
        Typeface tf = null;
        for (Loaded l : loaded.values()) if (l.typeface != null) tf = l.typeface;
        return tf;
    }

    public synchronized File dataDirIfLoaded(String modId, File fallback) {
        return fallback;
    }

    /** Snapshot of the loaded records, for the loader to walk pack handlers. */
    public synchronized List<Loaded> records() {
        return snapshot();
    }

    private List<Loaded> snapshot() {
        return new ArrayList<>(loaded.values());
    }

    private static void safe(ActivityListener li, Activity a, int phase) {
        try {
            if (phase == 0) li.onCreated(a);
            else if (phase == 1) li.onResumed(a);
            else li.onDestroyed(a);
        } catch (Throwable t) {
            Log.w(TAG, "[Mod] activity callback", t);
        }
    }
}
