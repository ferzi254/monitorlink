package az.monitorlink.common;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Small growing big-endian buffer used to build message bodies. */
public final class Out {
    private byte[] buf;
    private int len;

    public Out() { this(64); }
    public Out(int capacity) { buf = new byte[Math.max(16, capacity)]; }

    private void need(int n) {
        if (len + n > buf.length) {
            byte[] b = new byte[Math.max(buf.length * 2, len + n)];
            System.arraycopy(buf, 0, b, 0, len);
            buf = b;
        }
    }

    public Out u8(int v) { need(1); buf[len++] = (byte) v; return this; }
    public Out u16(int v) { return u8(v >> 8).u8(v); }
    public Out i32(int v) { return u16(v >> 16).u16(v); }
    public Out i64(long v) { return i32((int) (v >> 32)).i32((int) v); }

    public Out raw(byte[] b) { need(b.length); System.arraycopy(b, 0, buf, len, b.length); len += b.length; return this; }

    public Out raw(ByteBuffer b) {
        int n = b.remaining();
        need(n);
        b.get(buf, len, n);
        len += n;
        return this;
    }

    public Out bytes(byte[] b) { return i32(b.length).raw(b); }

    public Out str(String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        if (b.length > 65535) throw new IllegalArgumentException("string too long");
        return u16(b.length).raw(b);
    }

    public byte[] done() {
        if (len == buf.length) return buf;
        byte[] b = new byte[len];
        System.arraycopy(buf, 0, b, 0, len);
        return b;
    }
}
