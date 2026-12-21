package com.wa.mods.capture.hooks;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Finds, in the DEX files of an APK, the methods whose code loads a given string literal
 * (const-string / const-string/jumbo). This is how hooks target obfuscated classes by a stable
 * anchor instead of a name that changes on every WhatsApp release.
 */
final class WaDexAnchorIndex {
    /** A method found by anchor, as JVM descriptors. */
    static final class MethodRef {
        final String classDescriptor;
        final String name;
        final List<String> params;

        MethodRef(String classDescriptor, String name, List<String> params) {
            this.classDescriptor = classDescriptor;
            this.name = name;
            this.params = params;
        }

        String className() {
            return classDescriptor.substring(1, classDescriptor.length() - 1).replace('/', '.');
        }

        @Override
        public String toString() {
            return className() + "#" + name + "(" + String.join("", params) + ")";
        }
    }

    private WaDexAnchorIndex() {
    }

    /** One pass over every classes*.dex; returns anchor -> methods that load it. */
    static Map<String, List<MethodRef>> find(String apkPath, Collection<String> anchors) throws IOException {
        Map<String, List<MethodRef>> out = new LinkedHashMap<>();
        for (String a : anchors) out.put(a, new ArrayList<>());
        if (anchors.isEmpty()) return out;
        try (ZipFile zip = new ZipFile(apkPath)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String n = e.getName();
                if (!n.startsWith("classes") || !n.endsWith(".dex") || n.contains("/")) continue;
                byte[] data;
                try (InputStream in = zip.getInputStream(e)) {
                    data = readAll(in, (int) Math.max(0, e.getSize()));
                }
                new Dex(data).scan(anchors, out);
            }
        }
        return out;
    }

    private static byte[] readAll(InputStream in, int hint) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(hint > 0 ? hint : 1 << 20);
        byte[] buf = new byte[1 << 16];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private static final class Dex {
        private final ByteBuffer b;
        private final int stringIdsSize, stringIdsOff, typeIdsOff, protoIdsOff, methodIdsOff;
        private final int classDefsSize, classDefsOff;

        Dex(byte[] data) {
            b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
            stringIdsSize = b.getInt(0x38);
            stringIdsOff = b.getInt(0x3C);
            typeIdsOff = b.getInt(0x44);
            protoIdsOff = b.getInt(0x4C);
            methodIdsOff = b.getInt(0x5C);
            classDefsSize = b.getInt(0x60);
            classDefsOff = b.getInt(0x64);
        }

        void scan(Collection<String> anchors, Map<String, List<MethodRef>> out) {
            Map<Integer, String> wanted = new HashMap<>();
            for (String a : anchors) {
                int idx = findString(a);
                if (idx >= 0) wanted.put(idx, a);
            }
            if (wanted.isEmpty()) return;
            for (int c = 0; c < classDefsSize; c++) {
                int classDataOff = b.getInt(classDefsOff + c * 32 + 24);
                if (classDataOff != 0) scanClass(classDataOff, wanted, out);
            }
        }

        private void scanClass(int off, Map<Integer, String> wanted, Map<String, List<MethodRef>> out) {
            int[] p = {off};
            int staticFields = uleb(p), instanceFields = uleb(p), direct = uleb(p), virtual = uleb(p);
            for (int i = 0; i < staticFields + instanceFields; i++) {
                uleb(p);
                uleb(p);
            }
            for (int pass = 0; pass < 2; pass++) {
                int count = pass == 0 ? direct : virtual;
                int methodIdx = 0;
                for (int i = 0; i < count; i++) {
                    methodIdx += uleb(p);
                    uleb(p);
                    int codeOff = uleb(p);
                    if (codeOff == 0) continue;
                    String hit = scanCode(codeOff, wanted);
                    if (hit != null) out.get(hit).add(methodRef(methodIdx));
                }
            }
        }

        /** Walks the insns as 16-bit units; returns the anchor loaded by this method, if any. */
        private String scanCode(int codeOff, Map<Integer, String> wanted) {
            int insnsSize = b.getInt(codeOff + 12);
            int start = codeOff + 16;
            for (int i = 0; i < insnsSize; i++) {
                int unit = b.getShort(start + i * 2) & 0xFFFF;
                int op = unit & 0xFF;
                if (op == 0x1A && i + 1 < insnsSize) {
                    String hit = wanted.get(b.getShort(start + (i + 1) * 2) & 0xFFFF);
                    if (hit != null) return hit;
                } else if (op == 0x1B && i + 2 < insnsSize) {
                    int idx = (b.getShort(start + (i + 1) * 2) & 0xFFFF)
                            | ((b.getShort(start + (i + 2) * 2) & 0xFFFF) << 16);
                    String hit = wanted.get(idx);
                    if (hit != null) return hit;
                }
            }
            return null;
        }

        private MethodRef methodRef(int methodIdx) {
            int base = methodIdsOff + methodIdx * 8;
            int classIdx = b.getShort(base) & 0xFFFF;
            int protoIdx = b.getShort(base + 2) & 0xFFFF;
            int nameIdx = b.getInt(base + 4);
            List<String> params = new ArrayList<>();
            int paramsOff = b.getInt(protoIdsOff + protoIdx * 12 + 8);
            if (paramsOff != 0) {
                int size = b.getInt(paramsOff);
                for (int i = 0; i < size; i++) params.add(type(b.getShort(paramsOff + 4 + i * 2) & 0xFFFF));
            }
            return new MethodRef(type(classIdx), string(nameIdx), params);
        }

        private String type(int typeIdx) {
            return string(b.getInt(typeIdsOff + typeIdx * 4));
        }

        /** string_ids are sorted by UTF-16 code units, which is String.compareTo order. */
        private int findString(String s) {
            int lo = 0, hi = stringIdsSize - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                int cmp = string(mid).compareTo(s);
                if (cmp == 0) return mid;
                if (cmp < 0) lo = mid + 1;
                else hi = mid - 1;
            }
            return -1;
        }

        private String string(int idx) {
            int[] p = {b.getInt(stringIdsOff + idx * 4)};
            int len = uleb(p);
            char[] out = new char[len];
            int at = p[0];
            for (int i = 0; i < len; i++) {
                int a = b.get(at++) & 0xFF;
                if (a < 0x80) {
                    out[i] = (char) a;
                } else if ((a & 0xE0) == 0xC0) {
                    out[i] = (char) (((a & 0x1F) << 6) | (b.get(at++) & 0x3F));
                } else {
                    int c2 = b.get(at++) & 0x3F, c3 = b.get(at++) & 0x3F;
                    out[i] = (char) (((a & 0x0F) << 12) | (c2 << 6) | c3);
                }
            }
            return new String(out);
        }

        private int uleb(int[] p) {
            int result = 0, shift = 0, cur;
            do {
                cur = b.get(p[0]++) & 0xFF;
                result |= (cur & 0x7F) << shift;
                shift += 7;
            } while ((cur & 0x80) != 0);
            return result;
        }
    }
}
