package az.monitorlink.common;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayDeque;
import java.util.Locale;
import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * An authenticated, encrypted message connection over any {@link Pipe}.
 *
 * Frame: 'M' 'L' type(1) reserved(1) length(4) body. The first connection between two devices is
 * confirmed with a 6-digit code shown on the monitor; after that a stored key is used.
 */
public final class Link {
    public static final int ROLE_PHONE = 1;
    public static final int ROLE_MONITOR = 2;

    public interface Identity {
        /** 16 random bytes, constant for this installation. */
        byte[] selfId();
        String selfName();
        /** Stored key for this peer, or null when not paired. */
        byte[] pairKey(String peerId);
        void savePairKey(String peerId, String peerName, byte[] key);
    }

    public interface PairingUi {
        /** Monitor: show this code to the user. */
        void showCode(String code, String peerName);
        /** Phone: open the prompt for the code shown on the monitor. */
        void askCode(String peerName);
        /** Phone: the typed code, or null when nothing was typed within waitMs. Throws when cancelled. */
        String pollCode(long waitMs) throws IOException;
        /** The code prompt is no longer needed. */
        void codeDone();
    }

    public interface Listener {
        void onMessage(int type, In body) throws IOException;
    }

    /** The peer refused us, or could not prove that it knows the code/key. */
    public static final class PairingException extends IOException {
        /** True when a stored key was refused (as opposed to a mistyped code). */
        public final boolean storedKey;
        public final String peerId;
        PairingException(String msg, boolean storedKey, String peerId) {
            super(msg);
            this.storedKey = storedKey;
            this.peerId = peerId;
        }
    }

    private static final int HEADER = 8;
    private static final int TAG = 16;
    private static final int MAX_BODY = 4 << 20;
    private static final int USB_PACKET = 512;
    private static final long PING_MS = 2000;
    private static final long SILENCE_MS = 10000;
    private static final byte[] EMPTY = new byte[0];

    private static final class Frame {
        final int type;
        final byte[] body;
        Frame(int type, byte[] body) { this.type = type; this.body = body; }
    }

    private final Pipe pipe;
    private final int role;
    private String peerId = "";
    private String peerName = "";

    private final Object writeLock = new Object();
    private Cipher enc, dec;
    private SecretKeySpec encKey, decKey;
    private long encSeq, decSeq;

    private final Object queueLock = new Object();
    private final ArrayDeque<Frame> control = new ArrayDeque<>();
    private final ArrayDeque<Frame> audio = new ArrayDeque<>();
    private final ArrayDeque<Frame> video = new ArrayDeque<>();
    private final ArrayDeque<Frame> bulk = new ArrayDeque<>();
    private int picks;
    private boolean waitKeyFrame = true;
    private int maxVideoFrames = 8;

    private volatile long lastRx = now();
    private volatile long silenceLimit;
    private volatile boolean watchPaused;
    private volatile boolean closing;
    private volatile boolean closed;
    private volatile String endReason;

    private Link(Pipe pipe, int role) {
        this.pipe = pipe;
        this.role = role;
        this.silenceLimit = pipe.helloTimeoutMs;
    }

    private static long now() { return System.nanoTime() / 1000000L; }

    public int kind() { return pipe.kind; }
    public String peerId() { return peerId; }
    public String peerName() { return peerName; }
    public boolean isClosed() { return closed; }

    // ---------------------------------------------------------------- handshake

    /** Performs the handshake. The pipe is closed when this throws. */
    public static Link open(Pipe pipe, int role, Identity me, PairingUi ui) throws IOException {
        Link l = new Link(pipe, role);
        l.thread("ml-watch", l::watch);
        try {
            l.handshake(me, ui);
        } catch (IOException e) {
            l.shut(e.getMessage());
            throw e;
        } catch (GeneralSecurityException | RuntimeException e) {
            l.shut(e.toString());
            throw new IOException("handshake: " + e, e);
        }
        l.lastRx = now();
        l.silenceLimit = SILENCE_MS;
        l.thread("ml-send", l::sendLoop);
        return l;
    }

    private void handshake(Identity me, PairingUi ui) throws IOException, GeneralSecurityException {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair own = gen.generateKeyPair();
        byte[] nonce = new byte[16];
        new SecureRandom().nextBytes(nonce);
        byte[] myHello = new Out(256).u8(Proto.VERSION).u8(role).raw(me.selfId()).str(me.selfName())
                .bytes(own.getPublic().getEncoded()).raw(nonce).done();
        writeFrame(Proto.HELLO, myHello);

        // USB may still hold frames of an earlier session: skip everything up to a HELLO.
        Frame f;
        do { f = readFrame(true); } while (f.type != Proto.HELLO);
        byte[] peerHello = f.body;
        In in = new In(peerHello);
        if (in.u8() != Proto.VERSION) throw new IOException("Telefon və monitordakı proqram versiyaları fərqlidir");
        if (in.u8() == role) throw new IOException("Hər iki cihazda eyni proqram quraşdırılıb");
        peerId = hex(in.raw(16));
        peerName = in.str();
        PublicKey peerKey = KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(in.bytes()));

