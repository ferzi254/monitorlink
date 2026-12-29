package az.monitorlink.phone;

import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;

/** What is sent to the monitor: the mirrored phone screen or a display of the monitor's own. */
abstract class Screen {
    /** Current size; the streamers start over when it changes. */
    abstract int[] size();
    abstract void attach(Surface s, int w, int h);
    abstract void detach();
    abstract void release();

    static int[] size(Display d) {
        DisplayMetrics m = new DisplayMetrics();
        d.getRealMetrics(m);
        return new int[] {m.widthPixels, m.heightPixels};
    }

    /** Scales a size into the box; both sides become multiples of 16 for the encoder. */
    static int[] fit(int[] screen, int boxW, int boxH) {
        double s = Math.min(1.0, Math.min(boxW / (double) screen[0], boxH / (double) screen[1]));
        return new int[] {
            Math.max(32, (int) Math.round(screen[0] * s / 16) * 16),
            Math.max(32, (int) Math.round(screen[1] * s / 16) * 16)};
    }
}
