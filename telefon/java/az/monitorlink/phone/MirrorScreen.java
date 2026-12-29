package az.monitorlink.phone;

import android.content.Context;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.projection.MediaProjection;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;

/**
 * The mirrored phone screen. Android 14 allows only one virtual display per capture permission, so
 * it is created once and re-pointed at a new surface after rotation or reconnection.
 */
final class MirrorScreen extends Screen {
    private final MediaProjection projection;
    private final Display phone;
    private VirtualDisplay mirror;

    MirrorScreen(Context c, MediaProjection projection) {
        this.projection = projection;
        this.phone = c.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
    }

    /** Current width and height of the phone screen, including its rotation. */
    @Override int[] size() { return size(phone); }

    @Override synchronized void attach(Surface s, int w, int h) {
        DisplayMetrics m = new DisplayMetrics();
        phone.getRealMetrics(m);
        if (mirror == null) {
            mirror = projection.createVirtualDisplay("MonitorLink", w, h, m.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, s, null, null);
            if (mirror == null) throw new IllegalStateException("virtual display refused");
        } else {
            mirror.resize(w, h, m.densityDpi);
            mirror.setSurface(s);
        }
    }

    @Override synchronized void detach() { if (mirror != null) mirror.setSurface(null); }

    @Override synchronized void release() {
        if (mirror != null) mirror.release();
        mirror = null;
    }
}
