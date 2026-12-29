package az.monitorlink.car;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import az.monitorlink.common.Beacon;
import az.monitorlink.common.In;
import az.monitorlink.common.Link;
import az.monitorlink.common.Out;
import az.monitorlink.common.Pipe;
import az.monitorlink.common.Proto;
import az.monitorlink.common.Store;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Semaphore;

/** Waits for phones on Wi-Fi, Bluetooth and USB at once and runs the connection to one of them. */
final class Host {
    interface Ui {
        /** Connection, code or note changed. */
        void onHost();
        void onVideoSize(int w, int h);
        void onApps();
        /** The phone has something to say to the user. */
        void onNotice(String text);
    }

    static final class App {
        final String component, label;
        volatile Bitmap icon;
        App(String component, String label) { this.component = component; this.label = label; }
    }

    private static Host instance;

    static synchronized Host get(Context c) {
        if (instance == null) instance = new Host(c.getApplicationContext());
        return instance;
    }

    final Store store;
    final VideoDecoder video;
    final UsbPort usb;
    private final AudioPlayer audio;
    private final WifiJoiner joiner;
    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Semaphore handshakes = new Semaphore(3);
    private Ui ui;

    volatile Link link;
    volatile int width, height;
    volatile String code, codePeer;
    volatile String note = "";
    /** The phone allows touches from the monitor. */
    volatile boolean control = true;
    /** The picture is a display of our own; the phone's screen is free. */
    volatile boolean own;
    private volatile int viewWidth, viewHeight;
    volatile List<App> apps = Collections.emptyList();
    private volatile String appsOwner = "";
    private volatile boolean usbBusy;
    private volatile long lostAt;
    private volatile boolean running;
    /** Threads of an earlier start() end when this changes. */
    private volatile int epoch;
    private volatile ServerSocket tcp;
    private volatile BluetoothServerSocket rfcomm;

    private Host(Context c) {
        context = c;
        store = new Store(c);
        audio = new AudioPlayer(c);
        joiner = new WifiJoiner(c);
        usb = new UsbPort(c, text -> {
            if (link != null) return;
            note = text;
            changed();
        });
        video = new VideoDecoder(() -> send(Proto.KEYFRAME_REQ, new byte[0]));
    }

    void ui(Ui u) { ui = u; }
    private void changed() { main.post(() -> { if (ui != null) ui.onHost(); }); }

    synchronized void start() {
        if (running) return;
        running = true;
        final int e = ++epoch;
        run("ml-tcp", () -> acceptTcp(e));
        run("ml-bt", () -> acceptBluetooth(e));
        run("ml-announce", () -> announce(e));
        if (usb.available()) run("ml-usb", () -> watchUsb(e));
    }

    synchronized void stop() {
        running = false;
        disconnect();
        try { if (tcp != null) tcp.close(); } catch (IOException ignored) { }
        try { if (rfcomm != null) rfcomm.close(); } catch (IOException ignored) { }
        run("ml-leave", joiner::leave);
    }

    private boolean on(int e) { return running && epoch == e; }

    private static void run(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        t.start();
    }

    // ---------------------------------------------------------------- waiting for phones

    private void acceptTcp(int e) {
        while (on(e)) {
            try (ServerSocket s = new ServerSocket(Proto.TCP_PORT)) {
                tcp = s;
                while (on(e)) {
                    final Socket c = s.accept();
                    if (!Pipe.isLocal(c.getInetAddress())) {
                        c.close();
                        continue;
                    }
                    c.setTcpNoDelay(true);
                    final Pipe p = new Pipe(Pipe.WIFI, c.getInputStream(), c.getOutputStream(), 15000, c);
                    run("ml-link", () -> handle(p));
                }
            } catch (IOException x) {
                if (on(e)) SystemClock.sleep(2000);
            }
        }
    }

    BluetoothAdapter bluetooth() {
        BluetoothManager m = (BluetoothManager) context.getSystemService(Context.BLUETOOTH_SERVICE);
        return m == null ? null : m.getAdapter();
    }

    private void acceptBluetooth(int e) {
        BluetoothAdapter a = bluetooth();
        while (on(e) && a != null) {
            try {
                if (!a.isEnabled()) {
                    SystemClock.sleep(3000);
                    continue;
                }
                try (BluetoothServerSocket s = a.listenUsingRfcommWithServiceRecord("MonitorLink", Proto.BT_UUID)) {
                    rfcomm = s;
                    while (on(e)) {
                        BluetoothSocket c = s.accept();
                        final Pipe p = new Pipe(Pipe.BLUETOOTH, c.getInputStream(), c.getOutputStream(), 15000, c);
                        run("ml-link", () -> handle(p));
                    }
                }
            } catch (IOException | RuntimeException x) {
                if (on(e)) SystemClock.sleep(3000);
            }
        }
    }

    private void watchUsb(int e) {
        while (on(e)) {
            // A phone that is connected another way may be plugged in just to charge.
            if (!usbBusy && link == null) {
                Pipe p = null;
                try { p = usb.poll(); } catch (RuntimeException x) { Log.w("MonitorLink", "usb", x); }
                if (p != null) {
                    usbBusy = true;
                    final Pipe pipe = p;
                    run("ml-link", () -> {
                        try { handle(pipe); } finally { usbBusy = false; }
                    });
                }
            }
            SystemClock.sleep(1500);
        }
    }

    private void announce(int e) {
        Beacon b = new Beacon(Link.hex(store.selfId()), store.selfName(), Proto.TCP_PORT);
        while (on(e)) {
            Link l = link;
            // Over Bluetooth the phone is still looking for a way to switch to Wi-Fi.
            if (l == null || l.kind() == Pipe.BLUETOOTH) {
                try { Announcer.announce(context, b); } catch (RuntimeException x) { Log.w("MonitorLink", "announce", x); }
            }
            if (l == null && joiner.joined() && SystemClock.elapsedRealtime() - lostAt > 120000) joiner.leave();
            SystemClock.sleep(1000);
        }
    }

