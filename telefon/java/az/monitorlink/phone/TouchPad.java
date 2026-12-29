package az.monitorlink.phone;

import android.annotation.TargetApi;
import android.hardware.input.InputManager;
import android.os.Build;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.view.InputDevice;
import java.io.ByteArrayOutputStream;
import java.io.FileDescriptor;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

/**
 * A touchscreen and a Back key that the phone takes for real hardware, tied to the monitor's
 * display. Xiaomi ignores injected input while the phone's own screen is off, and always unless
 * "USB debugging (Security settings)" is on; input from here arrives in both cases.
 */
@TargetApi(33)
final class TouchPad {
    static final int FINGERS = 5;
    private static final int MAX = 65535;
    private static final String TOUCH = "MonitorLink touch", KEYS = "MonitorLink keys";
    // linux/uhid.h
    private static final int UHID_CREATE2 = 11, UHID_INPUT2 = 12;
    /** Neither USB nor Bluetooth: Android lets those wake the phone's own screen. */
    private static final int BUS_VIRTUAL = 6;

    /** The unique name of the display that this input goes to. */
    final String display;
    private final InputManager input;
    private FileDescriptor touch, keys;

    TouchPad(InputManager input, String display) throws IOException, ReflectiveOperationException {
        this.input = input;
        this.display = display;
        try {
            touch = create(TOUCH, touchDescriptor());
            keys = create(KEYS, keysDescriptor());
            // Whatever is sent before Android has opened the new devices is lost.
            long until = SystemClock.elapsedRealtime() + 2000;
            while (!(present(TOUCH) && present(KEYS))) {
                if (SystemClock.elapsedRealtime() > until) throw new IOException("the new input devices did not appear");
                SystemClock.sleep(30);
            }
        } catch (ErrnoException e) {
            close();
            throw new IOException("uhid", e);
        } catch (IOException | ReflectiveOperationException | RuntimeException e) {
            close();
            throw e;
        }
    }

    private boolean present(String name) {
        for (int id : input.getInputDeviceIds()) {
            InputDevice d = input.getInputDevice(id);
            if (d != null && name.equals(d.getName())) return true;
        }
        return false;
    }

    private FileDescriptor create(String name, byte[] descriptor) throws ErrnoException, IOException, ReflectiveOperationException {
        // The link must exist before the device appears. It is made with the device's place, which here is its name.
        InputManager.class.getMethod(Build.VERSION.SDK_INT >= 35 ? "addUniqueIdAssociationByPort" : "addUniqueIdAssociation",
                String.class, String.class).invoke(input, name, display);
        ByteBuffer b = ByteBuffer.allocate(4 + 128 + 64 + 64 + 20 + descriptor.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(UHID_CREATE2).put(name.getBytes("US-ASCII"));
        b.position(4 + 128);
        b.put(name.getBytes("US-ASCII"));
        b.position(4 + 128 + 64 + 64);
        b.putShort((short) descriptor.length).putShort((short) BUS_VIRTUAL).putInt(0).putInt(0).putInt(0).putInt(0).put(descriptor);
        FileDescriptor f = Os.open("/dev/uhid", OsConstants.O_RDWR | OsConstants.O_CLOEXEC, 0);
        try {
            Os.write(f, b.array(), 0, b.capacity());
        } catch (ErrnoException | IOException e) {
            close(f);
            throw e;
        }
        return f;
    }

    void close() {
        close(touch);
        close(keys);
        touch = null;
        keys = null;
    }

    private static void close(FileDescriptor f) {
        if (f == null) return;
        try { Os.close(f); } catch (ErrnoException ignored) { }
    }

    private static void report(FileDescriptor f, byte... data) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(4 + 2 + data.length).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(UHID_INPUT2).putShort((short) data.length).put(data);
        try {
            Os.write(f, b.array(), 0, b.capacity());
        } catch (ErrnoException e) {
            throw new IOException("uhid", e);
        }
    }

    /** One finger; x and y are 0..1 of the display in its natural position. */
    static final class Finger {
        final int id;
        final boolean down;
        final double x, y;

        Finger(int id, boolean down, double[] at) {
            this.id = id;
            this.down = down;
            x = at[0];
            y = at[1];
        }
    }

    /** All fingers, at most FINGERS; one that was lifted is sent once more. */
    void send(List<Finger> fingers) throws IOException {
        ByteBuffer b = ByteBuffer.allocate(FINGERS * 6 + 1).order(ByteOrder.LITTLE_ENDIAN);
        for (Finger f : fingers) b.put((byte) (f.down ? 1 : 0)).put((byte) f.id).putShort(scale(f.x)).putShort(scale(f.y));
        b.put(b.capacity() - 1, (byte) fingers.size());
        report(touch, b.array());
    }

    void back() throws IOException {
        report(keys, (byte) 1);
        report(keys, (byte) 0);
    }

    private static short scale(double v) { return (short) (int) Math.max(0, Math.min(MAX, v * MAX)); }

    /** HID description: up to five fingers with a number and a position each, then how many are meant. */
    private static byte[] touchDescriptor() {
        ByteArrayOutputStream d = new ByteArrayOutputStream();
        put(d, 0x05, 0x0d, 0x09, 0x04, 0xa1, 0x01); // digitizer, touch screen, application
        for (int i = 0; i < FINGERS; i++) {
            put(d, 0x05, 0x0d, 0x09, 0x22, 0xa1, 0x02); // finger, logical
            put(d, 0x09, 0x42, 0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95, 0x01, 0x81, 0x02); // tip switch
            put(d, 0x95, 0x07, 0x81, 0x03); // padding
            put(d, 0x09, 0x51, 0x25, 0x7f, 0x75, 0x08, 0x95, 0x01, 0x81, 0x02); // contact identifier
            put(d, 0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x27, 0xff, 0xff, 0x00, 0x00, 0x75, 0x10, 0x95, 0x02, 0x81, 0x02); // x, y
            put(d, 0xc0);
        }
        put(d, 0x05, 0x0d, 0x09, 0x54, 0x25, FINGERS, 0x75, 0x08, 0x95, 0x01, 0x81, 0x02); // contact count
        put(d, 0xc0);
        return d.toByteArray();
    }

    /** HID description: a remote control with the single key "AC Back". */
    private static byte[] keysDescriptor() {
        ByteArrayOutputStream d = new ByteArrayOutputStream();
        put(d, 0x05, 0x0c, 0x09, 0x01, 0xa1, 0x01, 0x15, 0x00, 0x25, 0x01);
        put(d, 0x0a, 0x24, 0x02, 0x75, 0x01, 0x95, 0x01, 0x81, 0x02, 0x95, 0x07, 0x81, 0x03, 0xc0);
        return d.toByteArray();
    }

    private static void put(ByteArrayOutputStream d, int... bytes) { for (int b : bytes) d.write(b); }
}
