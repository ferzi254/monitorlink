import az.monitorlink.common.*;
import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;

/** Runs the real protocol between two threads over loopback TCP. Started by qur.ps1 -Test. */
public final class LinkTest {
    static final class Id implements Link.Identity {
        final byte[] id = new byte[16];
        final String name;
        final Map<String, byte[]> keys = new ConcurrentHashMap<>();
        Id(String name) { this.name = name; new Random().nextBytes(id); }
        public byte[] selfId() { return id; }
        public String selfName() { return name; }
        public byte[] pairKey(String p) { return keys.get(p); }
        public void savePairKey(String p, String n, byte[] k) { keys.put(p, k); }
    }

    /** Hands the code from the monitor's screen to the phone's prompt. */
    static final class Ui implements Link.PairingUi {
        final BlockingQueue<String> q = new LinkedBlockingQueue<>();
        final int wrong; // digit to change, or -1
        final long typeDelay;
        volatile int shown;
        Ui(int wrong, long typeDelay) { this.wrong = wrong; this.typeDelay = typeDelay; }
        public void showCode(final String code, String peer) {
            shown++;
            final String typed = wrong < 0 ? code
                    : code.substring(0, wrong) + (code.charAt(wrong) == '1' ? "2" : "1") + code.substring(wrong + 1);
            new Thread(() -> { sleep(typeDelay); q.add(typed); }).start();
        }
        public void askCode(String peer) { }
        public String pollCode(long ms) throws IOException {
            try { return q.poll(Math.min(ms, 200), TimeUnit.MILLISECONDS); } catch (InterruptedException e) { throw new IOException(e); }
        }
        public void codeDone() { }
    }

    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException e) { throw new RuntimeException(e); } }
    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); System.out.println("  ok  " + what); }

    static Pipe pipe(final Socket s, int timeout) throws IOException {
        s.setTcpNoDelay(true);
        // ChunkInput is what the USB transport uses, so it is exercised here as well.
        return new Pipe(Pipe.WIFI, new Pipe.ChunkInput(s.getInputStream()), s.getOutputStream(), timeout, s);
    }

    static Socket[] sockets() throws IOException {
        try (ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Socket a = new Socket(ss.getInetAddress(), ss.getLocalPort());
            return new Socket[] {a, ss.accept()};
        }
    }

    static Object[] connect(Id phone, Id monitor, Ui ui, byte[] garbage) throws Exception {
        Socket[] s = sockets();
        if (garbage != null) { s[0].getOutputStream().write(garbage); s[1].getOutputStream().write(garbage); }
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Future<Object> a = ex.submit(() -> { try { return Link.open(pipe(s[0], 3000), Link.ROLE_PHONE, phone, ui); } catch (IOException e) { return e; } });
        Future<Object> b = ex.submit(() -> { try { return Link.open(pipe(s[1], 3000), Link.ROLE_MONITOR, monitor, ui); } catch (IOException e) { return e; } });
        Object[] r = {a.get(20, TimeUnit.SECONDS), b.get(20, TimeUnit.SECONDS)};
        ex.shutdown();
        return r;
    }

    static final class Sink implements Link.Listener {
        final BlockingQueue<Object[]> got = new LinkedBlockingQueue<>();
        final CompletableFuture<String> end = new CompletableFuture<>();
        Sink(Link l) { Thread t = new Thread(() -> end.complete(String.valueOf(l.run(this)))); t.setDaemon(true); t.start(); }
        public void onMessage(int type, In body) { got.add(new Object[] {type, body.rest()}); }
        Object[] take() throws Exception { Object[] o = got.poll(5, TimeUnit.SECONDS); if (o == null) throw new AssertionError("no message"); return o; }
    }

    public static void main(String[] a) throws Exception {
        Id phone = new Id("Telefon Ə"), monitor = new Id("Monitor");

        System.out.println("pairing");
        Object[] r = null;
        boolean refused = true;
        for (int digit = 0; digit < 6; digit++) {
            r = connect(phone, monitor, new Ui(digit, 0), null);
            refused &= r[0] instanceof Link.PairingException && r[1] instanceof Link.PairingException;
        }
        check(refused, "a code with any one digit wrong is refused on both sides");
        check(!((Link.PairingException) r[0]).storedKey, "refusal is reported as a code problem");
        check(phone.keys.isEmpty() && monitor.keys.isEmpty(), "nothing is stored after a wrong code");

        Ui slow = new Ui(-1, 4000);
        r = connect(phone, monitor, slow, null);
        check(r[0] instanceof Link && r[1] instanceof Link, "right code typed after longer than the 3 s silence limit");
        check(phone.keys.size() == 1 && monitor.keys.size() == 1
                && Arrays.equals(phone.keys.values().iterator().next(), monitor.keys.values().iterator().next()), "both sides stored the same key");
        check(((Link) r[1]).peerName().equals("Telefon Ə"), "non-ASCII device name survives");
        ((Link) r[0]).close("x"); ((Link) r[1]).close("x");

        System.out.println("known device, stale USB data in front");
        Ui none = new Ui(-1, 0);
        byte[] stale = new byte[700];
        new Random(5).nextBytes(stale);
        byte[] oldFrame = {'M', 'L', 11, 0, 0, 0, 0, 3, 9, 9, 9};
        byte[] junk = new byte[stale.length + oldFrame.length];
        System.arraycopy(stale, 0, junk, 0, stale.length);
        System.arraycopy(oldFrame, 0, junk, stale.length, oldFrame.length);
        r = connect(phone, monitor, none, junk);
        check(r[0] instanceof Link && r[1] instanceof Link && none.shown == 0, "reconnects without asking for a code");
        Link p = (Link) r[0], m = (Link) r[1];
        Sink ps = new Sink(p), ms = new Sink(m);

        System.out.println("messages");
        Random rnd = new Random(7);
        int[] sizes = {0, 1, 487, 488, 489, 1000, 16360, 16384, 32744, 65536, 700000};
        List<byte[]> sent = new ArrayList<>();
        for (int n : sizes) { byte[] b = new byte[n]; rnd.nextBytes(b); sent.add(b); p.send(Proto.APPS, b); }
        boolean same = true;
        for (byte[] b : sent) same &= Arrays.equals(b, (byte[]) ms.take()[1]);
        check(same, "bodies of all sizes arrive intact, including exact USB packet multiples");
        m.send(Proto.TOUCH, new byte[] {1, 2, 3});
        check(Arrays.equals((byte[]) ps.take()[1], new byte[] {1, 2, 3}), "monitor to phone direction works");

        check(!p.sendVideo(new byte[10], false), "video before a key frame is refused");
        check(p.sendVideo(new byte[] {1}, true) && p.sendVideo(new byte[] {2}, false), "video after a key frame is accepted");
        check(((byte[]) ms.take()[1])[0] == 1 && ((byte[]) ms.take()[1])[0] == 2, "video arrives in order");

        sleep(11000);
        check(!p.isClosed() && !m.isClosed(), "idle connection stays up past the 10 s silence limit");
        m.close(Proto.BYE_USER);
        check(Proto.BYE_USER.equals(ps.end.get(3, TimeUnit.SECONDS)), "goodbye reason reaches the phone");

        System.out.println("slow receiver");
        r = connect(phone, monitor, none, null);
        p = (Link) r[0]; m = (Link) r[1];
        p.setMaxVideoFrames(4);
        check(p.sendVideo(new byte[1000], true), "first key frame");
        boolean dropped = false;
        for (int i = 0; i < 400 && !dropped; i++) dropped = !p.sendVideo(new byte[200000], false);
        check(dropped, "frames are dropped instead of piling up when nobody reads");
        check(!p.sendVideo(new byte[10], false), "stays blocked until a key frame");
        check(p.sendVideo(new byte[10], true), "key frame resumes the stream");
        p.closeAsync("x"); m.closeAsync("x");

        System.out.println("lost key and wrong app");
        monitor.keys.put(Link.hex(phone.id), new byte[32]);
        r = connect(phone, monitor, none, null);
        check(r[0] instanceof Link.PairingException && ((Link.PairingException) r[0]).storedKey, "different stored key is reported as such");
        r = connect(phone, new Id("x"), new Ui(-1, 0), null);
        check(r[0] instanceof Link, "a second monitor can be paired");
        Socket[] s = sockets();
        long t0 = System.nanoTime();
        try { Link.open(pipe(s[0], 1500), Link.ROLE_PHONE, phone, none); check(false, "silent peer"); }
        catch (IOException e) { check((System.nanoTime() - t0) / 1000000 < 4000, "silent peer is abandoned after the timeout"); }

        System.out.println("tampering");
        Socket[] left = sockets(), right = sockets();
        final boolean[] flip = {false};
        relay(left[1], right[0], flip); relay(right[0], left[1], new boolean[1]);
        monitor.keys.put(Link.hex(phone.id), phone.keys.get(Link.hex(monitor.id)));
        ExecutorService ex = Executors.newFixedThreadPool(2);
        Future<Link> fp = ex.submit(() -> Link.open(pipe(left[0], 3000), Link.ROLE_PHONE, phone, none));
        Future<Link> fm = ex.submit(() -> Link.open(pipe(right[1], 3000), Link.ROLE_MONITOR, monitor, none));
        p = fp.get(10, TimeUnit.SECONDS); m = fm.get(10, TimeUnit.SECONDS);
        ms = new Sink(m);
        flip[0] = true;
        p.send(Proto.APPS, new byte[100]);
        check(ms.end.get(5, TimeUnit.SECONDS).startsWith("decrypt") && ms.got.isEmpty(), "a changed byte closes the connection");
        ex.shutdown();

        System.out.println("beacon");
        Beacon b = new Beacon(Link.hex(monitor.id), "Maşın Ekranı", 47800);
        Beacon c = Beacon.decode(Arrays.copyOf(b.encode(), 512), b.encode().length);
        check(c != null && c.id.equals(b.id) && c.name.equals(b.name) && c.port == b.port, "beacon round trip");
        check(Beacon.decode(new byte[] {1, 2, 3}, 3) == null, "foreign datagram is ignored");

        System.out.println("BUTUN TESTLER KECDI");
        System.exit(0);
    }

    static void relay(Socket from, Socket to, boolean[] flip) {
        Thread t = new Thread(() -> {
            try {
                byte[] b = new byte[65536];
                int n;
                while ((n = from.getInputStream().read(b)) > 0) {
                    if (flip[0] && n > 20) b[n - 1] ^= 1;
                    to.getOutputStream().write(b, 0, n);
                }
            } catch (IOException ignored) { }
        });
        t.setDaemon(true);
        t.start();
    }
}
