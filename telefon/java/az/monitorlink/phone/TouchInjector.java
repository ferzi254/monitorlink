package az.monitorlink.phone;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.accessibilityservice.GestureDescription.StrokeDescription;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Replays the monitor's touches on the phone. Since Android 8 a gesture can be continued, so
 * scrolling and dragging follow the finger; on Android 7 the gesture is replayed when it ends.
 * Main thread only.
 */
final class TouchInjector {
    private static final boolean LIVE = Build.VERSION.SDK_INT >= 26;

    private static final class Finger {
        int x, y;
        final ArrayList<int[]> path = new ArrayList<>();
        StrokeDescription stroke;
        boolean up;
        final long since = SystemClock.uptimeMillis();
        long until;
    }

    private final AccessibilityService service;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** In the order in which the fingers came down. The monitor never reuses an id for a new touch soon. */
    private final LinkedHashMap<Integer, Finger> fingers = new LinkedHashMap<>();
    private boolean busy;
    /** The system cancelled the gesture; everything is ignored until all fingers are lifted. */
    private boolean cancelled;
    private int touching;
    private long lastDispatch;

    TouchInjector(AccessibilityService service) { this.service = service; }

    /** The complete set of fingers currently on the monitor, in phone pixels. */
    void update(int[] ids, int[] xs, int[] ys) {
        touching = ids.length;
        if (cancelled) {
            if (touching == 0) cancelled = false;
            return;
        }
        long now = SystemClock.uptimeMillis();
        for (Map.Entry<Integer, Finger> e : fingers.entrySet()) {
            boolean still = false;
            for (int id : ids) still |= id == e.getKey();
            if (!still && !e.getValue().up) {
                e.getValue().up = true;
                e.getValue().until = now;
            }
        }
        for (int i = 0; i < ids.length; i++) {
            Finger f = fingers.get(ids[i]);
            if (f == null) {
                f = new Finger();
                f.x = xs[i];
                f.y = ys[i];
                fingers.put(ids[i], f);
            } else if (!f.up) {
                int[] last = f.path.isEmpty() ? new int[] {f.x, f.y} : f.path.get(f.path.size() - 1);
                if (last[0] != xs[i] || last[1] != ys[i]) f.path.add(new int[] {xs[i], ys[i]});
            }
        }
        pump();
    }

    private void pump() {
        if (busy || fingers.isEmpty()) return;
        if (!LIVE) {
            for (Finger f : fingers.values()) if (!f.up) return;
        }
        long now = SystemClock.uptimeMillis();
        List<Finger> used = new ArrayList<>();
        boolean changed = false, lifted = false, tap = false, press = false;
        for (Finger f : fingers.values()) {
            // A touch that began after another one ended must not overlap it (double tap).
            if (LIVE && f.stroke == null && lifted) break;
            used.add(f);
            lifted |= f.up;
            tap |= f.stroke == null && f.up;
            press |= f.stroke == null && f.path.isEmpty();
            changed |= f.stroke == null || f.up || !f.path.isEmpty();
        }
        if (!changed) return;
        long ms = Math.max(8, Math.min(40, now - lastDispatch));
        if (tap) ms = 60;
        else if (press) ms = 8;
        GestureDescription.Builder g = new GestureDescription.Builder();
        try {
            for (Finger f : used) {
                Path p = new Path();
                p.moveTo(f.x, f.y);
                for (int[] q : f.path) {
                    p.lineTo(q[0], q[1]);
                    f.x = q[0];
                    f.y = q[1];
                }
                f.path.clear();
                if (!LIVE) {
                    f.stroke = new StrokeDescription(p, 0, Math.max(50, Math.min(5000, f.until - f.since)));
                } else if (f.stroke == null) {
                    f.stroke = new StrokeDescription(p, 0, ms, !f.up);
                } else {
                    f.stroke = f.stroke.continueStroke(p, 0, ms, !f.up);
                }
                g.addStroke(f.stroke);
            }
            busy = service.dispatchGesture(g.build(), new AccessibilityService.GestureResultCallback() {
                @Override public void onCompleted(GestureDescription d) { finished(); }
                @Override public void onCancelled(GestureDescription d) { abort(); }
            }, main);
        } catch (IllegalArgumentException | IllegalStateException e) {
            abort();
            return;
        }
        lastDispatch = now;
        if (!busy) abort();
    }

    private void finished() {
        busy = false;
        Iterator<Finger> i = fingers.values().iterator();
        while (i.hasNext()) {
            Finger f = i.next();
            boolean ended = LIVE ? f.stroke != null && !f.stroke.willContinue() : f.up;
            if (ended) i.remove();
        }
        pump();
    }

    private void abort() {
        busy = false;
        fingers.clear();
        cancelled = touching > 0;
    }
}
