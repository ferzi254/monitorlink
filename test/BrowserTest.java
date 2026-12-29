package az.monitorlink.phone;

import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

/**
 * Tests the browser mode's web server. With a second argument "serve" it keeps running on port 8080
 * with a drawn picture instead of a phone, so that the page can be tried in a real browser. A third
 * argument "own" imitates the mode in which the monitor has a display of its own; "wait" does the same,
 * but the page has to begin it, the first attempt fails, and it ends when no picture is asked for.
 */
public final class BrowserTest {
    static final BlockingQueue<String> events = new LinkedBlockingQueue<>();
    static final String[] NAMES = {"Ayarlar", "Brauzer", "Foto", "Hava </script> \"x\"", "Musiqi", "Naviqasiya", "Telefon", "Çox uzun adı olan bir tətbiq", "Şəkillər"};
    static volatile String touches = "";
    static volatile String lastEvent = "-";
    static volatile boolean control = true;
    static volatile boolean own;
    static volatile int width = 1280, height = 576;
    static volatile String opened = "";
    static volatile boolean waiting, pairing = true, remembers;
    static volatile String refusal = "";
    static volatile long asked;
    static volatile int entered;
    static final Set<String> known = ConcurrentHashMap.newKeySet();

    static String picture(long n) {
        if (!own) return "Telefon ekranı\nKadr " + n + "\nSon əmr: " + lastEvent;
        String clock = new java.text.SimpleDateFormat("HH:mm:ss").format(new Date());
        return clock + "\n" + (opened.isEmpty() ? "Menyudan tətbiq seçin" : "Açıq tətbiq: " + opened) + "\nTelefonun ekranı sərbəstdir";
    }

    static byte[] image(int w, int h, String text, String format) {
        BufferedImage i = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = i.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        g.setPaint(new GradientPaint(0, 0, new Color(0x24476b), w, h, new Color(0x7a3b69)));
        g.fillRect(0, 0, w, h);
        g.setColor(Color.WHITE);
        g.setFont(new Font("SansSerif", Font.BOLD, Math.max(12, Math.min(w / 18, h / 12))));
        int y = h / 4;
        for (String l : text.split("\n")) { g.drawString(l, w / 20, y); y += h / 8; }
        g.setColor(Color.ORANGE);
        for (String t : touches.split(";")) {
            if (t.isEmpty()) continue;
            String[] v = t.split(",");
            int x = Integer.parseInt(v[1]) * w / 65536, ty = Integer.parseInt(v[2]) * h / 65536;
            g.fillOval(x - 14, ty - 14, 28, 28);
        }
        g.dispose();
        try { ByteArrayOutputStream o = new ByteArrayOutputStream(); ImageIO.write(i, format, o); return o.toByteArray(); }
        catch (IOException e) { throw new UncheckedIOException(e); }
    }

