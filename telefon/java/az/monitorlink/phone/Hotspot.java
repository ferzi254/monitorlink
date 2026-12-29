package az.monitorlink.phone;

import android.content.Context;
import android.net.wifi.SoftApConfiguration;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A temporary Wi-Fi network opened by the phone only for the monitor. Its name and password go to
 * the monitor over Bluetooth, so the user does not have to set anything up.
 */
final class Hotspot {
    private WifiManager.LocalOnlyHotspotReservation reservation;
    String ssid, password;

    /** Blocks until the network is up. Returns false when this phone cannot open one right now. */
    boolean start(Context c, long waitMs) {
        if (reservation != null) return true;
        if (Build.VERSION.SDK_INT < 26) return false;
        final CountDownLatch done = new CountDownLatch(1);
        final boolean[] abandoned = {false};
        WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        try {
            wm.startLocalOnlyHotspot(new WifiManager.LocalOnlyHotspotCallback() {
                @Override public void onStarted(WifiManager.LocalOnlyHotspotReservation r) {
                    synchronized (abandoned) {
                        if (abandoned[0]) { r.close(); return; }
                        reservation = r;
                    }
                    done.countDown();
                }
                @Override public void onStopped() { stop(); }
                @Override public void onFailed(int reason) {
                    Log.w("MonitorLink", "hotspot failed " + reason);
                    done.countDown();
                }
            }, new Handler(Looper.getMainLooper()));
            done.await(waitMs, TimeUnit.MILLISECONDS);
        } catch (SecurityException | IllegalStateException e) {
            // Permission or location services are off, or a request is already running.
            Log.w("MonitorLink", "hotspot", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        synchronized (abandoned) {
            if (reservation == null) {
                abandoned[0] = true;
                return false;
            }
        }
        if (!readConfig()) {
            stop();
            return false;
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private boolean readConfig() {
        if (Build.VERSION.SDK_INT >= 30) {
            SoftApConfiguration s = reservation.getSoftApConfiguration();
            ssid = s.getSsid();
            password = s.getPassphrase();
        } else {
            WifiConfiguration w = reservation.getWifiConfiguration();
            if (w == null) return false;
            ssid = w.SSID;
            password = w.preSharedKey;
        }
        return ssid != null;
    }

    synchronized void stop() {
        if (reservation != null) {
            try { reservation.close(); } catch (RuntimeException ignored) { }
        }
        reservation = null;
    }
}
