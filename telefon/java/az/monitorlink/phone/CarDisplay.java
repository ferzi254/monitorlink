package az.monitorlink.phone;

import android.annotation.TargetApi;
import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Build;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import java.lang.reflect.Constructor;

/**
 * A display that exists only for the monitor. Applications opened on it do not appear on the phone.
 * Runs in the helper process (ShellMain), because only that one may open other applications here.
 */
@TargetApi(29)
final class CarDisplay extends Screen {
    // Hidden constants of DisplayManager.
    private static final int PUBLIC = 1;
    private static final int PRESENTATION = 1 << 1;
    private static final int OWN_CONTENT_ONLY = 1 << 3;
    private static final int SUPPORTS_TOUCH = 1 << 6;
    private static final int DESTROY_CONTENT_ON_REMOVAL = 1 << 8;
    private static final int TRUSTED = 1 << 10;
    private static final int OWN_DISPLAY_GROUP = 1 << 11;
    private static final int ALWAYS_UNLOCKED = 1 << 12;
    private static final int TOUCH_FEEDBACK_DISABLED = 1 << 13;
    private static final int OWN_FOCUS = 1 << 14;
    private static final int DEVICE_DISPLAY_GROUP = 1 << 15;

    private final Context context;
    private VirtualDisplay display;
    private int wantW = 1280, wantH = 720;
    private int width, height;
    private boolean fresh;

    CarDisplay(Context c) { context = c; }

    synchronized void resize(int w, int h) {
        wantW = w;
        wantH = h;
    }

    @Override synchronized int[] size() { return new int[] {wantW, wantH}; }

    /** Makes text and buttons large enough for a car: the short side is about 480 dp. */
    private static int density(int w, int h) { return Math.max(120, Math.min(480, Math.min(w, h) * 160 / 480)); }

    @Override synchronized void attach(Surface s, int w, int h) {
        width = w;
        height = h;
        if (display == null) {
            display = create(s, w, h);
            fresh = true;
            notifyAll();
        } else {
            display.resize(w, h, density(w, h));
            display.setSurface(s);
        }
    }

    private VirtualDisplay create(Surface s, int w, int h) {
        int basic = PUBLIC | PRESENTATION | OWN_CONTENT_ONLY | SUPPORTS_TOUCH | DESTROY_CONTENT_ON_REMOVAL;
        int full = basic;
        // Its own group stays on (see ShellMain.keepAwake) and unlocked while the phone's screen is off.
        if (Build.VERSION.SDK_INT >= 33) full |= TRUSTED | OWN_DISPLAY_GROUP | ALWAYS_UNLOCKED | TOUCH_FEEDBACK_DISABLED;
        if (Build.VERSION.SDK_INT >= 34) full |= OWN_FOCUS | DEVICE_DISPLAY_GROUP;
        DisplayManager m = manager();
        VirtualDisplay d = null;
        try {
            d = m.createVirtualDisplay("MonitorLink", w, h, density(w, h), s, full);
        } catch (RuntimeException e) {
            Log.w("MonitorLink", "display flags refused", e);
        }
        if (d == null) d = m.createVirtualDisplay("MonitorLink", w, h, density(w, h), s, basic);
        if (d == null) throw new IllegalStateException("virtual display refused");
        return d;
    }

    /** The regular instance would report the package name "android", which does not belong to this process. */
    private DisplayManager manager() {
        try {
            Constructor<DisplayManager> k = DisplayManager.class.getDeclaredConstructor(Context.class);
            k.setAccessible(true);
            return k.newInstance(context);
        } catch (ReflectiveOperationException e) {
            return (DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE);
        }
    }

    /** True once after the display was created, while nothing is open on it yet. */
    synchronized boolean takeFresh() {
        boolean f = fresh;
        fresh = false;
        return f;
    }

    /** Waits until the display exists; -1 when it did not appear in time. */
    synchronized int id(long waitMs) throws InterruptedException {
        long until = System.nanoTime() / 1000000 + waitMs;
        while (display == null) {
            long left = until - System.nanoTime() / 1000000;
            if (left <= 0) return -1;
            wait(left);
        }
        return display.getDisplay().getDisplayId();
    }

    /**
     * Converts a position in the picture (0..65535) to the display's own pixels. An application that
     * insists on portrait turns the display, and is then shown upright between two black bars.
     */
    synchronized float[] locate(int x, int y) {
        if (display == null) return new float[] {0, 0};
        int[] logical = size(display.getDisplay());
        double scale = Math.min(width / (double) logical[0], height / (double) logical[1]);
        double left = (width - logical[0] * scale) / 2, top = (height - logical[1] * scale) / 2;
        double px = (x * (double) width / 65536 - left) / scale, py = (y * (double) height / 65536 - top) / scale;
        return new float[] {
            (float) Math.max(0, Math.min(logical[0] - 1, px)),
            (float) Math.max(0, Math.min(logical[1] - 1, py))};
    }

    /** The same position as 0..1 of the display before any rotation, which is how hardware reports it. */
    synchronized double[] natural(int x, int y) {
        if (display == null) return new double[] {0, 0};
        Display d = display.getDisplay();
        int[] logical = size(d);
        float[] at = locate(x, y);
        double px = at[0] / logical[0], py = at[1] / logical[1];
        switch (d.getRotation()) {
            case Surface.ROTATION_90: return new double[] {1 - py, px};
            case Surface.ROTATION_180: return new double[] {1 - px, 1 - py};
            case Surface.ROTATION_270: return new double[] {py, 1 - px};
            default: return new double[] {px, py};
        }
    }

    /** The name by which hardware can be tied to the display; null while there is no display. */
    synchronized String uniqueId() throws ReflectiveOperationException {
        return display == null ? null : (String) Display.class.getMethod("getUniqueId").invoke(display.getDisplay());
    }

    /** Since Android 16 a display without a surface counts as switched off, which stops the applications on it. */
    @Override synchronized void detach() { if (display != null && Build.VERSION.SDK_INT < 36) display.setSurface(null); }

    @Override synchronized void release() {
        if (display != null) display.release();
        display = null;
    }
}
