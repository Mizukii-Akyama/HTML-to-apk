package com.h2a.builder;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Edits a compiled (binary) AndroidManifest.xml: replaces whole strings in its string pool
 * and sets android:versionCode. Pure Java, no Android dependencies.
 */
public final class AxmlPatcher {
    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int RES_XML_RESOURCE_MAP_TYPE = 0x0180;
    private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;
    private static final int UTF8_FLAG = 0x100;
    private static final int SORTED_FLAG = 0x1;
    private static final int ATTR_VERSION_CODE = 0x0101021b;
    private static final int TYPE_INT_DEC = 0x10;

    private AxmlPatcher() {}

    /**
     * @param replacements exact string -> new string; every key must be present in the pool
     * @param versionCode  new android:versionCode, or 0 to keep it
     */
    public static byte[] patch(byte[] in, Map<String, String> replacements, int versionCode) {
        ByteBuffer b = ByteBuffer.wrap(in).order(ByteOrder.LITTLE_ENDIAN);
        if (u16(b, 0) != RES_XML_TYPE) throw new IllegalArgumentException("Not a binary XML file");
        int fileHeaderSize = u16(b, 2);
        int pool = fileHeaderSize;
        if (u16(b, pool) != RES_STRING_POOL_TYPE) throw new IllegalArgumentException("String pool not found");
        int poolHeaderSize = u16(b, pool + 2);
        int poolSize = b.getInt(pool + 4);
        int count = b.getInt(pool + 8);
        int styleCount = b.getInt(pool + 12);
        int flags = b.getInt(pool + 16);
        int stringsStart = b.getInt(pool + 20);
        int stylesStart = b.getInt(pool + 24);
        boolean utf8 = (flags & UTF8_FLAG) != 0;

        List<String> strings = new ArrayList<>(count);
        int offsetsAt = pool + poolHeaderSize;
        for (int i = 0; i < count; i++) {
            int p = pool + stringsStart + b.getInt(offsetsAt + i * 4);
            strings.add(utf8 ? readUtf8(in, p) : readUtf16(b, p));
        }

        for (Map.Entry<String, String> e : replacements.entrySet()) {
            boolean found = false;
            for (int i = 0; i < count; i++) {
                if (strings.get(i).equals(e.getKey())) {
                    strings.set(i, e.getValue());
                    found = true;
                }
            }
            if (!found) throw new IllegalStateException("Template is damaged: string not found: " + e.getKey());
        }

        // Encode strings
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offsets = new int[count];
        for (int i = 0; i < count; i++) {
            offsets[i] = data.size();
            if (utf8) writeUtf8(data, strings.get(i));
            else writeUtf16(data, strings.get(i));
        }
        while (data.size() % 4 != 0) data.write(0);
        byte[] stringData = data.toByteArray();

        // Styles are copied as-is
        int[] styleOffsets = new int[styleCount];
        byte[] styleData = new byte[0];
        if (styleCount > 0) {
            int styleOffsetsAt = offsetsAt + count * 4;
            for (int i = 0; i < styleCount; i++) styleOffsets[i] = b.getInt(styleOffsetsAt + i * 4);
            int from = pool + stylesStart;
            int to = pool + poolSize;
            styleData = new byte[to - from];
            System.arraycopy(in, from, styleData, 0, styleData.length);
        }

        int newHeader = 28;
        int newStringsStart = newHeader + count * 4 + styleCount * 4;
        int newStylesStart = styleCount > 0 ? newStringsStart + stringData.length : 0;
        int newPoolSize = newStringsStart + stringData.length + styleData.length;

        int restFrom = pool + poolSize;
        int restLen = in.length - restFrom;
        int total = fileHeaderSize + newPoolSize + restLen;

        ByteBuffer out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        out.put(in, 0, fileHeaderSize);
        out.putInt(4, total);
        out.position(fileHeaderSize);
        out.putShort((short) RES_STRING_POOL_TYPE);
        out.putShort((short) newHeader);
        out.putInt(newPoolSize);
        out.putInt(count);
        out.putInt(styleCount);
        out.putInt(flags & ~SORTED_FLAG);
        out.putInt(newStringsStart);
        out.putInt(newStylesStart);
        for (int o : offsets) out.putInt(o);
        for (int o : styleOffsets) out.putInt(o);
        out.put(stringData);
        out.put(styleData);
        out.put(in, restFrom, restLen);

        if (versionCode > 0) setVersionCode(out, fileHeaderSize + newPoolSize, total, versionCode);
        return out.array();
    }

