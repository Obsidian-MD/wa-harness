package com.wa.mods.capture.hooks;

import com.wa.mods.capture.WaTrace;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Set;

import com.wa.mods.capture.WaProtocolNodeSerializer;

/**
 * LSPlant hooker object: {@link #callback} replaces the target, emits before/after/throw events
 * and calls the original through the backup method.
 */
public final class WaHookCallback {
    private static final ThreadLocal<Boolean> IN_CAPTURE = new ThreadLocal<>();
    /** Nodes of the last tree emitted per thread, for rootOnly. */
    private static final ThreadLocal<Set<Object>> LAST_TREE = new ThreadLocal<>();
    private static volatile WaProtocolNodeSerializer sNodeSerializer;

    final WaHookSpec spec;
    final Method target;
    final String signature;
    volatile Method backup;
    final long[] calls = new long[1];
    private final boolean isStatic;

    WaHookCallback(WaHookSpec spec, Method target) {
        this.spec = spec;
        this.target = target;
        this.isStatic = Modifier.isStatic(target.getModifiers());
        this.signature = target.getDeclaringClass().getName() + "#" + target.getName()
                + "(" + String.join("", WaHookResolver.descriptors(target.getParameterTypes())) + ")";
    }

    public Object callback(Object[] args) throws Throwable {
        Object self = isStatic ? null : args[0];
        Object[] params = isStatic ? args : Arrays.copyOfRange(args, 1, args.length);
        boolean capture = IN_CAPTURE.get() == null && WaTrace.isEnabled(spec.channel);
        calls[0]++;
        if ("protocolNode".equals(spec.format)) {
            if (capture && "arg0".equals(spec.node) && params.length > 0) emitNode(params[0]);
            Object result = invokeBackup(self, params);
            if (capture && "return".equals(spec.node)) emitNode(result);
            return result;
        }
        long start = System.nanoTime();
        if (capture) emit("before", self, params, null, null, 0);
        try {
            Object result = backup.invoke(self, params);
            if (capture) emit("after", self, null, result, null, System.nanoTime() - start);
            return result;
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (capture) emit("throw", self, null, null, cause, System.nanoTime() - start);
            throw cause;
        }
    }

    private Object invokeBackup(Object self, Object[] params) throws Throwable {
        try {
            return backup.invoke(self, params);
        } catch (InvocationTargetException e) {
            throw e.getCause() == null ? e : e.getCause();
        }
    }

    private void emitNode(Object node) {
        if (node == null) return;
        IN_CAPTURE.set(Boolean.TRUE);
        try {
            Set<Object> last = LAST_TREE.get();
            if (spec.rootOnly && last != null && last.contains(node)) return;
            WaProtocolNodeSerializer ser = sNodeSerializer;
            if (ser == null || !ser.canRead(node)) sNodeSerializer = ser = WaProtocolNodeSerializer.forNode(node);
            String tag = ser.tag(node);
            if (!spec.tags.isEmpty() && !spec.tags.contains(tag)) {
                if (spec.rootOnly) LAST_TREE.set(null);
                return;
            }
            Set<Object> tree = WaProtocolNodeSerializer.identitySet();
            JSONObject json = ser.toJson(node, tree);
            if (spec.rootOnly) LAST_TREE.set(tree);
            WaTrace.emit(spec.channel, spec.kind, spec.id(), json);
        } catch (Throwable t) {
            WaTrace.emit(spec.channel, spec.kind + ".error", spec.id(), String.valueOf(t));
        } finally {
            IN_CAPTURE.remove();
        }
    }

    private void emit(String kind, Object self, Object[] params, Object result, Throwable error, long nanos) {
        IN_CAPTURE.set(Boolean.TRUE);
        try {
            WaValueSerializer ser = new WaValueSerializer(spec.maxDepth);
            JSONObject p = new JSONObject().put("method", signature);
            if (spec.captureThis && self != null) p.put("this", ser.toJson(self));
            if (params != null && spec.captureArgs) p.put("args", ser.toJson(params));
            if ("after".equals(kind) && spec.captureReturn && target.getReturnType() != void.class) {
                p.put("return", ser.toJson(result));
            }
            if (error != null) p.put("error", ser.toJson(error));
            if (nanos > 0) p.put("durationUs", nanos / 1000);
            if (spec.stackDepth > 0 && "before".equals(kind)) {
                JSONArray stack = new JSONArray();
                StackTraceElement[] st = new Throwable().getStackTrace();
                for (int i = 2; i < st.length && stack.length() < spec.stackDepth; i++) stack.put(st[i].toString());
                p.put("stack", stack);
            }
            WaTrace.emit(spec.channel, kind, spec.id(), p);
        } catch (Throwable ignored) {
        } finally {
            IN_CAPTURE.remove();
        }
    }
}
