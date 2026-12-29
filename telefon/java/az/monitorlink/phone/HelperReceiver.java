package az.monitorlink.phone;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Learns how to reach a freshly started helper. The manifest accepts this broadcast only from
 * senders that hold DUMP, that is, from adb shell and the system.
 */
public final class HelperReceiver extends BroadcastReceiver {
    /** Answer to the helper: it should start LinkService, which Android does not let us do from here. */
    static final int START_WAITING = 77;

    @Override public void onReceive(Context c, Intent i) {
        String key = i.getStringExtra("key");
        int port = i.getIntExtra("port", 0);
        if (key == null || !key.matches("[0-9a-f]{64}") || port <= 0) return;
        Helper.store(c, key, port);
        Helper.refresh(c);
        if (isOrderedBroadcast() && LinkService.shouldWait(c)) setResultCode(START_WAITING);
    }
}
