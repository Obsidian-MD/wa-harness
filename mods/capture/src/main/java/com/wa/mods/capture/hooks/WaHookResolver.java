package com.wa.mods.capture.hooks;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns hook targets into reflected methods. Anchor lookups scan the WhatsApp DEX files once
 * and are cached per versionCode in trace/hooks/.resolved-<versionCode>.json.
 */
final class WaHookResolver {
    private final ClassLoader loader;
    private final String apkPath;
    private final File cacheFile;
    private JSONObject cache;

    WaHookResolver(ClassLoader loader, String apkPath, File hooksDir, long versionCode) {
        this.loader = loader;
        this.apkPath = apkPath;
        this.cacheFile = new File(hooksDir, ".resolved-" + versionCode + ".json");
    }

    /** Scans the DEX files once for every anchor not cached yet. */
    void prefetchAnchors(List<WaHookSpec> specs) throws Exception {
        JSONObject c = cache();
        Set<String> missing = new LinkedHashSet<>();
        for (WaHookSpec s : specs) {
            if (s.anchorString != null && !c.has(s.anchorString)) missing.add(s.anchorString);
        }
        if (missing.isEmpty()) return;
        Map<String, List<WaDexAnchorIndex.MethodRef>> found = WaDexAnchorIndex.find(apkPath, missing);
        for (Map.Entry<String, List<WaDexAnchorIndex.MethodRef>> e : found.entrySet()) {
            JSONArray arr = new JSONArray();
            for (WaDexAnchorIndex.MethodRef m : e.getValue()) {
                JSONArray params = new JSONArray();
                for (String p : m.params) params.put(p);
                arr.put(new JSONObject().put("class", m.className()).put("method", m.name).put("params", params));
            }
            c.put(e.getKey(), arr);
        }
        try (FileOutputStream out = new FileOutputStream(cacheFile)) {
            out.write(c.toString(2).getBytes(StandardCharsets.UTF_8));
        }
    }

    /** Never throws; an empty list means unresolved, with the reason in {@code why[0]}. */
    List<Method> resolve(WaHookSpec spec, String[] why) {
        List<Method> out = new ArrayList<>();
        try {
            if (spec.anchorString != null) {
                JSONArray hits = cache().optJSONArray(spec.anchorString);
                if (hits == null || hits.length() == 0) {
                    why[0] = "âncora não encontrada nos DEXs";
                    return out;
                }
                for (int i = 0; i < hits.length(); i++) {
                    JSONObject h = hits.getJSONObject(i);
                    if (spec.className != null && !spec.className.equals(h.getString("class"))) continue;
                    if ("<init>".equals(h.getString("method")) || "<clinit>".equals(h.getString("method"))) {
                        why[0] = "âncora está num construtor, que não é suportado";
                        continue;
                    }
                    List<String> params = new ArrayList<>();
                    JSONArray p = h.getJSONArray("params");
                    for (int j = 0; j < p.length(); j++) params.add(p.getString(j));
                    out.addAll(methods(h.getString("class"), h.getString("method"), params));
                }
                if (out.size() > 1 && !spec.all) {
                    why[0] = "âncora ambígua (" + out.size() + " métodos); use \"all\": true ou \"class\"";
                    out.clear();
                }
            } else if (spec.className != null && spec.methodName != null) {
                out.addAll(methods(spec.className, spec.methodName, spec.params));
                if (out.isEmpty()) why[0] = "método não encontrado";
            } else {
                why[0] = "alvo sem \"class\"+\"method\" nem \"anchorString\"";
            }
        } catch (Throwable t) {
            why[0] = String.valueOf(t);
            out.clear();
        }
        return out;
    }

    private List<Method> methods(String className, String name, List<String> params) throws ClassNotFoundException {
        List<Method> out = new ArrayList<>();
        Class<?> cls = Class.forName(className, false, loader);
        for (Method m : cls.getDeclaredMethods()) {
            if (!m.getName().equals(name) || Modifier.isAbstract(m.getModifiers())) continue;
            if (params != null && !params.equals(descriptors(m.getParameterTypes()))) continue;
            out.add(m);
        }
        return out;
    }

    private JSONObject cache() {
        if (cache != null) return cache;
        cache = new JSONObject();
        if (cacheFile.isFile()) {
            try (FileInputStream in = new FileInputStream(cacheFile)) {
                byte[] data = new byte[(int) cacheFile.length()];
                int read = 0;
                while (read < data.length) {
                    int n = in.read(data, read, data.length - read);
                    if (n < 0) break;
                    read += n;
                }
                cache = new JSONObject(new String(data, 0, read, StandardCharsets.UTF_8));
            } catch (Throwable ignored) {
            }
        }
        return cache;
    }

    static List<String> descriptors(Class<?>[] types) {
        List<String> out = new ArrayList<>();
        for (Class<?> t : types) out.add(descriptor(t));
        return out;
    }

    static String descriptor(Class<?> t) {
        if (t.isArray()) return t.getName().replace('.', '/');
        if (t == int.class) return "I";
        if (t == long.class) return "J";
        if (t == boolean.class) return "Z";
        if (t == byte.class) return "B";
        if (t == char.class) return "C";
        if (t == short.class) return "S";
        if (t == float.class) return "F";
        if (t == double.class) return "D";
        if (t == void.class) return "V";
        return "L" + t.getName().replace('.', '/') + ";";
    }
}
