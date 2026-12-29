package az.monitorlink.car;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import az.monitorlink.common.In;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** Decodes the phone's picture onto the screen, always showing the newest frame available. */
final class VideoDecoder {
    private static final class Frame {
        final byte[] body;
        final long pts;
        final int offset;
        Frame(byte[] body, long pts, int offset) { this.body = body; this.pts = pts; this.offset = offset; }
    }

    private final Runnable askKeyFrame;
    private final LinkedBlockingQueue<Frame> queue = new LinkedBlockingQueue<>();
    private Surface surface;
    private int width, height;
    private byte[] csd0, csd1;
    private Thread thread;
    private volatile boolean running;
    private volatile boolean waitKey = true;
    private volatile long lastAsk;

    VideoDecoder(Runnable askKeyFrame) { this.askKeyFrame = askKeyFrame; }

    /** Null when the picture is not visible. Returns only after the old surface is no longer used. */
    synchronized void setSurface(Surface s) {
        stopThread();
        surface = s;
        startThread();
    }

    synchronized void config(int w, int h, byte[] sps, byte[] pps) {
        stopThread();
        width = w;
        height = h;
        csd0 = sps;
        csd1 = pps;
        startThread();
    }

    synchronized void clear() {
        stopThread();
        csd0 = null;
    }

    void frame(In in) {
        boolean key = in.u8() == 1;
        long pts = in.i64();
        if (!running) return;
        if (key) waitKey = false;
        if (waitKey) {
            ask();
            return;
        }
        if (queue.size() > 20) {
            // This monitor decodes too slowly; skip to the next complete picture.
            queue.clear();
            waitKey = true;
            ask();
            return;
        }
        queue.add(new Frame(in.data, pts, in.position()));
    }

    private void ask() {
        long now = SystemClock.elapsedRealtime();
        if (now - lastAsk < 500) return;
        lastAsk = now;
        askKeyFrame.run();
    }

    private void startThread() {
        if (surface == null || csd0 == null) return;
        queue.clear();
        waitKey = true;
        running = true;
        lastAsk = 0;
        final Surface s = surface;
        thread = new Thread(() -> loop(s), "ml-decode");
        thread.start();
        ask();
    }

    private void stopThread() {
        running = false;
        if (thread == null) return;
        thread.interrupt();
        boolean interrupted = false;
        for (;;) {
            try { thread.join(3000); break; } catch (InterruptedException e) { interrupted = true; }
        }
        if (interrupted) Thread.currentThread().interrupt();
        thread = null;
    }

    private void loop(Surface s) {
        while (running) {
            MediaCodec codec = null;
            try {
                codec = open(s);
                decode(codec);
            } catch (InterruptedException e) {
                return;
            } catch (IOException | RuntimeException e) {
                Log.w("MonitorLink", "decoder", e);
                queue.clear();
                waitKey = true;
                if (running) SystemClock.sleep(300);
                ask();
            } finally {
                if (codec != null) {
                    try { codec.stop(); } catch (RuntimeException ignored) { }
                    codec.release();
                }
            }
        }
    }

    private MediaCodec open(Surface s) throws IOException {
        MediaFormat f = MediaFormat.createVideoFormat("video/avc", width, height);
        f.setByteBuffer("csd-0", ByteBuffer.wrap(csd0));
        if (csd1.length > 0) f.setByteBuffer("csd-1", ByteBuffer.wrap(csd1));
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, Math.max(512 * 1024, width * height));
        if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
        MediaCodec c = MediaCodec.createDecoderByType("video/avc");
        try {
            c.configure(f, s, null, 0);
            c.start();
            return c;
        } catch (RuntimeException e) {
            c.release();
            throw e;
        }
    }

    private void decode(MediaCodec codec) throws InterruptedException {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        Frame next = null;
        while (running) {
            if (next == null) next = queue.poll(8, TimeUnit.MILLISECONDS);
            if (next != null) {
                int i = codec.dequeueInputBuffer(8000);
                if (i >= 0) {
                    ByteBuffer b = codec.getInputBuffer(i);
                    int n = next.body.length - next.offset;
                    b.clear();
                    b.put(next.body, next.offset, n);
                    codec.queueInputBuffer(i, 0, n, next.pts, 0);
                    next = null;
                }
            }
            int ready = -1;
            for (;;) {
                int o = codec.dequeueOutputBuffer(info, 0);
                if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break;
                if (o < 0) continue; // format or buffers changed
                if (ready >= 0) codec.releaseOutputBuffer(ready, false);
                ready = o;
            }
            if (ready >= 0) codec.releaseOutputBuffer(ready, true);
        }
    }
}
