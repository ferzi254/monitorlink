package az.monitorlink.phone;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.ParcelFileDescriptor;
import az.monitorlink.common.Pipe;
import az.monitorlink.common.Proto;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Opens the byte stream to a monitor for each kind of connection. */
final class Connector {
    private Connector() {}

    static Pipe tcp(Context c, String ip, int port, int timeoutMs) throws IOException {
        InetAddress target = InetAddress.getByName(ip);
        Socket s = socketFor(c, target);
        try {
            // A small send buffer makes a slow connection visible quickly, which keeps the delay low.
            s.setSendBufferSize(128 * 1024);
            s.setTcpNoDelay(true);
            s.connect(new InetSocketAddress(target, port), timeoutMs);
            return new Pipe(Pipe.WIFI, s.getInputStream(), s.getOutputStream(), 15000, s);
        } catch (IOException e) {
            s.close();
            throw e;
        }
    }

    /**
     * A Wi-Fi network without internet (the monitor's own hotspot) is not the phone's default
     * network, so the socket has to be tied to it explicitly.
     */
    private static Socket socketFor(Context c, InetAddress target) throws IOException {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        for (Network n : cm.getAllNetworks()) {
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            LinkProperties lp = cm.getLinkProperties(n);
            if (caps == null || lp == null) continue;
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) continue;
            for (LinkAddress a : lp.getLinkAddresses()) {
                if (sameSubnet(a.getAddress(), target, a.getPrefixLength())) return n.getSocketFactory().createSocket();
            }
        }
        return new Socket();
    }

    private static boolean sameSubnet(InetAddress a, InetAddress b, int prefix) {
        byte[] x = a.getAddress(), y = b.getAddress();
        if (x.length != y.length) return false;
        for (int i = 0; i < prefix; i++) {
            int bit = 0x80 >> (i & 7);
            if ((x[i >> 3] & bit) != (y[i >> 3] & bit)) return false;
        }
        return true;
    }

    static BluetoothAdapter bluetooth(Context c) {
        BluetoothManager m = c.getSystemService(BluetoothManager.class);
        return m == null ? null : m.getAdapter();
    }

    static Pipe bluetooth(Context c, String mac) throws IOException {
        BluetoothAdapter a = bluetooth(c);
        if (a == null || !a.isEnabled()) throw new IOException("Bluetooth söndürülüb");
        final BluetoothSocket s;
        try {
            s = a.getRemoteDevice(mac).createRfcommSocketToServiceRecord(Proto.BT_UUID);
            s.connect();
        } catch (SecurityException e) {
            throw new IOException("Bluetooth icazəsi verilməyib", e);
        }
        return new Pipe(Pipe.BLUETOOTH, s.getInputStream(), s.getOutputStream(), 15000, s);
    }

    static UsbAccessory accessory(Context c) {
        UsbManager m = c.getSystemService(UsbManager.class);
        UsbAccessory[] list = m == null ? null : m.getAccessoryList();
        if (list != null) {
            for (UsbAccessory a : list) if (Proto.AOA_MANUFACTURER.equals(a.getManufacturer())) return a;
        }
        return null;
    }

    static Pipe usb(Context c) throws IOException {
        UsbAccessory a = accessory(c);
        UsbManager m = c.getSystemService(UsbManager.class);
        if (a == null) throw new IOException("USB ilə qoşulmuş monitor tapılmadı");
        if (!m.hasPermission(a)) throw new IOException("USB icazəsi verilməyib");
        final ParcelFileDescriptor fd;
        try {
            fd = m.openAccessory(a);
        } catch (RuntimeException e) {
            throw new IOException("USB açılmadı", e);
        }
        if (fd == null) throw new IOException("USB açılmadı");
        return new Pipe(Pipe.USB, new Pipe.ChunkInput(new FileInputStream(fd.getFileDescriptor())),
                new FileOutputStream(fd.getFileDescriptor()), 15000, fd);
    }

    /** The phone's own addresses on Wi-Fi and hotspot, for the browser mode. */
    static List<String> localAddresses() {
        List<String> out = new ArrayList<>();
        try {
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                String name = n.getName();
                if (!n.isUp() || n.isLoopback() || n.isPointToPoint()
                        || name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("dummy")) continue;
                for (InetAddress a : Collections.list(n.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) out.add(a.getHostAddress());
                }
            }
        } catch (SocketException ignored) { }
        return out;
    }
}
