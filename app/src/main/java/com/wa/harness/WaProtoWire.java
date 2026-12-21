package com.wa.harness;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * Minimal pure-Java Protobuf wire parser/encoder used to mutate WhatsApp's obfuscated
 * ClientPayload and DeviceProps bytes without touching bitField0_ masks.
 */
public final class WaProtoWire {
    public static final int WIRE_VARINT = 0;
    public static final int WIRE_FIXED64 = 1;
    public static final int WIRE_BYTES = 2;
    public static final int WIRE_FIXED32 = 5;

    public static final class FieldEntry {
        public final int fieldNumber;
        public final int wireType;
        public final long varint;
        public final byte[] bytes;

        private FieldEntry(int fieldNumber, int wireType, long varint, byte[] bytes) {
            this.fieldNumber = fieldNumber;
            this.wireType = wireType;
            this.varint = varint;
            this.bytes = bytes;
        }

        public static FieldEntry varint(int fieldNumber, long value) {
            return new FieldEntry(fieldNumber, WIRE_VARINT, value, null);
        }

        public static FieldEntry bytes(int fieldNumber, byte[] value) {
            return new FieldEntry(fieldNumber, WIRE_BYTES, 0L, value != null ? value : new byte[0]);
        }

        public static FieldEntry string(int fieldNumber, String value) {
            byte[] utf8 = value != null ? value.getBytes(StandardCharsets.UTF_8) : new byte[0];
            return bytes(fieldNumber, utf8);
        }

        public static FieldEntry raw(int fieldNumber, int wireType, byte[] rawPayload) {
            return new FieldEntry(fieldNumber, wireType, 0L, rawPayload);
        }
    }

    private WaProtoWire() {}

    public static List<FieldEntry> parse(byte[] data) {
        List<FieldEntry> entries = new ArrayList<>();
        if (data == null || data.length == 0) {
            return entries;
        }
        int[] pos = new int[]{0};
        while (pos[0] < data.length) {
            long tag = readVarint(data, pos);
            int fieldNumber = (int) (tag >>> 3);
            int wireType = (int) (tag & 0x07);
            if (fieldNumber <= 0) {
                break;
            }
            if (wireType == WIRE_VARINT) {
                long v = readVarint(data, pos);
                entries.add(FieldEntry.varint(fieldNumber, v));
            } else if (wireType == WIRE_FIXED64) {
                byte[] raw = slice(data, pos, 8);
                entries.add(FieldEntry.raw(fieldNumber, WIRE_FIXED64, raw));
            } else if (wireType == WIRE_BYTES) {
                int len = (int) readVarint(data, pos);
                byte[] val = slice(data, pos, len);
                entries.add(FieldEntry.bytes(fieldNumber, val));
            } else if (wireType == WIRE_FIXED32) {
                byte[] raw = slice(data, pos, 4);
                entries.add(FieldEntry.raw(fieldNumber, WIRE_FIXED32, raw));
            } else {
                // Unknown/deprecated group wire type: stop safely rather than corrupting stream.
                break;
            }
        }
        return entries;
    }

    public static byte[] encode(List<FieldEntry> entries) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        if (entries == null) {
            return new byte[0];
        }
        for (FieldEntry e : entries) {
            if (e == null || e.fieldNumber <= 0) {
                continue;
            }
            writeVarint(out, ((long) e.fieldNumber << 3) | (e.wireType & 0x07));
            if (e.wireType == WIRE_VARINT) {
                writeVarint(out, e.varint);
            } else if (e.wireType == WIRE_BYTES) {
                byte[] payload = e.bytes != null ? e.bytes : new byte[0];
                writeVarint(out, payload.length);
                out.write(payload, 0, payload.length);
            } else if (e.bytes != null) {
                out.write(e.bytes, 0, e.bytes.length);
            }
        }
        return out.toByteArray();
    }

    public static void removeField(List<FieldEntry> entries, int fieldNumber) {
        Iterator<FieldEntry> it = entries.iterator();
        while (it.hasNext()) {
            if (it.next().fieldNumber == fieldNumber) {
                it.remove();
            }
        }
    }

    public static void replaceVarint(List<FieldEntry> entries, int fieldNumber, long value) {
        removeField(entries, fieldNumber);
        entries.add(FieldEntry.varint(fieldNumber, value));
    }

    public static void replaceBytes(List<FieldEntry> entries, int fieldNumber, byte[] value) {
        removeField(entries, fieldNumber);
        entries.add(FieldEntry.bytes(fieldNumber, value));
    }

    public static void replaceString(List<FieldEntry> entries, int fieldNumber, String value) {
        removeField(entries, fieldNumber);
        entries.add(FieldEntry.string(fieldNumber, value));
    }

    public static boolean hasField(List<FieldEntry> entries, int fieldNumber) {
        for (FieldEntry e : entries) {
            if (e.fieldNumber == fieldNumber) {
                return true;
            }
        }
        return false;
    }

    public static byte[] findBytes(List<FieldEntry> entries, int fieldNumber) {
        for (FieldEntry e : entries) {
            if (e.fieldNumber == fieldNumber && e.wireType == WIRE_BYTES) {
                return e.bytes;
            }
        }
        return null;
    }

    private static long readVarint(byte[] data, int[] pos) {
        int p = pos[0];
        long result = 0L;
        int shift = 0;
        while (p < data.length && shift < 64) {
            int b = data[p++] & 0xFF;
            result |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                pos[0] = p;
                return result;
            }
            shift += 7;
        }
        pos[0] = data.length;
        return result;
    }

    private static byte[] slice(byte[] data, int[] pos, int len) {
        int start = pos[0];
        int safeLen = Math.max(0, Math.min(len, data.length - start));
        byte[] out = new byte[safeLen];
        if (safeLen > 0) {
            System.arraycopy(data, start, out, 0, safeLen);
        }
        pos[0] = start + safeLen;
        return out;
    }

    private static void writeVarint(ByteArrayOutputStream out, long value) {
        long v = value;
        while (true) {
            if ((v & ~0x7FL) == 0L) {
                out.write((int) v);
                return;
            }
            out.write(((int) v & 0x7F) | 0x80);
            v >>>= 7;
        }
    }
}