    // ---------------------------------------------------------------- one connection

    private final class Pairing implements Link.PairingUi {
        private String shown;
        @Override public void showCode(String c, String peer) {
            shown = c;
            codePeer = peer;
            code = c;
            changed();
        }
        @Override public void askCode(String peer) { }
        @Override public String pollCode(long waitMs) { return null; }
        @Override public void codeDone() {
            if (shown != null && shown.equals(code)) code = null;
            changed();
        }
    }

    private void handle(Pipe p) {
        if (!handshakes.tryAcquire()) {
            p.close();
            return;
        }
        Link l;
        try {
            l = Link.open(p, Link.ROLE_MONITOR, store, new Pairing());
        } catch (IOException e) {
            Log.w("MonitorLink", "handshake", e);
            if (e instanceof Link.PairingException) {
                if (!((Link.PairingException) e).storedKey) {
                    note = "Kod səhv yazıldı. Telefonda yenidən qoşulun, yeni kod göstəriləcək.";
                    changed();
                }
                // Limits how fast codes can be guessed.
                SystemClock.sleep(2000);
            }
            return;
        } finally {
            handshakes.release();
        }
        attach(l);
        String why = l.run((type, in) -> message(l, type, in));
        detach(l, why);
    }

    private synchronized void attach(Link l) {
        Link old = link;
        link = l;
        own = false;
        note = "";
        if (old != null) old.closeAsync(Proto.BYE_REPLACED);
        audio.stop();
        video.clear();
        if (!l.peerId().equals(appsOwner)) apps = Collections.emptyList();
        sendInfo();
        changed();
    }

    private synchronized void detach(Link l, String why) {
        if (link != l) return;
        link = null;
        own = false;
        lostAt = SystemClock.elapsedRealtime();
        audio.stop();
        video.clear();
        width = height = 0;
        note = Proto.BYE_USER.equals(why) ? "" : "Bağlantı kəsildi. Telefon yenidən qoşulmağa çalışır…";
        changed();
    }

    void disconnect() {
        Link l = link;
        if (l != null) l.closeAsync(Proto.BYE_USER);
    }

    void send(int type, byte[] body) {
        Link l = link;
        if (l != null) l.send(type, body);
    }

    private void sendInfo() {
        DisplayMetrics m = new DisplayMetrics();
        ((DisplayManager) context.getSystemService(Context.DISPLAY_SERVICE)).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(m);
        List<String> ips = Announcer.addresses();
        Out o = new Out().i32(m.widthPixels).i32(m.heightPixels).u8(ips.size());
        for (String ip : ips) o.str(ip);
        send(Proto.INFO, o.i32(viewWidth).i32(viewHeight).done());
    }

    /** The size of the area that shows the picture; it grows when the buttons are hidden. */
    void view(int w, int h) {
        if (w == viewWidth && h == viewHeight) return;
        viewWidth = w;
        viewHeight = h;
        if (link != null) run("ml-info", this::sendInfo);
    }

    private void message(final Link l, int type, In in) {
        if (l != link) return;
        switch (type) {
            case Proto.VIDEO: video.frame(in); break;
            case Proto.AUDIO: audio.play(in.rest()); break;
            case Proto.VIDEO_CONFIG: {
                final int w = in.i32(), h = in.i32();
                if (w < 16 || h < 16 || w > 8192 || h > 8192) throw new IllegalArgumentException("video size");
                boolean first = width == 0;
                width = w;
                height = h;
                video.config(w, h, in.bytes(), in.bytes());
                main.post(() -> { if (ui != null) ui.onVideoSize(w, h); });
                if (first) l.send(Proto.APPS_REQ);
                changed();
                break;
            }
            case Proto.AUDIO_CONFIG: audio.config(in.i32(), in.u8()); break;
            case Proto.PHONE_STATUS:
                int flags = in.u8();
                control = (flags & Proto.STATUS_CONTROL) != 0;
                own = (flags & Proto.STATUS_OWN) != 0;
                changed();
                break;
            case Proto.NOTICE: {
                final String text = in.str();
                main.post(() -> { if (ui != null) ui.onNotice(text); });
                break;
            }
            case Proto.APPS: {
                int n = in.u16();
                List<App> list = new ArrayList<>(n), known = apps;
                for (int i = 0; i < n; i++) {
                    App a = new App(in.str(), in.str());
                    for (App k : known) if (k.component.equals(a.component)) a.icon = k.icon;
                    list.add(a);
                }
                apps = list;
                appsOwner = l.peerId();
                main.post(() -> { if (ui != null) ui.onApps(); });
                break;
            }
            case Proto.APP_ICON: {
                int i = in.u16();
                byte[] png = in.rest();
                if (i < apps.size()) apps.get(i).icon = BitmapFactory.decodeByteArray(png, 0, png.length);
                main.post(() -> { if (ui != null) ui.onApps(); });
                break;
            }
            case Proto.WIFI_OFFER: {
                final String ssid = in.str(), password = in.str();
                run("ml-join", () -> {
                    joiner.join(ssid, password);
                    // The phone tries each address it is told about until one answers.
                    for (int i = 0; i < 20 && link == l; i++) {
                        sendInfo();
                        SystemClock.sleep(1500);
                    }
                });
                break;
            }
            case Proto.WIFI_CANCEL: run("ml-leave", joiner::leave); break;
            default: break; // newer phone, unknown message
        }
    }
}
