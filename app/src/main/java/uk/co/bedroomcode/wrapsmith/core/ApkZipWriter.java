package uk.co.bedroomcode.wrapsmith.core;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Minimal zip writer for APKs: sizes are always known up front (no data descriptors)
 * and stored entries are 4-byte aligned, like zipalign.
 */
public final class ApkZipWriter implements Closeable {

    private static final int ALIGN_EXTRA_ID = 0xd935;

    private static final class Entry {
        String name; int method; long crc; int csize; int usize; long offset; int flags;
    }

    private final OutputStream out;
    private final List<Entry> entries = new ArrayList<>();
    private final Set<String> names = new HashSet<>();
    private long offset;

    public ApkZipWriter(OutputStream out) {
        this.out = out;
    }

    public void add(String name, byte[] data, boolean store) throws IOException {
        if (!names.add(name)) throw new IOException("Duplicate entry: " + name);
        CRC32 crc = new CRC32();
        crc.update(data);
        byte[] payload;
        int method;
        if (store) {
            payload = data;
            method = 0;
        } else {
            payload = deflate(data);
            method = 8;
        }
        byte[] nameBytes = name.getBytes(StandardCharsets.UTF_8);

        byte[] extra = new byte[0];
        if (method == 0) {
            long dataStart = offset + 30 + nameBytes.length;
            int pad = (int) ((4 - (dataStart % 4)) % 4);
            if (pad != 0) {
                int len = 6;
                while ((len - pad) % 4 != 0) len++;
                ByteBuffer eb = ByteBuffer.allocate(len).order(ByteOrder.LITTLE_ENDIAN);
                eb.putShort((short) ALIGN_EXTRA_ID);
                eb.putShort((short) (len - 4));
                eb.putShort((short) 4);
                extra = eb.array();
            }
        }

        Entry e = new Entry();
        e.name = name; e.method = method; e.crc = crc.getValue();
        e.csize = payload.length; e.usize = data.length; e.offset = offset; e.flags = 0x0800;
        entries.add(e);

        ByteBuffer h = ByteBuffer.allocate(30).order(ByteOrder.LITTLE_ENDIAN);
        h.putInt(0x04034b50);
        h.putShort((short) 20);
        h.putShort((short) e.flags);
        h.putShort((short) method);
        h.putShort((short) 0);       // time
        h.putShort((short) 0x0021);  // date 1980-01-01
        h.putInt((int) e.crc);
        h.putInt(e.csize);
        h.putInt(e.usize);
        h.putShort((short) nameBytes.length);
        h.putShort((short) extra.length);
        write(h.array());
        write(nameBytes);
        write(extra);
        write(payload);
    }

    private static byte[] deflate(byte[] data) {
        Deflater d = new Deflater(Deflater.BEST_COMPRESSION, true);
        try {
            d.setInput(data);
            d.finish();
            ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.max(64, data.length / 2));
            byte[] buf = new byte[16384];
            while (!d.finished()) {
                int n = d.deflate(buf);
                bo.write(buf, 0, n);
            }
            return bo.toByteArray();
        } finally {
            d.end();
        }
    }

    private void write(byte[] b) throws IOException {
        out.write(b);
        offset += b.length;
    }

    @Override
    public void close() throws IOException {
        long cdStart = offset;
        for (Entry e : entries) {
            byte[] nameBytes = e.name.getBytes(StandardCharsets.UTF_8);
            ByteBuffer c = ByteBuffer.allocate(46).order(ByteOrder.LITTLE_ENDIAN);
            c.putInt(0x02014b50);
            c.putShort((short) 20);
            c.putShort((short) 20);
            c.putShort((short) e.flags);
            c.putShort((short) e.method);
            c.putShort((short) 0);
            c.putShort((short) 0x0021);
            c.putInt((int) e.crc);
            c.putInt(e.csize);
            c.putInt(e.usize);
            c.putShort((short) nameBytes.length);
            c.putShort((short) 0); // extra
            c.putShort((short) 0); // comment
            c.putShort((short) 0); // disk
            c.putShort((short) 0); // internal attrs
            c.putInt(0);           // external attrs
            c.putInt((int) e.offset);
            write(c.array());
            write(nameBytes);
        }
        long cdSize = offset - cdStart;
        ByteBuffer end = ByteBuffer.allocate(22).order(ByteOrder.LITTLE_ENDIAN);
        end.putInt(0x06054b50);
        end.putShort((short) 0);
        end.putShort((short) 0);
        end.putShort((short) entries.size());
        end.putShort((short) entries.size());
        end.putInt((int) cdSize);
        end.putInt((int) cdStart);
        end.putShort((short) 0);
        write(end.array());
        out.flush();
        out.close();
    }
}