        KeyAgreement ka = KeyAgreement.getInstance("ECDH");
        ka.init(own.getPrivate());
        ka.doPhase(peerKey, true);
        byte[] shared = ka.generateSecret();

        MessageDigest sha = MessageDigest.getInstance("SHA-256");
        sha.update(role == ROLE_MONITOR ? myHello : peerHello);
        sha.update(role == ROLE_MONITOR ? peerHello : myHello);
        byte[] transcript = sha.digest();

        byte[] stored = me.pairKey(peerId);
        writeFrame(Proto.HAVE_KEY, new byte[] {(byte) (stored != null ? 1 : 0)});
        boolean peerHas = new In(expect(Proto.HAVE_KEY, false)).u8() == 1;
        boolean useStored = stored != null && peerHas;

        byte[] secret = stored;
        boolean prompted = false;
        byte[] prk;
        try {
            if (!useStored) {
                prompted = true;
                if (role == ROLE_MONITOR) {
                    String code = String.format(Locale.ROOT, "%06d", new SecureRandom().nextInt(1000000));
                    ui.showCode(code, peerName);
                    secret = code.getBytes("US-ASCII");
                } else {
                    ui.askCode(peerName);
                    watchPaused = true;
                    String code;
                    while ((code = ui.pollCode(PING_MS)) == null) writeFrame(Proto.PAD, EMPTY);
                    lastRx = now();
                    watchPaused = false;
                    secret = code.trim().getBytes("US-ASCII");
                }
            }
            if (!useStored) compareCode(secret, transcript);
            prk = hmac(secret, shared, transcript);
            byte[] phoneProof = hmac(prk, ascii("phone"));
            byte[] monitorProof = hmac(prk, ascii("monitor"));
            if (role == ROLE_PHONE) {
                writeFrame(Proto.PROOF, phoneProof);
                if (!MessageDigest.isEqual(monitorProof, expect(Proto.PROOF, useStored))) {
                    throw new PairingException("Monitor tanınmadı", useStored, peerId);
                }
            } else {
                if (!MessageDigest.isEqual(phoneProof, expect(Proto.PROOF, useStored))) {
                    writeFrame(Proto.REJECT, EMPTY);
                    throw new PairingException("Kod səhvdir", useStored, peerId);
                }
                writeFrame(Proto.PROOF, monitorProof);
            }
        } finally {
            watchPaused = false;
            if (prompted) ui.codeDone();
        }

