package az.monitorlink.car;

import android.content.Context;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiManager;
import android.os.SystemClock;
import android.util.Log;
import java.util.List;

/** Joins the temporary Wi-Fi network whose name and password the phone sent over Bluetooth. */
@SuppressWarnings("deprecation")
final class WifiJoiner {
    private final WifiManager wifi;
    private int network = -1;

    WifiJoiner(Context c) { wifi = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE); }

    synchronized boolean joined() { return network != -1; }

    synchronized boolean join(String ssid, String password) {
        if (wifi == null) return false;
        leave();
        try {
            if (!wifi.isWifiEnabled()) wifi.setWifiEnabled(true);
            for (int i = 0; i < 40 && !wifi.isWifiEnabled(); i++) SystemClock.sleep(200);
            WifiConfiguration w = new WifiConfiguration();
            w.SSID = '"' + ssid + '"';
            if (password.isEmpty()) w.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            else w.preSharedKey = '"' + password + '"';
            network = wifi.addNetwork(w);
            if (network == -1) return false;
            wifi.disconnect();
            boolean ok = wifi.enableNetwork(network, true);
            wifi.reconnect();
            return ok;
        } catch (RuntimeException e) {
            Log.w("MonitorLink", "wifi", e);
            return false;
        }
    }

    /** Removes the temporary network and lets the monitor return to its usual ones. */
    synchronized void leave() {
        if (network == -1) return;
        try {
            wifi.removeNetwork(network);
            List<WifiConfiguration> known = wifi.getConfiguredNetworks();
            if (known != null) for (WifiConfiguration w : known) wifi.enableNetwork(w.networkId, false);
            wifi.reconnect();
        } catch (RuntimeException e) {
            Log.w("MonitorLink", "wifi", e);
        }
        network = -1;
    }
}
