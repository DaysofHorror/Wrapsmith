package uk.co.bedroomcode.wrapsmith.core;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Patches a compiled (binary) AndroidManifest.xml.
 *
 * New strings are appended to the string pool (existing ones are never edited, because
 * aapt may share one string between several attributes), then the relevant attributes
 * are pointed at them. Everything after the string pool is copied byte-for-byte apart
 * from the attribute values we change in place.
 */
public final class AxmlPatcher {

    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int RES_XML_RESOURCE_MAP_TYPE = 0x0180;
    private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;

    private static final int UTF8_FLAG = 1 << 8;
    private static final int SORTED_FLAG = 1;

    private static final int TYPE_STRING = 0x03;
    private static final int TYPE_INT_DEC = 0x10;

    private static final int ATTR_LABEL = 0x01010001;
    private static final int ATTR_NAME = 0x01010003;
    private static final int ATTR_VERSION_CODE = 0x0101021b;
    private static final int ATTR_VERSION_NAME = 0x0101021c;

    private final List<String> strings = new ArrayList<>();
    private int[] resourceIds = new int[0];

    private AxmlPatcher() {}

    public static byte[] patch(byte[] axml, String newPackage, String newLabel,
                               int versionCode, String versionName) throws IOException {
        return new AxmlPatcher().run(axml, newPackage, newLabel, versionCode, versionName);
    }

    /** Reads the package name (useful for tests and sanity checks). */
    public static String readPackage(byte[] axml) throws IOException {
        AxmlPatcher p = new AxmlPatcher();
        final String[] found = {null};
        p.walk(axml, (elementName, attrName, attrId, buf, attrOff) -> {
            if ("manifest".equals(elementName) && "package".equals(attrName)) {
                found[0] = p.strings.get(buf.getInt(attrOff + 8));
            }
        });
        return found[0];
    }

    private interface AttrVisitor {
        void visit(String elementName, String attrName, int attrId, ByteBuffer buf, int attrOff) throws IOException;
    }

    private static ByteBuffer le(byte[] b) {
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
    }

    private int poolStart;
    private int poolEnd;
    private int poolFlags;
    private int styleCount;
    private byte[] styleOffsets = new byte[0];
    private byte[] styleData = new byte[0];

    private boolean loaded;

    private void load(byte[] axml) throws IOException {
        ByteBuffer buf = le(axml);
        if (axml.length < 8 || (buf.getShort(0) & 0xffff) != RES_XML_TYPE) throw new IOException("Not a binary XML file");
        poolStart = buf.getShort(2) & 0xffff;
        if ((buf.getShort(poolStart) & 0xffff) != RES_STRING_POOL_TYPE) throw new IOException("String pool missing");
        readPool(buf, poolStart);
        poolEnd = poolStart + buf.getInt(poolStart + 4);
        loaded = true;
    }

    private void walk(byte[] axml, AttrVisitor visitor) throws IOException {
        if (!loaded) load(axml);
        ByteBuffer buf = le(axml);
        int pos = poolEnd;
        while (pos + 8 <= axml.length) {
            int type = buf.getShort(pos) & 0xffff;
            int hdr = buf.getShort(pos + 2) & 0xffff;
            int size = buf.getInt(pos + 4);
            if (size < 8 || pos + size > axml.length) throw new IOException("Bad chunk at " + pos);
            if (type == RES_XML_RESOURCE_MAP_TYPE) {
                int n = (size - hdr) / 4;
                resourceIds = new int[n];
                for (int i = 0; i < n; i++) resourceIds[i] = buf.getInt(pos + hdr + i * 4);
            } else if (type == RES_XML_START_ELEMENT_TYPE) {
                int ext = pos + hdr;
                int nameIdx = buf.getInt(ext + 4);
                int attrStart = buf.getShort(ext + 8) & 0xffff;
                int attrSize = buf.getShort(ext + 10) & 0xffff;
                int attrCount = buf.getShort(ext + 12) & 0xffff;
                String elementName = str(nameIdx);
                for (int i = 0; i < attrCount; i++) {
                    int a = ext + attrStart + i * attrSize;
                    int an = buf.getInt(a + 4);
                    int id = (an >= 0 && an < resourceIds.length) ? resourceIds[an] : 0;
                    visitor.visit(elementName, str(an), id, buf, a);
                }
            }
            pos += size;
        }
    }