    private static void setVersionCode(ByteBuffer b, int from, int end, int versionCode) {
        int[] resIds = new int[0];
        int p = from;
        boolean done = false;
        while (p + 8 <= end) {
            int type = u16(b, p);
            int headerSize = u16(b, p + 2);
            int size = b.getInt(p + 4);
            if (size <= 0) break;
            if (type == RES_XML_RESOURCE_MAP_TYPE) {
                int n = (size - headerSize) / 4;
                resIds = new int[n];
                for (int i = 0; i < n; i++) resIds[i] = b.getInt(p + headerSize + i * 4);
            } else if (type == RES_XML_START_ELEMENT_TYPE && !done) {
                int ext = p + headerSize;
                int attrStart = u16(b, ext + 8);
                int attrSize = u16(b, ext + 10);
                int attrCount = u16(b, ext + 12);
                for (int i = 0; i < attrCount; i++) {
                    int a = ext + attrStart + i * attrSize;
                    int nameIdx = b.getInt(a + 4);
                    if (nameIdx >= 0 && nameIdx < resIds.length && resIds[nameIdx] == ATTR_VERSION_CODE) {
                        b.putInt(a + 8, -1);               // rawValue: none
                        b.put(a + 15, (byte) TYPE_INT_DEC); // dataType
                        b.putInt(a + 16, versionCode);      // data
                        done = true;
                    }
                }
                if (done) return;
            }
            p += size;
        }
    }

    private static int u16(ByteBuffer b, int p) {
        return b.getShort(p) & 0xffff;
    }

    private static String readUtf8(byte[] in, int p) {
        int c = in[p++] & 0xff;
        if ((c & 0x80) != 0) p++;
        int len = in[p++] & 0xff;
        if ((len & 0x80) != 0) len = ((len & 0x7f) << 8) | (in[p++] & 0xff);
        return new String(in, p, len, StandardCharsets.UTF_8);
    }

    private static String readUtf16(ByteBuffer b, int p) {
        int len = u16(b, p);
        p += 2;
        if ((len & 0x8000) != 0) {
            len = ((len & 0x7fff) << 16) | u16(b, p);
            p += 2;
        }
        char[] cs = new char[len];
        for (int i = 0; i < len; i++) cs[i] = (char) u16(b, p + i * 2);
        return new String(cs);
    }

    private static void writeLen8(ByteArrayOutputStream o, int v) {
        if (v > 0x7f) {
            o.write(((v >> 8) & 0x7f) | 0x80);
            o.write(v & 0xff);
        } else {
            o.write(v);
        }
    }

    private static void writeUtf8(ByteArrayOutputStream o, String s) {
        byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
        if (s.length() > 0x7fff || bytes.length > 0x7fff) throw new IllegalArgumentException("String too long");
        writeLen8(o, s.length());
        writeLen8(o, bytes.length);
        o.write(bytes, 0, bytes.length);
        o.write(0);
    }

    private static void writeU16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >> 8) & 0xff);
    }

    private static void writeUtf16(ByteArrayOutputStream o, String s) {
        int len = s.length();
        if (len > 0x7fff) {
            writeU16(o, ((len >> 16) & 0x7fff) | 0x8000);
            writeU16(o, len & 0xffff);
        } else {
            writeU16(o, len);
        }
        for (int i = 0; i < len; i++) writeU16(o, s.charAt(i));
        writeU16(o, 0);
    }
}