    static final class Fake implements BrowserServer.Host {
        final long t0 = System.currentTimeMillis();
        public byte[] frame(long[] seen, long waitMs) throws InterruptedException {
            if (waiting) return null;
            asked = System.currentTimeMillis();
            Thread.sleep(50);
            seen[0]++;
            return image(width, height, picture(seen[0]), "jpg");
        }
        public void touch(int[] ids, int[] xs, int[] ys) {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < ids.length; i++) b.append(i > 0 ? ";" : "").append(ids[i]).append(',').append(xs[i]).append(',').append(ys[i]);
            touches = b.toString();
            add("T" + b);
        }
        public void key(int code) { add("K" + code); }
        public void launch(String c) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("n(\\d+)/").matcher(c);
            if (m.find()) opened = NAMES[Integer.parseInt(m.group(1)) % NAMES.length];
            add("L" + c);
        }
        public String mode() { return waiting ? "wait" : own ? "own" : "mirror"; }
        public String start() {
            String why = refusal;
            if (serving) refusal = "";
            if (!why.isEmpty()) return why;
            asked = System.currentTimeMillis();
            waiting = false;
            return "";
        }
        public void visitor() { }
        public boolean pairing() { return pairing; }
        public boolean remembers() { return remembers; }
        public void remember(String h) { known.add(h); }
        public boolean knows(String h) { return known.contains(h); }
        public void size(int w, int h) {
            add("S" + w + "," + h);
            if (!own || w < 160 || h < 160) return;
            double k = Math.min(1, 1280.0 / Math.max(w, h));
            width = (int) (w * k);
            height = (int) (h * k);
        }
        public String notice() { return serving ? "" : "xəbər"; }
        void add(String s) { events.add(s); if (s.length() > 1) lastEvent = s; }
        public String appsJson() {
            StringBuilder b = new StringBuilder("[");
            for (int i = 0; i < 40; i++) b.append(i > 0 ? "," : "").append("{\"c\":\"app.n").append(i).append("/.Main\",\"n\":")
                    .append(BrowserServer.quote(NAMES[i % NAMES.length])).append('}');
            return b.append(']').toString();
        }
        public byte[] icon(int i) { return i < 0 || i >= 40 ? null : image(96, 96, "" + i, "png"); }
        public boolean controlEnabled() { return control; }
        public void changed(String code, boolean in) { if (in) entered++; if (serving) System.out.println("kod " + code + " daxil=" + in); }
    }

    static boolean serving;
    static int port;

    static Object[] http(String method, String path, String body) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + path).openConnection();
        c.setRequestMethod(method);
        c.setReadTimeout(5000);
        if (body != null) { c.setDoOutput(true); c.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8)); }
        int s = c.getResponseCode();
        InputStream in = s < 400 ? c.getInputStream() : c.getErrorStream();
        return new Object[] {s, in == null ? new byte[0] : in.readAllBytes()};
    }

    static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); System.out.println("  ok  " + what); }

    public static void main(String[] a) throws Exception {
        byte[] page = Files.readAllBytes(Paths.get(a[0]));
        serving = a.length > 1;
        own = a.length > 2;
        BrowserServer s = new BrowserServer(new Fake(), page, new byte[] {'P', 'K'}, serving ? BrowserServer.PORT : 0);
        port = s.port();
        if (serving) {
            System.out.println("kod " + s.code());
            if (a.length > 2 && a[2].equals("wait")) {
                waiting = remembers = true;
                refusal = "Ayrı ekran hazır deyil (sınaq üçün birinci cəhd alınmır)";
            }
            while (true) {
                Thread.sleep(500);
                if (remembers && !waiting && System.currentTimeMillis() - asked > 8000) waiting = true;
            }
        }

        System.out.println("browser server");
        check((int) http("GET", "/", null)[0] == 200, "page is served");
        check(((byte[]) http("GET", "/MonitorLink-Monitor.apk", null)[1]).length == 2, "monitor application can be downloaded");
        for (String p : new String[] {"/frame", "/apps", "/icon?i=0", "/frame?t=", "/frame?t=abc"}) check((int) http("GET", p, null)[0] == 401, p + " needs a login");
        check((int) http("POST", "/input", "K2")[0] == 401 && events.isEmpty(), "input needs a login");
        String first = s.code(), bad = first.equals("000000") ? "000001" : "000000";
        check((int) http("POST", "/login", bad)[0] == 403, "wrong code is refused");
        ExecutorService ex = Executors.newFixedThreadPool(4);
        java.util.List<Future<Object[]>> f = new ArrayList<>();
        for (int i = 0; i < 4; i++) f.add(ex.submit(() -> http("POST", "/login", bad)));
        for (Future<Object[]> x : f) check((int) x.get()[0] == 403, "wrong code is refused again");
        ex.shutdown();
        check(!s.code().equals(first), "code changes after five wrong attempts");
        check((int) http("POST", "/login", first)[0] == 403, "old code no longer works");
        Object[] r = http("POST", "/login", s.code());
        String t = new String((byte[]) r[1]);
        check((int) r[0] == 200 && t.length() == 32, "right code gives a token");
        byte[] jpg = (byte[]) http("GET", "/frame?t=" + t, null)[1];
        check(ImageIO.read(new ByteArrayInputStream(jpg)).getWidth() == 1280, "picture arrives as JPEG");
        check(((byte[]) http("GET", "/icon?t=" + t + "&i=3", null)[1]).length > 100 && (int) http("GET", "/icon?t=" + t + "&i=99", null)[0] == 404, "icons");
        http("POST", "/input?t=" + t, "T1,10,20;2,70000,-5\nT\nK1\nLcom.x/.Y");
        check(events.poll().equals("T1,10,20;2,65535,0") && events.poll().equals("T") && events.poll().equals("K1") && events.poll().equals("Lcom.x/.Y"), "touch, key and launch, out-of-range values clamped");
        http("POST", "/input?t=" + t, "S800,480\nSx\nS1,2,3");
        check(events.poll().equals("S800,480") && events.isEmpty(), "picture size, malformed ones ignored");
        check(new String((byte[]) http("GET", "/mode?t=" + t, null)[1]).equals("mirror"), "copy of the phone by default");
        own = true;
        check(new String((byte[]) http("GET", "/mode?t=" + t, null)[1]).equals("own"), "own display is announced");
        check(new String((byte[]) http("GET", "/notice?t=" + t, null)[1], StandardCharsets.UTF_8).equals("xəbər"), "notice for the user");
        check((int) http("GET", "/mode", null)[0] == 401 && (int) http("GET", "/notice", null)[0] == 401, "both need a login");
        try { http("POST", "/input?t=" + t, "Tgarbage"); } catch (IOException ignored) { }
        try (Socket raw = new Socket("127.0.0.1", port)) { raw.getOutputStream().write("GET / HTTP/1.1\r\nContent-Length: 99999999\r\n\r\n".getBytes()); check(raw.getInputStream().read() < 0, "oversized request is dropped"); }
        check((int) http("GET", "/apps?t=" + t, null)[0] == 200, "server survives malformed input");
        check(BrowserServer.quote("a\"\\\n<ə").equals("\"a\\\"\\\\\\u000a\\u003cə\""), "JSON escaping");

        check(new String((byte[]) http("POST", "/login", s.code())[1]).length() == 32, "no key unless the phone remembers browsers");
        remembers = true;
        String code = s.code();
        String[] both = new String((byte[]) http("POST", "/login", code)[1]).split(" ");
        check(both.length == 2 && both[1].length() == 64, "a remembered browser also gets a key");
        check(known.size() == 1 && !known.contains(both[1]), "the phone keeps only a hash of the key");
        check(!s.code().equals(code) && (int) http("POST", "/login", code)[0] == 403, "such a code works only once");
        check((int) http("POST", "/resume", both[1].replace(both[1].charAt(0), 'z'))[0] == 403 && (int) http("POST", "/resume", "")[0] == 403
                && (int) http("POST", "/resume", known.iterator().next())[0] == 403, "wrong keys are refused, the stored hash too");
        check((int) http("GET", "/resume", null)[0] == 405, "a key is never taken from an address");
        int before = entered;
        r = http("POST", "/resume", both[1]);
        check(entered == before + 1, "the phone learns that the browser is back");
        String back = new String((byte[]) r[1]);
        check((int) r[0] == 200 && back.length() == 32 && !back.equals(both[0]), "the key opens a new session without a code");
        pairing = false;
        check((int) http("POST", "/login", s.code())[0] == 423, "no code is accepted while nobody looks at the phone");
        check((int) http("POST", "/resume", both[1])[0] == 200, "a remembered browser gets in all the same");
        pairing = true;

        waiting = true;
        check(new String((byte[]) http("GET", "/mode?t=" + back, null)[1]).equals("wait") && (int) http("GET", "/frame?t=" + back, null)[0] == 503, "nothing is shown while the phone waits");
        check((int) http("POST", "/start", "")[0] == 401 && (int) http("POST", "/start?t=abc", "")[0] == 401 && waiting, "a stranger cannot begin");
        check((int) http("GET", "/start?t=" + back, null)[0] == 404 && waiting, "opening an address does not begin");
        refusal = "hazır deyil";
        r = http("POST", "/start?t=" + back, "");
        check((int) r[0] == 409 && new String((byte[]) r[1], StandardCharsets.UTF_8).equals(refusal), "the browser is told why it cannot begin");
        refusal = "";
        check((int) http("POST", "/start?t=" + back, "")[0] == 200 && (int) http("GET", "/frame?t=" + back, null)[0] == 200, "the browser begins, pictures arrive");

        known.clear();
        s.forget();
        check((int) http("GET", "/mode?t=" + back, null)[0] == 401 && (int) http("POST", "/resume", both[1])[0] == 403, "a forgotten browser is out at once");
        try (Socket kept = new Socket("127.0.0.1", port)) {
            kept.setSoTimeout(3000);
            kept.getOutputStream().write("GET /mode HTTP/1.1\r\n\r\n".getBytes());
            check(kept.getInputStream().read() == 'H', "connection stays open");
            s.close();
            while (kept.getInputStream().read() >= 0) { }
            check(true, "closing the server ends open connections");
        }
        new BrowserServer(new Fake(), page, new byte[0], port).close();
        check(true, "another server can take the place at once");
        System.out.println("BUTUN TESTLER KECDI");
        System.exit(0);
    }
}
