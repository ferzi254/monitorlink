package az.monitorlink.phone;

import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/** Produces JPEG pictures of the phone screen for the browser mode, only while someone asks for them. */
final class JpegStreamer {
    private static final long MIN_INTERVAL_MS = 45;

    private final Screen screen;
    private final int jpegQuality;
    private final Object lock = new Object();
    private volatile boolean running = true;
    private volatile int boxW, boxH;
    private byte[] frame;
    private long seq;
    private boolean wanted, available;
    private Thread thread;

    JpegStreamer(Screen screen, int boxW, int boxH, int jpegQuality) {
        this.screen = screen;
        this.boxW = boxW;
        this.boxH = boxH;
        this.jpegQuality = jpegQuality;
    }

    void start() {
        thread = new Thread(this::loop, "ml-jpeg");
        thread.start();
    }

    void stop() {
        running = false;
        synchronized (lock) { lock.notifyAll(); }
        try { thread.join(2000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    /** Waits for a picture newer than seen[0]; a still screen returns the current one after waitMs. */
    byte[] next(long[] seen, long waitMs) throws InterruptedException {
        long until = SystemClock.elapsedRealtime() + waitMs;
        synchronized (lock) {
            wanted = true;
            lock.notifyAll();
            while (running && (frame == null || seq <= seen[0])) {
                long left = until - SystemClock.elapsedRealtime();
                if (left <= 0) break;
                lock.wait(left);
            }
            seen[0] = seq;
            return frame;
        }
    }

    private void loop() {
        HandlerThread events = new HandlerThread("ml-jpeg-events");
        events.start();
        Handler h = new Handler(events.getLooper());
        try {
            while (running) {
                int[] phone = screen.size();
                int[] out = Screen.fit(phone, boxW, boxH);
                ImageReader reader = ImageReader.newInstance(out[0], out[1], PixelFormat.RGBA_8888, 3);
                try {
                    reader.setOnImageAvailableListener(r -> {
                        synchronized (lock) { available = true; lock.notifyAll(); }
                    }, h);
                    screen.attach(reader.getSurface(), out[0], out[1]);
                    capture(reader, phone, out);
                } catch (RuntimeException e) {
                    Log.w("MonitorLink", "jpeg", e);
                    SystemClock.sleep(300);
                } finally {
                    screen.detach();
                    reader.close();
                }
            }
        } finally {
            events.quitSafely();
        }
    }

    private void capture(ImageReader reader, int[] phone, int[] out) {
        Bitmap bitmap = null;
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream(128 * 1024);
        try {
            while (running) {
                synchronized (lock) {
                    if (!(wanted && available)) {
                        try { lock.wait(150); } catch (InterruptedException e) { return; }
                    }
                    if (!Arrays.equals(phone, screen.size())) return;
                    if (!(wanted && available)) continue;
                    available = false;
                }
                long t = SystemClock.elapsedRealtime();
                Image image = reader.acquireLatestImage();
                if (image == null) continue;
                try {
                    Image.Plane p = image.getPlanes()[0];
                    int stride = p.getRowStride() / p.getPixelStride();
                    if (bitmap == null || bitmap.getWidth() != stride) {
                        if (bitmap != null) bitmap.recycle();
                        bitmap = Bitmap.createBitmap(stride, out[1], Bitmap.Config.ARGB_8888);
                    }
                    bitmap.copyPixelsFromBuffer(p.getBuffer());
                } finally {
                    image.close();
                }
                Bitmap cut = bitmap.getWidth() == out[0] ? bitmap : Bitmap.createBitmap(bitmap, 0, 0, out[0], out[1]);
                jpeg.reset();
                cut.compress(Bitmap.CompressFormat.JPEG, jpegQuality, jpeg);
                if (cut != bitmap) cut.recycle();
                synchronized (lock) {
                    frame = jpeg.toByteArray();
                    seq++;
                    wanted = false;
                    lock.notifyAll();
                }
                long rest = MIN_INTERVAL_MS - (SystemClock.elapsedRealtime() - t);
                if (rest > 0) SystemClock.sleep(rest);
            }
        } finally {
            if (bitmap != null) bitmap.recycle();
        }
    }
}
