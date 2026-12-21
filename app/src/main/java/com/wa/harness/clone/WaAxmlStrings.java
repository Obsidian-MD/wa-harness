package com.wa.harness.clone;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Replaces whole strings in the string pool of a compiled (binary) AndroidManifest.xml. Attributes point
 * at pool indexes, so swapping a pool entry renames every attribute that uses it without touching the tree.
 */
public final class WaAxmlStrings {
    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int UTF8_FLAG = 0x100;

    private WaAxmlStrings() {}

    public static List<String> read(byte[] axml) {
        ByteBuffer in = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN);
        return decode(in, poolStart(in));
    }

    public static byte[] replace(byte[] axml, Map<String, String> replacements) {
        ByteBuffer in = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN);
        int pool = poolStart(in);
        if (in.getInt(pool + 12) != 0) throw new IllegalStateException("string pool with styles is not supported");
        boolean utf8 = (in.getInt(pool + 16) & UTF8_FLAG) != 0;

        List<String> strings = decode(in, pool);
        for (int i = 0; i < strings.size(); i++) {
            String to = replacements.get(strings.get(i));
            if (to != null) strings.set(i, to);
        }

        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offsets = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            offsets[i] = data.size();
            if (utf8) writeUtf8(data, strings.get(i));
            else writeUtf16(data, strings.get(i));
        }
        while (data.size() % 4 != 0) data.write(0);

        int headerSize = in.getShort(pool + 2) & 0xFFFF;
        int oldSize = in.getInt(pool + 4);
        int stringsStart = headerSize + 4 * strings.size();
        int newSize = stringsStart + data.size();

        ByteBuffer out = ByteBuffer.allocate(axml.length - oldSize + newSize).order(ByteOrder.LITTLE_ENDIAN);
        out.put(axml, 0, pool);
        out.put(axml, pool, headerSize);
        out.putInt(pool + 4, newSize);
        out.putInt(pool + 20, stringsStart);
        out.putInt(pool + 24, 0);
        out.putInt(pool + 16, in.getInt(pool + 16) & ~1);
        out.position(pool + headerSize);
        for (int offset : offsets) out.putInt(offset);
        out.put(data.toByteArray());
        out.put(axml, pool + oldSize, axml.length - pool - oldSize);
        out.putInt(4, out.capacity());
        return out.array();
    }

    private static int poolStart(ByteBuffer in) {
        if ((in.getShort(0) & 0xFFFF) != RES_XML_TYPE) throw new IllegalStateException("not a binary XML file");
        int pool = in.getShort(2) & 0xFFFF;
        if ((in.getShort(pool) & 0xFFFF) != RES_STRING_POOL_TYPE) throw new IllegalStateException("no string pool");
        return pool;
    }

    private static List<String> decode(ByteBuffer in, int pool) {
        int count = in.getInt(pool + 8);
        boolean utf8 = (in.getInt(pool + 16) & UTF8_FLAG) != 0;
        int data = pool + in.getInt(pool + 20);
        int offsets = pool + (in.getShort(pool + 2) & 0xFFFF);
        List<String> strings = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int p = data + in.getInt(offsets + 4 * i);
            if (utf8) {
                p += (in.get(p) & 0x80) != 0 ? 2 : 1;
                int len = in.get(p) & 0xFF;
                if ((len & 0x80) != 0) len = ((len & 0x7F) << 8) | (in.get(++p) & 0xFF);
                p++;
                strings.add(new String(in.array(), p, len, StandardCharsets.UTF_8));
            } else {
                int len = in.getShort(p) & 0xFFFF;
                p += 2;
                if ((len & 0x8000) != 0) {
                    len = ((len & 0x7FFF) << 16) | (in.getShort(p) & 0xFFFF);
                    p += 2;
                }
                strings.add(new String(in.array(), p, len * 2, StandardCharsets.UTF_16LE));
            }
        }
        return strings;
    }

    private static void writeUtf8(ByteArrayOutputStream out, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        writeUtf8Length(out, s.length());
        writeUtf8Length(out, bytes.length);
        out.write(bytes, 0, bytes.length);
        out.write(0);
    }

    private static void writeUtf8Length(ByteArrayOutputStream out, int len) {
        if (len > 0x7FFF) throw new IllegalArgumentException("string too long");
        if (len > 0x7F) out.write(0x80 | (len >> 8));
        out.write(len & 0xFF);
    }

    private static void writeUtf16(ByteArrayOutputStream out, String s) {
        if (s.length() > 0x7FFF) throw new IllegalArgumentException("string too long");
        out.write(s.length() & 0xFF);
        out.write(s.length() >> 8);
        byte[] chars = s.getBytes(StandardCharsets.UTF_16LE);
        out.write(chars, 0, chars.length);
        out.write(0);
        out.write(0);
    }
}
