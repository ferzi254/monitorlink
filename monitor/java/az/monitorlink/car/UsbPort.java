package az.monitorlink.car;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;
import az.monitorlink.common.Pipe;
import az.monitorlink.common.Proto;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Talks to a phone on the monitor's USB port through the Android Open Accessory protocol, which
 * needs neither USB debugging nor any setting on the phone: the phone is asked to switch to
 * accessory mode, disappears, and comes back with two bulk endpoints.
 */
final class UsbPort {
    private static final int GOOGLE = 0x18d1;
    private static final int HELLO_TIMEOUT = 120000; // the user still has to confirm on the phone
    /** Samsung, Google, Xiaomi, Oppo/Realme, OnePlus, Vivo, Motorola, Sony, LG, HTC, Honor, Nokia. */
    private static final int[] PHONES = {0x04e8, GOOGLE, 0x2717, 0x22d9, 0x2a70, 0x2d95, 0x22b8, 0x0fce, 0x1004, 0x0bb4, 0x339b, 0x2e04};

    private final Context context;
    private final UsbManager usb;
    /** Device names already asked for permission or already switched, so that nobody is asked twice. */
    private final Set<String> asked = new HashSet<>();
    private final Set<String> switched = new HashSet<>();
    private final Set<String> chosen = new HashSet<>();
    /** Phones whose helper was started since they were plugged in. */
    private final Set<String> helped = new HashSet<>();
    private final HelperStarter.Notes notes;
    /** The cable only gets the phone ready; the connection itself is made without it. */
    private boolean wireless;

    UsbPort(Context c, HelperStarter.Notes notes) {
        context = c;
        this.notes = notes;
        usb = (UsbManager) c.getSystemService(Context.USB_SERVICE);
        wireless = c.getSharedPreferences("usb", Context.MODE_PRIVATE).getBoolean("wireless", false);
    }

    synchronized boolean wireless() { return wireless; }

    synchronized void wireless(boolean on) {
        wireless = on;
        context.getSharedPreferences("usb", Context.MODE_PRIVATE).edit().putBoolean("wireless", on).apply();
        // A phone that is already plugged in is handled anew.
        helped.clear();
        switched.clear();
    }

    boolean available() { return usb != null && context.getPackageManager().hasSystemFeature("android.hardware.usb.host"); }

    /** Everything attached that is not yet in accessory mode, for choosing by hand. */
    List<UsbDevice> devices() {
        List<UsbDevice> out = new ArrayList<>();
        if (usb != null) for (UsbDevice d : usb.getDeviceList().values()) if (!isAccessory(d)) out.add(d);
        return out;
    }

    synchronized void choose(UsbDevice d) {
        chosen.add(d.getDeviceName());
        asked.remove(d.getDeviceName());
        switched.remove(d.getDeviceName());
    }

    /**
     * Called regularly. Moves an attached phone one step further and returns a stream once the phone
     * is in accessory mode, otherwise null.
     */
    synchronized Pipe poll() {
        if (usb == null) return null;
        Set<String> present = new HashSet<>();
        List<UsbDevice> all = new ArrayList<>(usb.getDeviceList().values());
        for (UsbDevice d : all) present.add(d.getDeviceName());
        asked.retainAll(present);
        switched.retainAll(present);
        chosen.retainAll(present);
        helped.retainAll(present);
        for (UsbDevice d : all) {
            String name = d.getDeviceName();
            boolean accessory = isAccessory(d);
            if (!accessory && (switched.contains(name) || !(chosen.contains(name) || looksLikePhone(d)))) continue;
            if (!usb.hasPermission(d)) {
                if (asked.add(name)) {
                    int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
                    usb.requestPermission(d, PendingIntent.getBroadcast(context, 0,
                            new Intent("az.monitorlink.car.USB").setPackage(context.getPackageName()), flags));
                }
                continue;
            }
            if (wireless) {
                startHelper(d);
                continue;
            }
            try {
                if (accessory) {
                    // Not earlier: the switch to accessory mode may restart debugging and end the helper.
                    startHelper(d);
                    return open(d);
                }
                switched.add(name);
                switchToAccessory(d);
            } catch (IOException | RuntimeException e) {
                Log.w("MonitorLink", "usb " + name, e);
                // A phone without accessory mode can still get its helper and then connect over Wi-Fi.
                if (!accessory) startHelper(d);
            }
        }
        return null;
    }

    private void startHelper(final UsbDevice d) {
        final UsbInterface f = HelperStarter.find(d);
        final boolean w = wireless;
        if (f == null && !w || !helped.add(d.getDeviceName())) return;
        if (f == null) {
            notes.note("Telefonda «USB sazlama» yandırılmayıb. Onu yandırıb kabeli yenidən taxın.");
            return;
        }
        Thread t = new Thread(() -> HelperStarter.start(context, usb, d, f, w, notes), "ml-helper");
        t.setDaemon(true);
        t.start();
    }

