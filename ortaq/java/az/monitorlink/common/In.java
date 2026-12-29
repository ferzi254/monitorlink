package az.monitorlink.common;

import java.nio.charset.StandardCharsets;

/** Bounds-checked reader for message bodies. Throws IllegalArgumentException on malformed input. */
public final class In {
    public final byte[] data;
    private int pos;

    public In(byte[] data) { this.data = data; }

    private int take(int n) {
        if (n < 0 || n > data.length - pos) throw new IllegalArgumentException("truncated message");
        int p = pos;
        pos += n;
        return p;
    }

    public int position() { return pos; }
    public int left() { return data.length - pos; }

    public int u8() { return data[take(1)] & 0xff; }
    public int u16() { return (u8() << 8) | u8(); }
    public int i32() { return (u16() << 16) | u16(); }
    public long i64() { return ((long) i32() << 32) | (i32() & 0xffffffffL); }

    public byte[] raw(int n) {
        int p = take(n);
        byte[] b = new byte[n];
        System.arraycopy(data, p, b, 0, n);
        return b;
    }

    public byte[] bytes() { return raw(i32()); }
    public byte[] rest() { return raw(left()); }

    public String str() {
        int n = u16();
        int p = take(n);
        return new String(data, p, n, StandardCharsets.UTF_8);
    }
}
