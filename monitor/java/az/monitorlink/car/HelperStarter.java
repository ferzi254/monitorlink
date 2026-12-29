package az.monitorlink.car;

import android.content.Context;
import android.content.SharedPreferences;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;
import android.util.Log;
import az.monitorlink.common.Link;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.PKCS8EncodedKeySpec;

/**
 * Starts the part of the phone application that gives the monitor a display of its own (ShellMain
 * in the phone application). Only possible when USB debugging is switched on in the phone.
 */
final class HelperStarter {
    interface Notes { void note(String text); }

    /** Detached from the cable's session, so that it goes on after the cable is pulled out. */
    private static final String COMMAND = "p=$(pm path az.monitorlink.phone); p=${p#package:}; "
            + "if [ -z \"$p\" ]; then echo ml-none; "
            + "elif [ $(getprop ro.build.version.sdk) -lt 29 ]; then echo ml-old; "
            + "else CLASSPATH=\"$p\" setsid app_process /system/bin --nice-name=monitorlink-helper az.monitorlink.phone.ShellMain"
            + " </dev/null >/dev/null 2>&1 & sleep 3; "
            + "if pidof monitorlink-helper >/dev/null; then echo ml-started; else echo ml-failed; fi; fi";

    /**
     * The helper ends whenever the phone changes its USB mode, and leaving file transfer or accessory
     * mode is such a change. Only in the charging mode nothing changes when the cable is pulled out.
     */
    private static final String CHARGE = "case \"$(getprop sys.usb.state)\" in adb) ;; *) "
            + "setsid sh -c 'sleep 1; svc usb setFunctions' </dev/null >/dev/null 2>&1 & echo ml-mode; exit;; esac; ";
    private static final String KEEPS = "[ \"$(getprop sys.usb.state)\" = adb ] && echo ml-keeps; ";
    /** When a phone was last asked to change its mode; one that returns by itself is not asked again. */
    private static long asked = -60000;

    private HelperStarter() {}

    /** The debugging interface, or null when debugging is off. */
    static UsbInterface find(UsbDevice d) {
        for (int i = 0; i < d.getInterfaceCount(); i++) {
            UsbInterface f = d.getInterface(i);
            if (f.getInterfaceClass() == 255 && f.getInterfaceSubclass() == 66 && f.getInterfaceProtocol() == 1) return f;
        }
        return null;
    }

    /**
     * Blocks until the helper runs or cannot be started. With wireless the phone may first have to
     * change its USB mode; it then disappears, comes back as a new device, and this is called again.
     */
    static void start(Context c, UsbManager usb, UsbDevice d, UsbInterface f, boolean wireless, Notes notes) {
        UsbDeviceConnection connection = usb.openDevice(d);
        if (connection == null) return;
        try {
            if (!connection.claimInterface(f, true)) throw new IOException("cannot claim");
            boolean change = wireless && SystemClock.elapsedRealtime() - asked > 60000;
            String command = (change ? CHARGE : "") + (wireless ? KEEPS : "") + COMMAND;
            String out = Adb.run(new UsbTransfers(connection, f), key(c), "MonitorLink", command,
                    () -> notes.note("Ayrı ekran üçün telefonda «USB sazlamaya icazə verilsin?» sualını təsdiqləyin."), 120000);
            if (out.contains("ml-mode")) {
                asked = SystemClock.elapsedRealtime();
                notes.note("Telefon hazırlanır, kabeli çıxarmayın…");
            } else if (out.contains("ml-started") && wireless) {
                notes.note(out.contains("ml-keeps") ? "Telefon hazırdır. Kabeli çıxarıb telefonda Wi-Fi və ya Bluetooth ilə qoşulun."
                        : "Telefon hazırdır, amma kabel çıxanda ayrı ekran dayana bilər. Telefonda USB rejimini «yalnız şarj» edib kabeli yenidən taxın.");
            } else if (out.contains("ml-started")) notes.note("Ayrı ekran hazırdır. Telefonda MonitorLink-i açıb qoşulun.");
            else if (out.contains("ml-none")) notes.note("Telefonda MonitorLink tətbiqi qurulmayıb.");
            else if (out.contains("ml-old")) notes.note("Ayrı ekran üçün telefonda Android 10 lazımdır. Telefonun öz ekranı göstəriləcək.");
            else notes.note("Ayrı ekran bu telefonda başlamadı. Telefonun öz ekranı göstəriləcək.");
        } catch (IOException | GeneralSecurityException | RuntimeException e) {
            Log.w("MonitorLink", "helper", e);
            notes.note("Ayrı ekran başlamadı. Kabeli çıxarıb yenidən taxın və telefondakı sualı təsdiqləyin.");
        } finally {
            connection.releaseInterface(f);
            connection.close();
        }
    }

    /** One key for this monitor, so that the phone has to be asked only once. */
    private static RSAPrivateCrtKey key(Context c) throws GeneralSecurityException {
        SharedPreferences p = c.getSharedPreferences("adb", Context.MODE_PRIVATE);
        String saved = p.getString("key", null);
        if (saved != null) {
            return (RSAPrivateCrtKey) KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Link.unhex(saved)));
        }
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        RSAPrivateCrtKey k = (RSAPrivateCrtKey) g.generateKeyPair().getPrivate();
        p.edit().putString("key", Link.hex(k.getEncoded())).commit();
        return k;
    }

    private static final class UsbTransfers implements Adb.Port {
        private final UsbDeviceConnection connection;
        private UsbEndpoint in, out;

        UsbTransfers(UsbDeviceConnection c, UsbInterface f) throws IOException {
            connection = c;
            for (int i = 0; i < f.getEndpointCount(); i++) {
                UsbEndpoint e = f.getEndpoint(i);
                if (e.getType() != UsbConstants.USB_ENDPOINT_XFER_BULK) continue;
                if (e.getDirection() == UsbConstants.USB_DIR_IN) in = e; else out = e;
            }
            if (in == null || out == null) throw new IOException("no bulk endpoints");
        }

        @Override public int read(byte[] b, int len, int ms) {
            long since = SystemClock.elapsedRealtime();
            int n = connection.bulkTransfer(in, b, len, ms);
            // A pulled cable fails at once; do not spin until the time limit.
            if (n < 0 && SystemClock.elapsedRealtime() - since < 50) SystemClock.sleep(200);
            return Math.max(0, n);
        }

        @Override public void write(byte[] b, int len) throws IOException {
            if (connection.bulkTransfer(out, b, len, 5000) != len) throw new IOException("write");
            // The end of a transfer that fills its last packet is marked with an empty one.
            if (len % out.getMaxPacketSize() == 0) connection.bulkTransfer(out, b, 0, 1000);
        }
    }
}
