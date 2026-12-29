package az.monitorlink.phone;

import az.monitorlink.common.Pipe;
import java.io.BufferedInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;

/**
 * A small web server that shows the phone in the browser of a monitor on which nothing can be
 * installed. A page must first present the code shown on the phone. No Android classes are used, so
 * test/BrowserTest.java can run it on a computer.
 */
final class BrowserServer implements Closeable {
    static final int PORT = 8080;

    interface Host {
        /** A JPEG newer than seen[0], or the current one after waitMs; null when there is none yet. */
        byte[] frame(long[] seen, long waitMs) throws InterruptedException;
        void touch(int[] ids, int[] xs, int[] ys);
        void key(int code);
        void launch(String component);
        String appsJson();
        byte[] icon(int index);
        boolean controlEnabled();
        /** "own": a display of the browser's own, "mirror": the phone's screen, "wait": nothing until start(). */
        String mode();
        /** Begins to make pictures. Returns why this is not possible, or an empty string. May block for some seconds. */
        String start();
        /** Somebody is there; the phone must not fall asleep before the answer. */
        void visitor();
        /** Whether a code may be typed now. */
        boolean pairing();
        /** Whether a browser that has typed the code gets a key, so that it needs no code the next time. */
        boolean remembers();
        void remember(String keyHash);
        boolean knows(String keyHash);
        /** The size of the picture's place on the page, in pixels. */
        void size(int width, int height);
        /** A sentence for the user that was not shown yet, or an empty string. */
        String notice();
        /** The code to be typed changed, or a browser got in. */
        void changed(String code, boolean connected);
    }

    private static final int MAX_BODY = 4096;
    private static final int MAX_SESSIONS = 4;

    private final Host host;
    private final byte[] page;
    private final byte[] apk;
    private final ServerSocket server;
    private final SecureRandom random = new SecureRandom();
    private final Semaphore slots = new Semaphore(24);
    /** Token -> last picture number that this browser has received. */
    private final Map<String, long[]> sessions = new LinkedHashMap<>();
    private final Set<Socket> sockets = new HashSet<>();
    private String code;
    /** Held while somebody tries a code; never while pictures are waited for. */
    private final Object loginLock = new Object();
    private int wrong;

    /** apk is the monitor application, offered for download to monitors that run Android. */
    BrowserServer(Host host, byte[] page, byte[] apk, int port) throws IOException {
        this.host = host;
        this.page = page;
        this.apk = apk;
        this.server = new ServerSocket(port, 16);
        newCode();
        Thread t = new Thread(this::accept, "ml-web");
        t.setDaemon(true);
        t.start();
    }

    int port() { return server.getLocalPort(); }
    synchronized String code() { return code; }

    private synchronized void newCode() {
        code = String.format(Locale.ROOT, "%06d", random.nextInt(1000000));
    }

    private void accept() {
        while (!server.isClosed()) {
            final Socket s;
            try { s = server.accept(); } catch (IOException e) { break; }
            // Never answer the mobile network, only devices on the same Wi-Fi or hotspot.
            if (!Pipe.isLocal(s.getInetAddress()) || !slots.tryAcquire()) {
                try { s.close(); } catch (IOException ignored) { }
                continue;
            }
            host.visitor();
            synchronized (sockets) { sockets.add(s); }
            Thread t = new Thread(() -> {
                try { serve(s); } catch (IOException | InterruptedException | RuntimeException ignored) { }
                finally {
                    try { s.close(); } catch (IOException ignored) { }
                    synchronized (sockets) { sockets.remove(s); }
                    slots.release();
                }
            }, "ml-web-client");
            t.setDaemon(true);
            t.start();
        }
    }

