package az.monitorlink.phone;

import android.content.Context;
import android.net.wifi.WifiManager;
import az.monitorlink.common.Beacon;
import az.monitorlink.common.Proto;
import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetSocketAddress;

/** Listens for monitors that announce themselves on the local network. */
final class BeaconListener implements Closeable {
    interface Found { void onBeacon(Beacon b, String ip); }

    private final DatagramSocket socket;
    private final WifiManager.MulticastLock lock;

    BeaconListener(Context c, final Found found) throws IOException {
        socket = new DatagramSocket(null);
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(Proto.UDP_PORT));
        } catch (IOException e) {
            socket.close();
            throw e;
        }
        // Many phones discard broadcasts in the Wi-Fi chip unless this lock is held.
        WifiManager wm = (WifiManager) c.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        lock = wm.createMulticastLock("monitorlink");
        lock.setReferenceCounted(false);
        lock.acquire();
        Thread t = new Thread(() -> {
            byte[] buf = new byte[512];
            while (!socket.isClosed()) {
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try { socket.receive(p); } catch (IOException e) { break; }
                Beacon b = Beacon.decode(p.getData(), p.getLength());
                if (b != null) found.onBeacon(b, p.getAddress().getHostAddress());
            }
        }, "ml-beacon");
        t.setDaemon(true);
        t.start();
    }

    @Override public void close() {
        socket.close();
        if (lock.isHeld()) lock.release();
    }
}