        if (!useStored) me.savePairKey(peerId, peerName, hmac(prk, ascii("pair")));
        SecretKeySpec p2m = new SecretKeySpec(hmac(prk, ascii("p2m")), 0, 16, "AES");
        SecretKeySpec m2p = new SecretKeySpec(hmac(prk, ascii("m2p")), 0, 16, "AES");
        enc = Cipher.getInstance("AES/GCM/NoPadding");
        dec = Cipher.getInstance("AES/GCM/NoPadding");
        encKey = role == ROLE_PHONE ? p2m : m2p;
        decKey = role == ROLE_PHONE ? m2p : p2m;
    }

    /**
     * Shows each other that both know the code, two bits at a time. Each side first binds itself to
     * its two bits and only then reveals them, so somebody between the two devices must guess every
     * pair of bits in advance. Without this the code could be found by trying all of them offline.
     */
    private void compareCode(byte[] secret, byte[] transcript) throws IOException, GeneralSecurityException {
        int code = -1; // no code has these bits
        String typed = new String(secret, "US-ASCII");
        if (typed.matches("[0-9]{6}")) code = Integer.parseInt(typed);
        SecureRandom random = new SecureRandom();
        for (int i = 0; i < 20; i += 2) {
            byte part = (byte) (code >> i & 3);
            byte[] nonce = new byte[16];
            random.nextBytes(nonce);
            byte[] mine = hmac(nonce, transcript, new byte[] {(byte) role, (byte) i, part});
            if (role == ROLE_PHONE) writeFrame(Proto.BIND, mine);
            byte[] theirs = expect(Proto.BIND, false);
            if (role == ROLE_MONITOR) writeFrame(Proto.BIND, mine);
            else writeFrame(Proto.REVEAL, nonce);
            byte[] shown = expect(Proto.REVEAL, false);
            if (shown.length != 16 || !MessageDigest.isEqual(theirs,
                    hmac(shown, transcript, new byte[] {(byte) (ROLE_PHONE + ROLE_MONITOR - role), (byte) i, part}))) {
                writeFrame(Proto.REJECT, EMPTY);
                throw new PairingException("Kod səhvdir", false, peerId);
            }
            if (role == ROLE_MONITOR) writeFrame(Proto.REVEAL, nonce);
        }
    }

    private byte[] expect(int type, boolean storedKey) throws IOException {
        Frame f = readFrame(false);
        if (f.type == Proto.REJECT) {
            throw new PairingException(storedKey ? "Cütləşmə köhnəlib" : "Kod səhvdir", storedKey, peerId);
        }
        if (f.type != type) throw new IOException("unexpected frame " + f.type);
        return f.body;
    }

    private static byte[] ascii(String s) throws IOException { return s.getBytes("US-ASCII"); }

    private static byte[] hmac(byte[] key, byte[]... parts) throws GeneralSecurityException {
        Mac m = Mac.getInstance("HmacSHA256");
        m.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, "HmacSHA256"));
        for (byte[] p : parts) m.update(p);
        return m.doFinal();
    }

    public static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte v : b) s.append(Character.forDigit((v >> 4) & 15, 16)).append(Character.forDigit(v & 15, 16));
        return s.toString();
    }

    public static byte[] unhex(String s) {
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    // ---------------------------------------------------------------- framing

    private static void header(byte[] f, int at, int type, int len) {
        f[at] = 'M';
        f[at + 1] = 'L';
        f[at + 2] = (byte) type;
        f[at + 3] = 0;
        f[at + 4] = (byte) (len >> 24);
        f[at + 5] = (byte) (len >> 16);
        f[at + 6] = (byte) (len >> 8);
        f[at + 7] = (byte) len;
    }

    private static GCMParameterSpec iv(long seq) {
        byte[] n = new byte[12];
        for (int i = 0; i < 8; i++) n[11 - i] = (byte) (seq >> (8 * i));
        return new GCMParameterSpec(TAG * 8, n);
    }

    private void writeFrame(int type, byte[] body) throws IOException {
        synchronized (writeLock) {
            boolean seal = encKey != null && type != Proto.PAD;
            int len = body.length + (seal ? TAG : 0);
            // A USB transfer whose size is a multiple of the packet size has no visible end on the
            // other side, so such frames get an empty PAD frame appended.
            boolean pad = (HEADER + len) % USB_PACKET == 0;
            byte[] f = new byte[HEADER + len + (pad ? HEADER : 0)];
            header(f, 0, type, len);
            if (seal) {
                try {
                    enc.init(Cipher.ENCRYPT_MODE, encKey, iv(encSeq++));
                    enc.updateAAD(f, 0, HEADER);
                    enc.doFinal(body, 0, body.length, f, HEADER);
                } catch (GeneralSecurityException e) {
                    throw new IOException("encrypt: " + e, e);
                }
            } else {
                System.arraycopy(body, 0, f, HEADER, body.length);
            }
            if (pad) header(f, HEADER + len, Proto.PAD, 0);
            pipe.out.write(f, 0, f.length);
            pipe.out.flush();
        }
    }

    private void readFully(byte[] b, int off, int len) throws IOException {
        while (len > 0) {
            int n = pipe.in.read(b, off, len);
            if (n < 0) throw new IOException("Bağlantı kəsildi");
            off += n;
            len -= n;
            lastRx = now();
        }
    }

    private final byte[] head = new byte[HEADER];

    private static int length(byte[] h) {
        return ((h[4] & 0xff) << 24) | ((h[5] & 0xff) << 16) | ((h[6] & 0xff) << 8) | (h[7] & 0xff);
    }

    private static boolean valid(byte[] h) {
        int n = length(h);
        return h[0] == 'M' && h[1] == 'L' && h[3] == 0 && n >= 0 && n <= MAX_BODY;
    }

    /** Reads the next frame, skipping PAD. With hunt, garbage before a valid header is skipped too. */
    private Frame readFrame(boolean hunt) throws IOException {
        for (;;) {
            readFully(head, 0, HEADER);
            while (!valid(head)) {
                if (!hunt) throw new IOException("bad frame header");
                System.arraycopy(head, 1, head, 0, HEADER - 1);
                readFully(head, HEADER - 1, 1);
            }
            int type = head[2] & 0xff;
            byte[] body = new byte[length(head)];
            readFully(body, 0, body.length);
            if (type == Proto.PAD) continue;
            if (decKey != null) {
                try {
                    dec.init(Cipher.DECRYPT_MODE, decKey, iv(decSeq++));
                    dec.updateAAD(head, 0, HEADER);
                    body = dec.doFinal(body);
                } catch (GeneralSecurityException e) {
                    throw new IOException("decrypt: " + e, e);
                }
            }
            return new Frame(type, body);
        }
    }

    // ---------------------------------------------------------------- sending

    /** Queues a message that must arrive (input, state). */
    public void send(int type, byte[] body) {
        synchronized (queueLock) {
            control.add(new Frame(type, body));
            queueLock.notifyAll();
        }
    }

    public void send(int type) { send(type, EMPTY); }

    /** Queues a low priority message (application icons). */
    public void sendBulk(int type, byte[] body) {
        synchronized (queueLock) {
            bulk.add(new Frame(type, body));
            queueLock.notifyAll();
        }
    }

    /** Queues sound; the oldest chunks are dropped when the connection cannot keep up. */
    public void sendAudio(byte[] pcm) {
        synchronized (queueLock) {
            while (audio.size() >= 10) audio.poll();
            audio.add(new Frame(Proto.AUDIO, pcm));
            queueLock.notifyAll();
        }
    }

    public void setMaxVideoFrames(int n) { synchronized (queueLock) { maxVideoFrames = n; } }

    /** Announces a new stream; frames of the previous one that are still queued are discarded. */
    public void sendVideoConfig(byte[] body) {
        synchronized (queueLock) {
            video.clear();
            waitKeyFrame = true;
            control.add(new Frame(Proto.VIDEO_CONFIG, body));
            queueLock.notifyAll();
        }
    }

    /**
     * Queues a video frame. Returns false when it was dropped because the connection is too slow;
     * the caller must then produce a key frame.
     */
    public boolean sendVideo(byte[] body, boolean keyFrame) {
        synchronized (queueLock) {
            if (keyFrame) {
                video.clear();
                waitKeyFrame = false;
            } else if (waitKeyFrame) {
                return false;
            } else if (video.size() >= maxVideoFrames) {
                video.clear();
                waitKeyFrame = true;
                return false;
            }
            video.add(new Frame(Proto.VIDEO, body));
            queueLock.notifyAll();
            return true;
        }
    }

    private Frame next(long waitMs) throws InterruptedException {
        long until = now() + waitMs;
        synchronized (queueLock) {
            for (;;) {
                if (closed) return null;
                if (!control.isEmpty()) return control.poll();
                if (!audio.isEmpty()) return audio.poll();
                // Every fourth pick lets icons through even when video saturates the connection.
                if (!bulk.isEmpty() && (video.isEmpty() || (++picks & 3) == 0)) return bulk.poll();
                if (!video.isEmpty()) return video.poll();
                long left = until - now();
                if (left <= 0) return null;
                queueLock.wait(left);
            }
        }
    }

    private void sendLoop() {
        try {
            while (!closed) {
                Frame f = next(PING_MS);
                if (closed) return;
                if (f == null) writeFrame(Proto.PING, EMPTY);
                else writeFrame(f.type, f.body);
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            shut(e.getMessage());
        }
    }

    // ---------------------------------------------------------------- receiving and closing

    /** Reads messages on the calling thread until the connection ends. Returns the reason. */
    public String run(Listener l) {
        try {
            while (!closed) {
                Frame f = readFrame(false);
                if (f.type == Proto.PING) continue;
                if (f.type == Proto.BYE) {
                    String why = new In(f.body).str();
                    if (!closing) {
                        // Lets a reader that is blocked on the USB accessory finish on the other side.
                        try { writeFrame(Proto.BYE, new Out().str(why).done()); } catch (IOException ignored) { }
                    }
                    shut(why);
                    break;
                }
                l.onMessage(f.type, new In(f.body));
            }
        } catch (IOException | RuntimeException e) {
            shut(e.getMessage() != null ? e.getMessage() : e.toString());
        }
        return endReason;
    }

    /** Says goodbye and closes. May block for up to half a second; do not call on the UI thread. */
    public void close(String reason) {
        if (closed || closing) return;
        closing = true;
        synchronized (queueLock) {
            control.clear();
            audio.clear();
            video.clear();
            bulk.clear();
            control.add(new Frame(Proto.BYE, new Out().str(reason).done()));
            queueLock.notifyAll();
            long until = now() + 500;
            try {
                while (!closed && now() < until) queueLock.wait(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        shut(reason);
    }

    public void closeAsync(final String reason) { thread("ml-close", () -> close(reason)); }

    private void shut(String reason) {
        synchronized (queueLock) {
            if (closed) return;
            endReason = reason;
            closed = true;
            queueLock.notifyAll();
        }
        pipe.close();
    }

    private void watch() {
        try {
            while (!closed) {
                Thread.sleep(500);
                if (!watchPaused && now() - lastRx > silenceLimit) {
                    shut("Qarşı tərəf cavab vermir");
                }
            }
        } catch (InterruptedException ignored) { }
    }

    private void thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }
}