    private String str(int idx) {
        return (idx >= 0 && idx < strings.size()) ? strings.get(idx) : null;
    }

    private byte[] run(byte[] axml, String pkg, String label, int versionCode, String versionName) throws IOException {
        byte[] out = axml.clone();
        final String[] oldPackage = {null};
        // First pass: find the old package so relative class names can be expanded.
        walk(out, (el, an, id, buf, a) -> {
            if ("manifest".equals(el) && "package".equals(an)) oldPackage[0] = str(buf.getInt(a + 8));
        });
        if (oldPackage[0] == null) throw new IOException("Manifest has no package attribute");

        final int pkgIdx = add(pkg);
        final int labelIdx = label != null ? add(label) : -1;
        final int vnIdx = versionName != null ? add(versionName) : -1;

        walk(out, (el, an, id, buf, a) -> {
            if ("manifest".equals(el)) {
                if ("package".equals(an)) setString(buf, a, pkgIdx);
                else if (id == ATTR_VERSION_CODE || "versionCode".equals(an)) setInt(buf, a, versionCode);
                else if (vnIdx >= 0 && (id == ATTR_VERSION_NAME || "versionName".equals(an))) setString(buf, a, vnIdx);
            } else if ("application".equals(el) && labelIdx >= 0 && (id == ATTR_LABEL || "label".equals(an))) {
                setString(buf, a, labelIdx);
            } else if (isComponent(el) && (id == ATTR_NAME || "name".equals(an))) {
                // A relative class name (".Foo" or "Foo") would resolve against the NEW package.
                int raw = buf.getInt(a + 8);
                String v = str(raw);
                if (v != null && (v.startsWith(".") || !v.contains("."))) {
                    String full = oldPackage[0] + (v.startsWith(".") ? v : "." + v);
                    setString(buf, a, add(full));
                }
            }
        });
        // Re-read nothing: `strings` now holds old + appended strings.
        return rebuild(out);
    }

    private static boolean isComponent(String el) {
        return "activity".equals(el) || "activity-alias".equals(el) || "service".equals(el)
                || "receiver".equals(el) || "provider".equals(el) || "application".equals(el);
    }

    private int add(String s) {
        strings.add(s);
        return strings.size() - 1;
    }

    private static void setString(ByteBuffer buf, int a, int idx) {
        buf.putInt(a + 8, idx);          // rawValue
        buf.putShort(a + 12, (short) 8); // Res_value.size
        buf.put(a + 14, (byte) 0);
        buf.put(a + 15, (byte) TYPE_STRING);
        buf.putInt(a + 16, idx);
    }

    private static void setInt(ByteBuffer buf, int a, int value) {
        buf.putInt(a + 8, -1);
        buf.putShort(a + 12, (short) 8);
        buf.put(a + 14, (byte) 0);
        buf.put(a + 15, (byte) TYPE_INT_DEC);
        buf.putInt(a + 16, value);
    }

    // ---- string pool -----------------------------------------------------------------

    private void readPool(ByteBuffer buf, int p) throws IOException {
        strings.clear();
        int hdr = buf.getShort(p + 2) & 0xffff;
        int size = buf.getInt(p + 4);
        int count = buf.getInt(p + 8);
        styleCount = buf.getInt(p + 12);
        poolFlags = buf.getInt(p + 16);
        int stringsStart = buf.getInt(p + 20);
        int stylesStart = buf.getInt(p + 24);
        boolean utf8 = (poolFlags & UTF8_FLAG) != 0;
        for (int i = 0; i < count; i++) {
            int off = p + stringsStart + buf.getInt(p + hdr + i * 4);
            strings.add(utf8 ? readUtf8(buf, off) : readUtf16(buf, off));
        }
        if (styleCount > 0) {
            styleOffsets = new byte[styleCount * 4];
            int so = p + hdr + count * 4;
            for (int i = 0; i < styleOffsets.length; i++) styleOffsets[i] = buf.get(so + i);
            int from = p + stylesStart, to = p + size;
            styleData = new byte[to - from];
            for (int i = 0; i < styleData.length; i++) styleData[i] = buf.get(from + i);
        } else {
            styleOffsets = new byte[0];
            styleData = new byte[0];
        }
    }

