package az.monitorlink.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import az.monitorlink.common.In;
import az.monitorlink.common.Link;
import az.monitorlink.common.Out;
import az.monitorlink.common.Pipe;
import az.monitorlink.common.Proto;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;

/** The application's side of the connection to the helper process (ShellMain). */
final class Helper implements Link.Listener {
    interface Events {
        /** Fatal means that the helper cannot make a picture at all. */
        void onHelperError(boolean fatal, String text);
        void onHelperGone(Helper h);
    }

    /** Result of the last check, for the settings page. */
    static volatile boolean alive;

    private final Link link;
    private final Events events;
    /** The monitor that currently receives the picture. */
    private volatile Link out;
    /** What still arrives of the previous picture is of no use to a new receiver. */
    private volatile boolean leftovers;
    private final Object frameLock = new Object();
    private byte[] frame;
    private long frameNumber, answers;

    private Helper(Link link, Events events) {
        this.link = link;
        this.events = events;
    }

    static boolean possible() { return Build.VERSION.SDK_INT >= 29; }

    static void store(Context c, String key, int port) {
        prefs(c).edit().putString("key", key).putInt("port", port).commit();
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("helper", Context.MODE_PRIVATE); }

    private static Link open(Context c) throws IOException {
        String key = prefs(c).getString("key", null);
        if (key == null) throw new IOException("helper was never started");
        Socket s = new Socket();
        try {
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress("127.0.0.1", prefs(c).getInt("port", 0)), 700);
            return Link.open(new Pipe(Pipe.WIFI, s.getInputStream(), s.getOutputStream(), 2500, s),
                    Link.ROLE_PHONE, new HelperKey(Link.unhex(key)), null);
        } catch (IOException | IllegalArgumentException e) {
            s.close();
            throw new IOException("helper is not running", e);
        }
    }

    /** Checks whether the helper process is alive. Not for the UI thread. */
    static boolean running(Context c) {
        boolean now = false;
        if (possible() && prefs(c).contains("key")) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress("127.0.0.1", prefs(c).getInt("port", 0)), 700);
                now = true;
            } catch (IOException | IllegalArgumentException ignored) { }
        }
        if (now != alive) {
            alive = now;
            Status.changed();
        }
        return now;
    }

    static void refresh(Context c) {
        final Context app = c.getApplicationContext();
        new Thread(() -> running(app), "ml-helper-check").start();
    }

    static Helper connect(Context c, Events e) throws IOException {
        final Helper h = new Helper(open(c), e);
        Thread t = new Thread(() -> {
            h.link.run(h);
            e.onHelperGone(h);
        }, "ml-helper");
        t.setDaemon(true);
        t.start();
        return h;
    }

    boolean isClosed() { return link.isClosed(); }

    /** Also closes everything that is open on the monitor's display. */
    void close() {
        out = null;
        link.close(Proto.BYE_USER);
    }

    /** The monitor is gone for now; what is open on its display stays open for a while. */
    void pause() {
        out = null;
        link.send(Proto.H_STOP);
    }

    void video(Link to, int[] size, int fps, double bitsPerPixel, int maxBitrate) {
        leftovers = true;
        out = to;
        link.send(Proto.H_VIDEO, new Out().i32(size[0]).i32(size[1]).i32(fps)
                .i32((int) (bitsPerPixel * 1000)).i32(maxBitrate).done());
    }

    void audio() { link.send(Proto.H_AUDIO); }
    void jpeg(int[] size, int quality) { link.send(Proto.H_JPEG, new Out().i32(size[0]).i32(size[1]).i32(quality).done()); }
    void resize(int[] size) { link.send(Proto.H_SIZE, new Out().i32(size[0]).i32(size[1]).done()); }

    /** Touch, key, launch and key frame requests are passed on exactly as the monitor sent them. */
    void pass(int type, byte[] body) { link.send(type, body); }

    /** Same contract as JpegStreamer.next. */
    byte[] nextFrame(long[] seen, long waitMs) throws InterruptedException {
        long until = SystemClock.elapsedRealtime() + waitMs + 500;
        link.send(Proto.H_JPEG_WANT, new Out().i64(seen[0]).done());
        synchronized (frameLock) {
            // The helper has already waited; when it answers with the same picture, nothing changed.
            long before = answers;
            while ((frame == null || frameNumber <= seen[0]) && answers == before) {
                long left = until - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                frameLock.wait(left);
            }
            seen[0] = frameNumber;
            return frame;
        }
    }

    @Override public void onMessage(int type, In in) {
        Link to = out;
        switch (type) {
            case Proto.VIDEO_CONFIG:
                leftovers = false;
                if (to != null) to.sendVideoConfig(in.data);
                break;
            case Proto.VIDEO:
                if (to != null && !leftovers && in.data.length > 0 && !to.sendVideo(in.data, in.data[0] == 1)) link.send(Proto.H_SLOW);
                break;
            case Proto.AUDIO_CONFIG: if (to != null) to.send(type, in.data); break;
            case Proto.AUDIO: if (to != null) to.sendAudio(in.data); break;
            case Proto.H_JPEG_FRAME:
                synchronized (frameLock) {
                    long n = in.i64();
                    answers++;
                    if (n >= frameNumber) {
                        frameNumber = n;
                        frame = in.rest();
                    }
                    frameLock.notifyAll();
                }
                break;
            case Proto.H_ERROR: events.onHelperError(in.u8() != 0, in.str()); break;
            default: break;
        }
    }
}