    private void serve(Socket s) throws IOException, InterruptedException {
        s.setTcpNoDelay(true);
        s.setSoTimeout(20000);
        InputStream in = new BufferedInputStream(s.getInputStream(), 8192);
        OutputStream out = s.getOutputStream();
        while (!server.isClosed()) {
            String request = line(in);
            if (request == null) return;
            host.visitor();
            String[] r = request.split(" ");
            if (r.length < 3) return;
            int length = 0;
            boolean keep = r[2].equals("HTTP/1.1");
            for (String h; !(h = String.valueOf(line(in))).isEmpty(); ) {
                if (h.equals("null")) return;
                String l = h.toLowerCase(Locale.ROOT);
                if (l.startsWith("content-length:")) length = Integer.parseInt(l.substring(15).trim());
                if (l.startsWith("connection:") && l.contains("close")) keep = false;
            }
            if (length < 0 || length > MAX_BODY) return;
            byte[] body = new byte[length];
            for (int n, at = 0; at < length; at += n) {
                n = in.read(body, at, length - at);
                if (n < 0) return;
            }
            handle(out, r[0], r[1], new String(body, StandardCharsets.UTF_8), keep);
            if (!keep) return;
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder b = new StringBuilder();
        for (int c; (c = in.read()) != '\n'; ) {
            if (c < 0 || b.length() > 4096) return null;
            if (c != '\r') b.append((char) c);
        }
        return b.toString();
    }

    private void handle(OutputStream out, String method, String target, String body, boolean keep)
            throws IOException, InterruptedException {
        int q = target.indexOf('?');
        String path = q < 0 ? target : target.substring(0, q);
        String query = q < 0 ? "" : target.substring(q + 1);
        boolean post = method.equals("POST");

        if (path.equals("/") || path.equals("/index.html")) {
            reply(out, "200 OK", "text/html; charset=utf-8", page, keep);
            return;
        }
        if (path.equals("/MonitorLink-Monitor.apk")) {
            reply(out, "200 OK", "application/vnd.android.package-archive", apk, keep);
            return;
        }
        if (path.equals("/login") && post) {
            if (!host.pairing()) {
                text(out, "423 Locked", "", keep);
                return;
            }
            String answer = login(body.trim());
            if (answer == null) text(out, "403 Forbidden", "", keep);
            else text(out, "200 OK", answer, keep);
            return;
        }
        if (path.equals("/resume") && post) {
            // The key is far too long to be guessed, so this needs no delay.
            if (!host.knows(hash(body.trim()))) {
                text(out, "403 Forbidden", "", keep);
                return;
            }
            host.changed(code(), true);
            text(out, "200 OK", newSession(), keep);
            return;
        }
        long[] seen;
        synchronized (this) { seen = sessions.get(param(query, "t")); }
        if (seen == null) {
            boolean known = path.equals("/login") || path.equals("/resume");
            text(out, known ? "405 Method Not Allowed" : "401 Unauthorized", "", keep);
        } else if (path.equals("/frame")) {
            byte[] jpeg;
            synchronized (seen) { jpeg = host.frame(seen, 1000); }
            if (jpeg == null) text(out, "503 Service Unavailable", "", keep);
            else reply(out, "200 OK", "image/jpeg", jpeg, keep);
        } else if (path.equals("/input") && post) {
            input(body);
            text(out, "200 OK", host.controlEnabled() ? "1" : "0", keep);
        } else if (path.equals("/mode")) {
            text(out, "200 OK", host.mode(), keep);
        } else if (path.equals("/start") && post) {
            String why = host.start();
            text(out, why.isEmpty() ? "200 OK" : "409 Conflict", why, keep);
        } else if (path.equals("/notice")) {
            text(out, "200 OK", host.notice(), keep);
        } else if (path.equals("/apps")) {
            reply(out, "200 OK", "application/json; charset=utf-8", host.appsJson().getBytes(StandardCharsets.UTF_8), keep);
        } else if (path.equals("/icon")) {
            byte[] png = host.icon(number(param(query, "i")));
            if (png == null) text(out, "404 Not Found", "", keep);
            else reply(out, "200 OK", "image/png", png, keep);
        } else {
            text(out, "404 Not Found", "", keep);
        }
    }

    /** A new token, and after a space the key to come back with when this browser is to be remembered. */
    private String login(String typed) throws InterruptedException {
        String answer = null;
        String next;
        synchronized (loginLock) {
            if (typed.equals(code())) {
                answer = newSession();
                if (host.remembers()) {
                    String key = secret(32);
                    host.remember(hash(key));
                    answer += ' ' + key;
                    // A code that lets somebody in for good is used only once.
                    newCode();
                }
                wrong = 0;
            } else {
                // Guessing is slowed down for everybody, and the code changes after a few attempts.
                Thread.sleep(700);
                if (++wrong >= 5) {
                    newCode();
                    wrong = 0;
                }
            }
            next = code();
        }
        host.changed(next, answer != null);
        return answer;
    }

    private String newSession() {
        String token = secret(16);
        synchronized (this) {
            while (sessions.size() >= MAX_SESSIONS) {
                Iterator<String> i = sessions.keySet().iterator();
                i.next();
                i.remove();
            }
            sessions.put(token, new long[] {0});
        }
        return token;
    }

    private String secret(int bytes) {
        byte[] b = new byte[bytes];
        random.nextBytes(b);
        return hex(b);
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte v : b) s.append(String.format(Locale.ROOT, "%02x", v & 0xff));
        return s.toString();
    }

