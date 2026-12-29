package az.monitorlink.phone;

import android.os.Handler;
import android.os.Looper;
import java.util.concurrent.LinkedBlockingQueue;

/** What the service is doing, observed by the activity. */
final class Status {
    private Status() {}

    static final int IDLE = 0, CONNECTING = 1, ACTIVE = 2;

    interface Listener { void onStatus(); }

    static volatile int state = IDLE;
    static volatile String title = "Qoşulmayıb";
    static volatile String detail = "";

    /** Name of the monitor that is waiting for its code, or null. */
    static volatile String codePeer;
    /** Codes typed by the user; an empty string means cancelled. */
    static final LinkedBlockingQueue<String> codes = new LinkedBlockingQueue<>();

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Listener listener;

    static void listen(Listener l) { listener = l; }

    static void set(int newState, String newTitle, String newDetail) {
        state = newState;
        title = newTitle;
        detail = newDetail;
        changed();
    }

    static void changed() {
        MAIN.post(() -> { if (listener != null) listener.onStatus(); });
    }
}
