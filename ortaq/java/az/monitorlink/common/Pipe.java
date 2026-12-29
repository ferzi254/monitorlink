package az.monitorlink.common;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;

/** One bidirectional byte stream: a TCP socket, a Bluetooth RFCOMM socket or a USB accessory. */
public final class Pipe implements Closeable {
    public static final int WIFI = 1;
    public static final int BLUETOOTH = 2;
    public static final int USB = 3;

    public final int kind;
    public final InputStream in;
    public final OutputStream out;
    /** How long the peer may stay silent before the handshake is abandoned. */
    public final int helloTimeoutMs;
    private final Closeable closer;

    public Pipe(int kind, InputStream in, OutputStream out, int helloTimeoutMs, Closeable closer) {
        this.kind = kind;
        this.in = in;
        this.out = out;
        this.helloTimeoutMs = helloTimeoutMs;
        this.closer = closer;
    }

    @Override public void close() {
        try { closer.close(); } catch (IOException | RuntimeException ignored) { }
    }

    /** True for addresses of private networks, that is, not reached over the internet. */
    public static boolean isLocal(InetAddress a) {
        return a.isSiteLocalAddress() || a.isLoopbackAddress() || a.isLinkLocalAddress();
    }

    /**
     * USB accessory reads must always offer a full 16 KB buffer, otherwise the kernel drops the part
     * of the packet that does not fit. Unlike BufferedInputStream this never calls available(),
     * which the accessory device does not support.
     */
    public static final class ChunkInput extends InputStream {
        public static final int CHUNK = 16384;
        private final InputStream src;
        private final byte[] buf = new byte[CHUNK];
        private int pos, end;

        public ChunkInput(InputStream src) { this.src = src; }

        private boolean fill() throws IOException {
            while (pos >= end) {
                int n = src.read(buf, 0, CHUNK);
                if (n < 0) return false;
                pos = 0;
                end = n;
            }
            return true;
        }

        @Override public int read() throws IOException {
            return fill() ? buf[pos++] & 0xff : -1;
        }

        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) return 0;
            if (!fill()) return -1;
            int n = Math.min(len, end - pos);
            System.arraycopy(buf, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override public void close() throws IOException { src.close(); }
    }
}
