package az.monitorlink.phone;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.util.concurrent.LinkedBlockingQueue;

/** What the service is doing, observed by the activity. */
final class Status {
    private Status() {}

    static final int IDLE = 0, CONNECTING = 1, ACTIVE = 2;
    /** Nothing is connected, but the browser of a monitor may begin at any moment. */
    static final int WAITING = 3;

    interface Listener { void onStatus(); }

    static volatile int state = IDLE;
    static volatile String title = "Qoşulmayıb";
    static volatile String detail = "";

    /** Name of the monitor that is waiting for its code, or null. */
    static volatile String codePeer;
    /** Codes typed by the user; an empty string means cancelled. */
    static final LinkedBlockingQueue<String> codes = new LinkedBlockingQueue<>();

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile Listener listener;
    private static volatile long left = -60000;

    static void listen(Listener l) {
        if (l == null) left = SystemClock.elapsedRealtime();
        listener = l;
    }

    static boolean visible() { return listener != null; }

    /** The user looks at our page, or did so a moment ago. */
    static boolean attended() { return visible() || SystemClock.elapsedRealtime() - left < 60000; }

    static void set(int newState, String newTitle, String newDetail) {
        state = newState;
        title = newTitle;
        detail = newDetail;
        changed();
    }

    static void changed() {
        MAIN.post(() -> {
            Listener l = listener;
            if (l != null) l.onStatus();
        });
    }
}