    /** Only this is stored in the phone, so that a stored value cannot be used to get in. */
    private static String hash(String key) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Ends all sessions; browsers that are remembered can come back, others need a code. */
    synchronized void forget() { sessions.clear(); }

    /**
     * One command per line: "T" followed by "id,x,y" for each finger that is down (none = all lifted),
     * "K" and a key code, "L" and the component to open, or "S" and the "width,height" of the picture.
     */
    private void input(String body) {
        for (String l : body.split("\n")) {
            if (l.isEmpty()) continue;
            String a = l.substring(1).trim();
            switch (l.charAt(0)) {
                case 'T': {
                    String[] f = a.isEmpty() ? new String[0] : a.split(";");
                    if (f.length > 10) return;
                    int[] id = new int[f.length], x = new int[f.length], y = new int[f.length];
                    for (int i = 0; i < f.length; i++) {
                        String[] v = f[i].split(",");
                        id[i] = Integer.parseInt(v[0]);
                        x[i] = Math.max(0, Math.min(65535, Integer.parseInt(v[1])));
                        y[i] = Math.max(0, Math.min(65535, Integer.parseInt(v[2])));
                    }
                    host.touch(id, x, y);
                    break;
                }
                case 'K': host.key(number(a)); break;
                case 'L': host.launch(a); break;
                case 'S': {
                    String[] v = a.split(",");
                    if (v.length == 2) host.size(Math.min(8192, number(v[0])), Math.min(8192, number(v[1])));
                    break;
                }
                default: break;
            }
        }
    }

    private static int number(String s) {
        try { return Integer.parseInt(s); } catch (NumberFormatException e) { return -1; }
    }

    private static String param(String query, String name) {
        for (String p : query.split("&")) if (p.startsWith(name + "=")) return p.substring(name.length() + 1);
        return "";
    }

    private static void text(OutputStream out, String status, String body, boolean keep) throws IOException {
        reply(out, status, "text/plain; charset=utf-8", body.getBytes(StandardCharsets.UTF_8), keep);
    }

    private static void reply(OutputStream out, String status, String type, byte[] body, boolean keep) throws IOException {
        byte[] head = ("HTTP/1.1 " + status + "\r\nContent-Type: " + type + "\r\nContent-Length: " + body.length
                + "\r\nCache-Control: no-store, no-cache\r\nPragma: no-cache\r\nReferrer-Policy: no-referrer"
                + "\r\nX-Frame-Options: DENY\r\nX-Content-Type-Options: nosniff\r\nConnection: "
                + (keep ? "keep-alive" : "close") + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] all = new byte[head.length + body.length];
        System.arraycopy(head, 0, all, 0, head.length);
        System.arraycopy(body, 0, all, head.length, body.length);
        out.write(all);
        out.flush();
    }

    @Override public void close() {
        try { server.close(); } catch (IOException ignored) { }
        synchronized (this) { sessions.clear(); }
        // Otherwise a browser would go on talking to this server when another one has taken its place.
        synchronized (sockets) {
            for (Socket s : sockets) try { s.close(); } catch (IOException ignored) { }
        }
    }

    /** Escapes a string for JSON. */
    static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c < 32 || c == '<' || c == 0x2028 || c == 0x2029) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        return b.append('"').toString();
    }
}
