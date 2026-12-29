package az.monitorlink.car;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.RouteInfo;
import android.os.Build;
import az.monitorlink.common.Beacon;
import az.monitorlink.common.Proto;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Makes the monitor visible to phones on every local network it is part of. */
final class Announcer {
    private Announcer() {}

    static void announce(Context c, Beacon beacon) {
        byte[] data = beacon.encode();
        // The phone's hotspot has no internet for a while after joining, so it is not the default
        // network; sockets are tied to it explicitly. The gateway there is the phone itself.
        ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (Build.VERSION.SDK_INT >= 22) {
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities caps = cm.getNetworkCapabilities(n);
                LinkProperties lp = cm.getLinkProperties(n);
                if (caps == null || lp == null || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                        || caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                List<InetAddress> to = new ArrayList<>();
                for (LinkAddress a : lp.getLinkAddresses()) {
                    InetAddress b = broadcast(a.getAddress(), a.getPrefixLength());
                    if (b != null) to.add(b);
                }
                for (RouteInfo r : lp.getRoutes()) {
                    if (r.isDefaultRoute() && r.getGateway() instanceof Inet4Address) to.add(r.getGateway());
                }
                try (DatagramSocket s = new DatagramSocket()) {
                    n.bindSocket(s);
                    send(s, data, to);
                } catch (IOException ignored) { }
            }
        }
        // Covers the monitor's own hotspot, which is not listed as a network.
        List<InetAddress> to = new ArrayList<>();
        for (InterfaceAddress a : interfaces()) if (a.getBroadcast() != null) to.add(a.getBroadcast());
        try (DatagramSocket s = new DatagramSocket()) {
            send(s, data, to);
        } catch (IOException ignored) { }
    }

    private static void send(DatagramSocket s, byte[] data, List<InetAddress> to) throws SocketException {
        s.setBroadcast(true);
        for (InetAddress a : to) {
            try { s.send(new DatagramPacket(data, data.length, a, Proto.UDP_PORT)); } catch (IOException ignored) { }
        }
    }

    private static InetAddress broadcast(InetAddress a, int prefix) {
        if (!(a instanceof Inet4Address) || prefix > 30) return null;
        byte[] b = a.getAddress();
        for (int i = prefix; i < 32; i++) b[i >> 3] |= 0x80 >> (i & 7);
        try { return InetAddress.getByAddress(b); } catch (IOException e) { return null; }
    }

    private static List<InterfaceAddress> interfaces() {
        List<InterfaceAddress> out = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint()) continue;
                for (InterfaceAddress a : n.getInterfaceAddresses()) {
                    if (a != null && a.getAddress() instanceof Inet4Address) out.add(a);
                }
            }
        } catch (SocketException | NullPointerException ignored) { }
        return out;
    }

    /** The monitor's addresses that a phone nearby can reach. */
    static List<String> addresses() {
        List<String> out = new ArrayList<>();
        for (InterfaceAddress a : interfaces()) {
            if (a.getAddress().isSiteLocalAddress() && out.size() < 8) out.add(a.getAddress().getHostAddress());
        }
        return out;
    }
}
