package com.wa.mods.capture;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/**
 * Serializes a WhatsApp ProtocolTreeNode through the same getters the native codec uses
 * (com.whatsapp.infra.protocol.ProtocolJniHelper), as {tag, attrs, content}: content is a list of
 * child nodes, the payload bytes in hex, or null.
 */
public final class WaProtocolNodeSerializer {
    private final Object helper;
    private final Method getTag, getAttrs, getChildren, getData, getKey, getValue, getType;

    private static final String HELPER_CLASS = "com.whatsapp.infra.protocol.ProtocolJniHelper";

    /** Builds a serializer from any node, creating the helper from the node's class loader. */
    public static WaProtocolNodeSerializer forNode(Object node) throws ReflectiveOperationException {
        Class<?> helperClass = Class.forName(HELPER_CLASS, true, node.getClass().getClassLoader());
        return new WaProtocolNodeSerializer(helperClass.getDeclaredConstructor().newInstance());
    }

    public WaProtocolNodeSerializer(Object helper) throws NoSuchMethodException {
        this.helper = helper;
        Class<?> c = helper.getClass();
        getTag = m(c, "getTagFromProtocolTreeNode");
        getAttrs = m(c, "getAttributesFromProtocolTreeNode");
        getChildren = m(c, "getChildrenFromProtocolTreeNode");
        getData = m(c, "getDataFromProtocolTreeNode");
        getKey = m(c, "getKeyFromKeyValue");
        getValue = m(c, "getValueStringFromKeyValue");
        getType = m(c, "getTypeFromKeyValue");
    }

    public boolean canRead(Object node) {
        return helper.getClass().getClassLoader() == node.getClass().getClassLoader();
    }

    public String tag(Object node) throws Exception {
        return (String) getTag.invoke(helper, node);
    }

    public JSONObject toJson(Object node) throws Exception {
        return toJson(node, null);
    }

    /** Also collects every node of the tree into {@code seen}, when given. */
    public JSONObject toJson(Object node, Set<Object> seen) throws Exception {
        if (seen != null) seen.add(node);
        JSONObject out = new JSONObject().put("tag", tag(node));
        JSONObject attrs = new JSONObject();
        Object[] kvs = (Object[]) getAttrs.invoke(helper, node);
        for (Object kv : kvs == null ? new Object[0] : kvs) {
            String key = (String) getKey.invoke(helper, kv);
            String value = (String) getValue.invoke(helper, kv);
            attrs.put(key, value != null ? value : jidOf(kv));
        }
        out.put("attrs", attrs);
        Object[] children = (Object[]) getChildren.invoke(helper, node);
        if (children != null) {
            JSONArray arr = new JSONArray();
            for (Object child : children) arr.put(toJson(child, seen));
            out.put("content", arr);
        } else {
            byte[] data = (byte[]) getData.invoke(helper, node);
            out.put("content", data == null ? JSONObject.NULL : hex(data));
        }
        return out;
    }

    public static Set<Object> identitySet() {
        return Collections.newSetFromMap(new IdentityHashMap<>());
    }

    /** JID-typed attributes keep the value in a Jid field instead of the value string. */
    private Object jidOf(Object kv) {
        try {
            byte type = (byte) getType.invoke(helper, kv);
            for (java.lang.reflect.Field f : kv.getClass().getDeclaredFields()) {
                if (!f.getType().getName().endsWith(".Jid")) continue;
                f.setAccessible(true);
                Object jid = f.get(kv);
                if (jid == null) continue;
                try {
                    return jid.getClass().getMethod("getRawString").invoke(jid);
                } catch (NoSuchMethodException e) {
                    return String.valueOf(jid);
                }
            }
            return "<type " + type + ">";
        } catch (Throwable t) {
            return JSONObject.NULL;
        }
    }

    private static Method m(Class<?> c, String name) throws NoSuchMethodException {
        for (Method method : c.getMethods()) {
            if (method.getName().equals(name)) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new NoSuchMethodException(c.getName() + "#" + name);
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) sb.append(String.format("%02x", b & 0xFF));
        return sb.toString();
    }
}
