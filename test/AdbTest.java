package az.monitorlink.car;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.RSAPublicKeySpec;
import java.util.*;
import java.util.concurrent.*;

/** Plays the phone's side of USB debugging against the monitor's client. */
public final class AdbTest {
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); System.out.println("  ok  " + what); }

    /** One end of a pair; every write is one transfer, as on USB. */
    static final class End implements Adb.Port {
        final BlockingQueue<byte[]> in, out;
        End(BlockingQueue<byte[]> in, BlockingQueue<byte[]> out) { this.in = in; this.out = out; }
        public int read(byte[] b, int len, int ms) throws IOException {
            try {
                byte[] t = in.poll(ms, TimeUnit.MILLISECONDS);
                if (t == null) return 0;
                if (t.length > len) throw new IOException("transfer of " + t.length + " does not fit " + len);
                System.arraycopy(t, 0, b, 0, t.length);
                return t.length;
            } catch (InterruptedException e) { throw new IOException(e); }
        }
        public void write(byte[] b, int len) { out.add(Arrays.copyOf(b, len)); }
    }

    static BigInteger little(ByteBuffer b, int n) {
        byte[] v = new byte[n + 1];
        for (int i = 0; i < n; i++) v[n - i] = b.get();
        return new BigInteger(v);
    }

    /** Reads the key the way Android does and checks its precomputed fields. */
    static PublicKey decode(byte[] text) throws Exception {
        String s = new String(text, StandardCharsets.UTF_8);
        check(s.endsWith(" MonitorLink\0"), "key carries the monitor's name");
        ByteBuffer b = ByteBuffer.wrap(Base64.getDecoder().decode(s.substring(0, s.indexOf(' ')))).order(ByteOrder.LITTLE_ENDIAN);
        check(b.remaining() == 524 && b.getInt() == 64, "key has Android's size");
        int n0inv = b.getInt();
        BigInteger n = little(b, 256), rr = little(b, 256);
        check(n.intValue() * n0inv == -1, "n0inv");
        check(rr.equals(BigInteger.ONE.shiftLeft(4096).mod(n)), "rr");
        return KeyFactory.getInstance("RSA").generatePublic(new RSAPublicKeySpec(n, BigInteger.valueOf(b.getInt())));
    }

    static boolean verify(PublicKey k, byte[] token, byte[] signature) throws Exception {
        javax.crypto.Cipher c = javax.crypto.Cipher.getInstance("RSA/ECB/PKCS1Padding");
        c.init(javax.crypto.Cipher.DECRYPT_MODE, k);
        byte[] d = c.doFinal(signature);
        return d.length == 35 && Arrays.equals(Arrays.copyOfRange(d, 15, 35), token);
    }

    static Adb.Message expect(End e, int command) throws IOException {
        for (int i = 0; i < 10; i++) {
            Adb.Message m = Adb.receive(e, 1000);
            if (m != null && m.command == command) return m;
        }
        throw new IOException("expected " + Integer.toHexString(command));
    }

    /** known: the phone has already been told to trust the key; answer: the user confirms. */
    static String talk(RSAPrivateCrtKey key, PublicKey known, boolean answer, PublicKey[] learned, int[] asked) throws Exception {
        BlockingQueue<byte[]> a = new LinkedBlockingQueue<>(), b = new LinkedBlockingQueue<>();
        End phone = new End(a, b), monitor = new End(b, a);
        // What is left of an earlier conversation must not confuse the new one.
        phone.write(new byte[] {1, 2, 3}, 3);
        Adb.send(phone, Adb.WRTE, 9, 1, "old".getBytes());
        ExecutorService ex = Executors.newSingleThreadExecutor();
        Future<?> side = ex.submit(() -> {
            Adb.Message m = expect(phone, Adb.CNXN);
            check(new String(m.data).equals("host::\0"), "greeting");
            byte[] token = new byte[20];
            new SecureRandom().nextBytes(token);
            Adb.send(phone, Adb.AUTH, Adb.TOKEN, 0, token);
            m = expect(phone, Adb.AUTH);
            check(m.arg0 == Adb.SIGNATURE && m.data.length == 256, "signature first");
            if (known != null) {
                check(verify(known, token, m.data), "signature is right");
            } else {
                Adb.send(phone, Adb.AUTH, Adb.TOKEN, 0, token);
                m = expect(phone, Adb.AUTH);
                check(m.arg0 == Adb.PUBLIC_KEY, "then the key");
                learned[0] = decode(m.data);
                if (!answer) return null;
            }
            Adb.send(phone, Adb.CNXN, 0x01000001, 1 << 20, "device::\0".getBytes());
            m = expect(phone, Adb.OPEN);
            check(new String(m.data).equals("shell:echo x\0"), "command");
            Adb.send(phone, Adb.OKAY, 7, m.arg0, new byte[0]);
            byte[] big = new byte[4096];
            Arrays.fill(big, (byte) 'x');
            Adb.send(phone, Adb.WRTE, 7, m.arg0, big);
            check(expect(phone, Adb.OKAY).arg1 == 7, "output is acknowledged");
            Adb.send(phone, Adb.WRTE, 7, m.arg0, "son".getBytes());
            expect(phone, Adb.OKAY);
            Adb.send(phone, Adb.CLSE, 7, m.arg0, new byte[0]);
            expect(phone, Adb.CLSE);
            return null;
        });
        try {
            return Adb.run(monitor, key, "MonitorLink", "echo x", () -> asked[0]++, 1500);
        } finally {
            side.get(20, TimeUnit.SECONDS);
            ex.shutdown();
        }
    }

    public static void main(String[] args) throws Exception {
        System.out.println("usb debugging client");
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        RSAPrivateCrtKey key = (RSAPrivateCrtKey) g.generateKeyPair().getPrivate();
        PublicKey[] learned = new PublicKey[1];
        int[] asked = new int[1];
        String out = talk(key, null, true, learned, asked);
        check(asked[0] == 1 && out.length() == 4099 && out.endsWith("xson"), "new phone: asked once, output complete");
        out = talk(key, learned[0], true, learned, asked);
        check(asked[0] == 1 && out.endsWith("son"), "known phone: not asked again");
        try {
            talk(key, null, false, learned, asked);
            check(false, "must not run without confirmation");
        } catch (IOException e) {
            check("not confirmed".equals(e.getMessage()), "without confirmation nothing is run");
        }
        System.out.println("BUTUN TESTLER KECDI");
    }
}