    private static String readUtf8(ByteBuffer buf, int off) {
        int b = buf.get(off) & 0xff;
        off += (b & 0x80) != 0 ? 2 : 1;          // UTF-16 length (ignored)
        int len = buf.get(off) & 0xff;
        if ((len & 0x80) != 0) {
            len = ((len & 0x7f) << 8) | (buf.get(off + 1) & 0xff);
            off += 2;
        } else {
            off += 1;
        }
        byte[] bytes = new byte[len];
        for (int i = 0; i < len; i++) bytes[i] = buf.get(off + i);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static String readUtf16(ByteBuffer buf, int off) {
        int len = buf.getShort(off) & 0xffff;
        off += 2;
        if ((len & 0x8000) != 0) {
            len = ((len & 0x7fff) << 16) | (buf.getShort(off) & 0xffff);
            off += 2;
        }
        char[] c = new char[len];
        for (int i = 0; i < len; i++) c[i] = (char) (buf.getShort(off + i * 2) & 0xffff);
        return new String(c);
    }

    private byte[] encodePool() {
        boolean utf8 = (poolFlags & UTF8_FLAG) != 0;
        ByteArrayOutputStream data = new ByteArrayOutputStream();
        int[] offsets = new int[strings.size()];
        for (int i = 0; i < strings.size(); i++) {
            offsets[i] = data.size();
            String s = strings.get(i);
            if (utf8) {
                byte[] b = s.getBytes(StandardCharsets.UTF_8);
                writeLen8(data, s.length());
                writeLen8(data, b.length);
                data.write(b, 0, b.length);
                data.write(0);
            } else {
                int n = s.length();
                if (n > 0x7fff) {
                    writeU16(data, 0x8000 | (n >>> 16));
                    writeU16(data, n & 0xffff);
                } else {
                    writeU16(data, n);
                }
                for (int k = 0; k < n; k++) writeU16(data, s.charAt(k));
                writeU16(data, 0);
            }
        }
        while (data.size() % 4 != 0) data.write(0);
        byte[] stringData = data.toByteArray();

        int headerSize = 28;
        int stringsStart = headerSize + strings.size() * 4 + styleCount * 4;
        int stylesStart = styleCount > 0 ? stringsStart + stringData.length : 0;
        int total = stringsStart + stringData.length + styleData.length;

        ByteBuffer b = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        b.putShort((short) RES_STRING_POOL_TYPE);
        b.putShort((short) headerSize);
        b.putInt(total);
        b.putInt(strings.size());
        b.putInt(styleCount);
        b.putInt(poolFlags & ~SORTED_FLAG);
        b.putInt(stringsStart);
        b.putInt(stylesStart);
        for (int o : offsets) b.putInt(o);
        b.put(styleOffsets);
        b.put(stringData);
        b.put(styleData);
        return b.array();
    }

    private static void writeLen8(ByteArrayOutputStream o, int len) {
        if (len > 0x7fff) throw new IllegalArgumentException("String too long");
        if (len > 0x7f) {
            o.write(0x80 | (len >>> 8));
            o.write(len & 0xff);
        } else {
            o.write(len);
        }
    }

    private static void writeU16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xff);
        o.write((v >>> 8) & 0xff);
    }

    private byte[] rebuild(byte[] patched) {
        byte[] pool = encodePool();
        int tailLen = patched.length - poolEnd;
        int total = poolStart + pool.length + tailLen;
        ByteBuffer b = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN);
        b.put(patched, 0, poolStart);
        b.putInt(4, total);
        b.position(poolStart);
        b.put(pool);
        b.put(patched, poolEnd, tailLen);
        return b.array();
    }
}