    private static boolean isAccessory(UsbDevice d) {
        return d.getVendorId() == GOOGLE && (d.getProductId() == 0x2d00 || d.getProductId() == 0x2d01);
    }

    private static boolean looksLikePhone(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() == UsbConstants.USB_CLASS_STILL_IMAGE) return true; // MTP, PTP
        }
        if (HelperStarter.find(d) != null) return true;
        if (d.getDeviceClass() == UsbConstants.USB_CLASS_HUB) return false;
        for (int v : PHONES) if (d.getVendorId() == v) return true;
        return false;
    }

    private void switchToAccessory(UsbDevice d) throws IOException {
        UsbDeviceConnection c = usb.openDevice(d);
        if (c == null) throw new IOException("cannot open");
        try {
            byte[] v = new byte[2];
            if (c.controlTransfer(0xC0, 51, 0, 0, v, 2, 1000) < 2 || (v[0] | v[1]) == 0) throw new IOException("no accessory mode");
            // The serial number is left out on purpose: the phone matches only the first two and the version.
            String[] id = {Proto.AOA_MANUFACTURER, Proto.AOA_MODEL, "MonitorLink", Proto.AOA_VERSION};
            for (int i = 0; i < id.length; i++) {
                byte[] s = (id[i] + "\0").getBytes("UTF-8");
                if (c.controlTransfer(0x40, 52, 0, i, s, s.length, 1000) < 0) throw new IOException("identity refused");
            }
            if (c.controlTransfer(0x40, 53, 0, 0, null, 0, 1000) < 0) throw new IOException("start refused");
        } finally {
            c.close();
        }
    }

    private Pipe open(final UsbDevice d) throws IOException {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            UsbEndpoint in = null, out = null;
            for (int e = 0; e < f.getEndpointCount(); e++) {
                UsbEndpoint p = f.getEndpoint(e);
                if (p.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (p.getDirection() == UsbConstants.USB_DIR_IN) in = p; else out = p;
            }
            // With debugging on there is a second, ADB interface; the accessory one has subclass 255.
            if (in == null || out == null || f.getInterfaceSubclass() != 255) continue;
            UsbDeviceConnection c = usb.openDevice(d);
            if (c == null) throw new IOException("cannot open");
            if (!c.claimInterface(f, true)) {
                c.close();
                throw new IOException("cannot claim");
            }
            Bulk b = new Bulk(c, f, in, out, d.getDeviceName());
            return new Pipe(Pipe.USB, new Pipe.ChunkInput(b.input), b.output, HELLO_TIMEOUT, b);
        }
        throw new IOException("no bulk interface");
    }

    private final class Bulk implements java.io.Closeable {
        private final UsbDeviceConnection connection;
        private final UsbInterface face;
        private final String name;
        private volatile boolean closed;
        final InputStream input;
        final OutputStream output;

        Bulk(UsbDeviceConnection c, UsbInterface f, final UsbEndpoint in, final UsbEndpoint out, String name) {
            this.connection = c;
            this.face = f;
            this.name = name;
            this.input = new InputStream() {
                @Override public int read() { throw new UnsupportedOperationException(); }
                @Override public int read(byte[] b, int off, int len) throws IOException {
                    for (;;) {
                        if (closed) throw gone();
                        // Longer than the peer's ping interval, so it practically never expires mid-transfer.
                        int n = connection.bulkTransfer(in, b, off, len, 3000);
                        if (n >= 0) return n;
                        failed();
                    }
                }
            };
            this.output = new OutputStream() {
                @Override public void write(int b) { throw new UnsupportedOperationException(); }
                @Override public void write(byte[] b, int off, int len) throws IOException {
                    long giveUp = SystemClock.elapsedRealtime() + HELLO_TIMEOUT;
                    while (len > 0) {
                        if (closed) throw gone();
                        // Refused until the application on the phone opens the accessory.
                        int n = connection.bulkTransfer(out, b, off, Math.min(len, Pipe.ChunkInput.CHUNK), 1000);
                        if (n > 0) {
                            off += n;
                            len -= n;
                        } else if (SystemClock.elapsedRealtime() > giveUp) {
                            throw new IOException("USB cavab vermir");
                        } else {
                            failed();
                        }
                    }
                }
            };
        }

        private IOException gone() { return new IOException("USB kabel ayrıldı"); }

        /** A transfer timed out, which is normal, unless the phone is no longer there. */
        private void failed() throws IOException {
            if (closed || !usb.getDeviceList().containsKey(name)) throw gone();
            SystemClock.sleep(20);
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            connection.releaseInterface(face);
            connection.close();
        }
    }
}
