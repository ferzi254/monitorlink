package az.monitorlink.car;

import android.content.Context;
import android.util.AttributeSet;
import android.util.SparseIntArray;
import android.view.MotionEvent;
import android.view.SurfaceView;
import az.monitorlink.common.Out;

/** The phone's picture in its own proportions; reports which fingers are on it. */
public final class MirrorView extends SurfaceView {
    interface Touches { void onTouches(byte[] message); }

    private int videoW, videoH;
    private Touches listener;
    /** Android's pointer id -> number unique to this touch, so that a quick second tap is a new one. */
    private final SparseIntArray numbers = new SparseIntArray();
    private int serial;

    public MirrorView(Context c, AttributeSet a) { super(c, a); }

    void listen(Touches t) { listener = t; }

    void videoSize(int w, int h) {
        if (w == videoW && h == videoH) return;
        videoW = w;
        videoH = h;
        requestLayout();
    }

    @Override protected void onMeasure(int ws, int hs) {
        int w = MeasureSpec.getSize(ws), h = MeasureSpec.getSize(hs);
        if (videoW > 0 && videoH > 0) {
            if ((long) w * videoH > (long) h * videoW) w = (int) ((long) h * videoW / videoH);
            else h = (int) ((long) w * videoH / videoW);
        }
        setMeasuredDimension(w, h);
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (listener == null || getWidth() == 0 || getHeight() == 0) return false;
        int action = e.getActionMasked(), changed = e.getActionIndex();
        boolean down = action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_POINTER_DOWN;
        boolean up = action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_POINTER_UP;
        if (action == MotionEvent.ACTION_DOWN) numbers.clear();
        if (down) {
            serial = serial % 250 + 1;
            numbers.put(e.getPointerId(changed), serial);
        }
        int n = 0;
        Out fingers = new Out();
        if (action != MotionEvent.ACTION_CANCEL) {
            for (int i = 0; i < e.getPointerCount() && n < 10; i++) {
                if (up && i == changed) continue;
                fingers.u8(numbers.get(e.getPointerId(i))).u16(scale(e.getX(i), getWidth())).u16(scale(e.getY(i), getHeight()));
                n++;
            }
        }
        listener.onTouches(new Out().u8(n).raw(fingers.done()).done());
        return true;
    }

    private static int scale(float v, int size) { return Math.max(0, Math.min(65535, (int) (v / size * 65536))); }
}
