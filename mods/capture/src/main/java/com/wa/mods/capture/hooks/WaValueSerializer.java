package com.wa.mods.capture.hooks;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Converts hooked arguments, return values and receivers to JSON by reflection, with full values
 * but bounded depth and size. It never calls toString() or other methods on WhatsApp
 * objects, so serializing cannot re-enter hooked code.
 */
final class WaValueSerializer {
    private static final int MAX_ITEMS = 200;
    private static final int MAX_STRING = 64 * 1024;
    private static final int MAX_BYTES = 256 * 1024;

    private final int maxDepth;
    private final IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();

    WaValueSerializer(int maxDepth) {
        this.maxDepth = maxDepth;
    }

    Object toJson(Object v) {
        return toJson(v, 0);
    }

    private Object toJson(Object v, int depth) {
        try {
            if (v == null) return JSONObject.NULL;
            if (v instanceof Double || v instanceof Float) {
                double d = ((Number) v).doubleValue();
                if (Double.isNaN(d) || Double.isInfinite(d)) return String.valueOf(d);
            }
            if (v instanceof Number || v instanceof Boolean) return v;
            if (v instanceof Character) return String.valueOf(v);
            if (v instanceof String) return cut((String) v);
            if (v instanceof Enum) return ((Enum<?>) v).getDeclaringClass().getName() + "." + ((Enum<?>) v).name();
            if (v instanceof Class) return "class " + ((Class<?>) v).getName();
            if (v instanceof byte[]) return bytes((byte[]) v);
            if (depth >= maxDepth) return ref(v);
            if (seen.containsKey(v)) return new JSONObject().put("@ref", ref(v));
            seen.put(v, Boolean.TRUE);
            if (v.getClass().isArray()) {
                JSONArray arr = new JSONArray();
                int n = Array.getLength(v);
                for (int i = 0; i < Math.min(n, MAX_ITEMS); i++) arr.put(toJson(Array.get(v, i), depth + 1));
                return n > MAX_ITEMS ? new JSONObject().put("items", arr).put("length", n) : arr;
            }
            if (v instanceof Throwable) {
                Throwable t = (Throwable) v;
                return new JSONObject().put("@class", t.getClass().getName()).put("message", String.valueOf(t.getMessage()));
            }
            if (v instanceof Collection && v.getClass().getName().startsWith("java.")) {
                JSONArray arr = new JSONArray();
                int i = 0;
                for (Object o : (Collection<?>) v) {
                    if (i++ >= MAX_ITEMS) break;
                    arr.put(toJson(o, depth + 1));
                }
                return arr;
            }
            if (v instanceof Map && v.getClass().getName().startsWith("java.")) {
                JSONObject obj = new JSONObject();
                int i = 0;
                for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                    if (i++ >= MAX_ITEMS) break;
                    obj.put(String.valueOf(e.getKey()), toJson(e.getValue(), depth + 1));
                }
                return obj;
            }
            return fields(v, depth);
        } catch (Throwable t) {
            return "<erro: " + t + ">";
        }
    }

    private JSONObject fields(Object v, int depth) throws Exception {
        JSONObject obj = new JSONObject().put("@class", v.getClass().getName());
        for (Class<?> c = v.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            if (c.getName().startsWith("java.") || c.getName().startsWith("android.")) break;
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                f.setAccessible(true);
                String key = obj.has(f.getName()) ? c.getSimpleName() + "." + f.getName() : f.getName();
                obj.put(key, toJson(f.get(v), depth + 1));
            }
        }
        return obj;
    }

    private static Object bytes(byte[] data) throws Exception {
        int n = Math.min(data.length, MAX_BYTES);
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) sb.append(String.format("%02x", data[i] & 0xFF));
        return new JSONObject().put("hex", sb.toString()).put("length", data.length);
    }

    private static String cut(String s) {
        return s.length() <= MAX_STRING ? s : s.substring(0, MAX_STRING) + "…(+" + (s.length() - MAX_STRING) + ")";
    }

    private static String ref(Object v) {
        return v.getClass().getName() + "@" + Integer.toHexString(System.identityHashCode(v));
    }
}
