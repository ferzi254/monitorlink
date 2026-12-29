package az.monitorlink.car;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.interfaces.RSAPrivateCrtKey;
import javax.crypto.Cipher;

/**
 * Runs one command on a phone with USB debugging switched on. The phone asks its user whether to
 * trust this monitor's key; without that confirmation nothing is run. Uses no Android classes, so
 * test/AdbTest.java can run it on a computer.
 */
final class Adb {
    /** The two directions of the debugging interface; one call is one USB transfer. */
    interface Port {
        /** Waits at most ms for up to len bytes. Returns 0 when nothing came. */
        int read(byte[] b, int len, int ms) throws IOException;
        void write(byte[] b, int len) throws IOException;
    }

    static final int CNXN = 0x4e584e43, AUTH = 0x48545541, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            CLSE = 0x45534c43, WRTE = 0x45545257;
    static final int TOKEN = 1, SIGNATURE = 2, PUBLIC_KEY = 3;
    private static final int VERSION = 0x01000000, MAX_DATA = 4096;
    private static final int KEY_BYTES = 256;
    /** DER header that turns a 20-byte SHA-1 value into the block RSA signs. */
    private static final byte[] SHA1 = {0x30, 0x21, 0x30, 0x09, 0x06, 0x05, 0x2b, 0x0e, 0x03, 0x02, 0x1a, 0x05, 0x00, 0x04, 0x14};

    static final class Message {
        int command, arg0, arg1;
        byte[] data;
    }

    private Adb() {}

    /**
     * Returns what the command printed. onAsk is called when the phone shows its question; the user
     * then has askMs to answer.
     */
    static String run(Port port, RSAPrivateCrtKey key, String name, String command, Runnable onAsk, long askMs) throws IOException {
        long now = now(), until = now + 15000, resend = 0;
        boolean signed = false, asked = false, heard = false, open = false;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (;; now = now()) {
            if (now > until) throw new IOException(asked && !open ? "not confirmed" : "no answer");
            if (!heard && now >= resend) {
                // Debugging may have started a moment ago and missed the first greeting.
                send(port, CNXN, VERSION, MAX_DATA, bytes("host::\0"));
                resend = now + 3000;
            }
            Message m = receive(port, 1000);
            if (m == null) continue;
            if (m.command == AUTH && m.arg0 == TOKEN && !open) {
                heard = true;
                if (!signed) {
                    signed = true;
                    send(port, AUTH, SIGNATURE, 0, sign(key, m.data));
                } else if (!asked) {
                    asked = true;
                    until = now + askMs;
                    send(port, AUTH, PUBLIC_KEY, 0, bytes(publicKey(key) + " " + name + "\0"));
                    onAsk.run();
                }
            } else if (m.command == CNXN && !open) {
                heard = open = true;
                until = now + 30000;
                send(port, OPEN, 1, 0, bytes("shell:" + command + "\0"));
            } else if (m.command == WRTE && open && m.arg1 == 1) {
                if (out.size() < 65536) out.write(m.data, 0, m.data.length);
                send(port, OKAY, 1, m.arg0, new byte[0]);
            } else if (m.command == CLSE && open && m.arg1 == 1) {
                if (m.arg0 != 0) send(port, CLSE, 1, m.arg0, new byte[0]);
                return new String(out.toByteArray(), StandardCharsets.UTF_8);
            }
        }
    }

    private static long now() { return System.nanoTime() / 1000000; }
    private static byte[] bytes(String s) { return s.getBytes(StandardCharsets.UTF_8); }

    static void send(Port p, int command, int arg0, int arg1, byte[] data) throws IOException {
        int sum = 0;
        for (byte b : data) sum += b & 0xff;
        byte[] head = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(command).putInt(arg0).putInt(arg1).putInt(data.length).putInt(sum).putInt(~command).array();
        p.write(head, head.length);
        if (data.length > 0) p.write(data, data.length);
    }

    /** The next message, or null when nothing (or only the rest of an older conversation) came. */
    static Message receive(Port p, int ms) throws IOException {
        byte[] head = new byte[24];
        int n = p.read(head, head.length, ms);
        if (n != head.length) return null;
        ByteBuffer h = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        Message m = new Message();
        m.command = h.getInt();
        m.arg0 = h.getInt();
        m.arg1 = h.getInt();
        int length = h.getInt();
        h.getInt();
        if (h.getInt() != ~m.command || length < 0 || length > 1 << 20) return null;
        m.data = new byte[length];
        byte[] part = new byte[16384];
        for (int at = 0, idle = 0; at < length; ) {
            n = p.read(part, Math.min(part.length, length - at), 1000);
            if (n <= 0 && ++idle > 3) return null;
            System.arraycopy(part, 0, m.data, at, Math.max(0, n));
            at += Math.max(0, n);
        }
        return m;
    }

    static byte[] sign(RSAPrivateCrtKey key, byte[] token) throws IOException {
        try {
            Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            c.init(Cipher.ENCRYPT_MODE, key);
            c.update(SHA1);
            return c.doFinal(token);
        } catch (GeneralSecurityException e) {
            throw new IOException("sign: " + e, e);
        }
    }

    /** The public half in the layout that Android's debugging service reads, as base64. */
    static String publicKey(RSAPrivateCrtKey key) {
        BigInteger n = key.getModulus(), word = BigInteger.ONE.shiftLeft(32);
        BigInteger rr = BigInteger.ONE.shiftLeft(KEY_BYTES * 16).mod(n);
        byte[] b = ByteBuffer.allocate(12 + KEY_BYTES * 2).order(ByteOrder.LITTLE_ENDIAN)
                .putInt(KEY_BYTES / 4)
                .putInt(n.modInverse(word).negate().intValue())
                .put(little(n)).put(little(rr))
                .putInt(key.getPublicExponent().intValue()).array();
        return base64(b);
    }

    private static byte[] little(BigInteger v) {
        byte[] big = v.toByteArray(), out = new byte[KEY_BYTES];
        for (int i = 0; i < KEY_BYTES && i < big.length; i++) out[i] = big[big.length - 1 - i];
        return out;
    }

    /** java.util.Base64 exists only since Android 8. */
    private static String base64(byte[] b) {
        String set = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < b.length; i += 3) {
            int left = b.length - i;
            int v = (b[i] & 0xff) << 16 | (left > 1 ? b[i + 1] & 0xff : 0) << 8 | (left > 2 ? b[i + 2] & 0xff : 0);
            s.append(set.charAt(v >> 18)).append(set.charAt(v >> 12 & 63))
                    .append(left > 1 ? set.charAt(v >> 6 & 63) : '=').append(left > 2 ? set.charAt(v & 63) : '=');
        }
        return s.toString();
    }
}
