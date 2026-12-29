package az.monitorlink.phone;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import az.monitorlink.common.In;
import az.monitorlink.common.Link;
import az.monitorlink.common.Out;
import az.monitorlink.common.Pipe;
import az.monitorlink.common.Proto;
import az.monitorlink.common.Store;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Holds the screen capture and keeps the phone connected to one monitor until stopped. */
public final class LinkService extends Service {
    static final int BROWSER = 4;

    static final String EXTRA_KIND = "kind";
    static final String EXTRA_ADDRESS = "address";
    static final String EXTRA_ID = "id";
    static final String EXTRA_NAME = "name";
    static final String EXTRA_CODE = "resultCode";
    static final String EXTRA_DATA = "resultData";
    /** The monitor gets a display of its own (Helper) instead of a copy of the phone's screen. */
    static final String EXTRA_OWN = "own";
    private static final String ACTION_STOP = "az.monitorlink.phone.STOP";
    private static final int NOTIFICATION = 1;

    private static volatile LinkService running;

    private Store store;
    private Prefs prefs;
    private MediaProjection projection;
    private Screen screen;
    private boolean own;
    private volatile Helper helper;
    /** What the browser should tell the user next. */
    private volatile String notice = "";
    private final Hotspot hotspot = new Hotspot();
    private PowerManager.WakeLock wake;
    private Thread worker;
    private volatile boolean stopping;
    private volatile Link link;
    private volatile String endText = "";

    private int kind;
    private String address, monitorId, monitorName;

    static boolean isRunning() { return running != null; }

    static void stopRunning() {
        LinkService s = running;
        if (s != null) s.finish("");
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent i, int flags, int startId) {
        if (i == null || ACTION_STOP.equals(i.getAction())) {
            if (worker == null) stopSelf(); else finish("");
            return START_NOT_STICKY;
        }
        if (worker != null) return START_NOT_STICKY;
        running = this;
        store = new Store(this);
        prefs = new Prefs(this);
        kind = i.getIntExtra(EXTRA_KIND, Pipe.WIFI);
        address = i.getStringExtra(EXTRA_ADDRESS);
        monitorId = i.getStringExtra(EXTRA_ID);
        monitorName = i.getStringExtra(EXTRA_NAME);
        own = i.getBooleanExtra(EXTRA_OWN, false);

        Notification n = notification("Qoşulur…");
        if (Build.VERSION.SDK_INT < 29) startForeground(NOTIFICATION, n);
        else startForeground(NOTIFICATION, n, own ? ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                : ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        // The order matters since Android 14: consent, foreground service, projection.
        if (!own && !openProjection(i)) {
            Status.set(Status.IDLE, "Qoşulmayıb", "Ekranı ötürmək icazəsi verilmədi");
            running = null;
            stopSelf();
            return START_NOT_STICKY;
        }

        // A copy needs the phone's screen on. The monitor's own display does not since Android 13.
        wake = getSystemService(PowerManager.class).newWakeLock(own && Build.VERSION.SDK_INT >= 33
                ? PowerManager.PARTIAL_WAKE_LOCK : PowerManager.SCREEN_DIM_WAKE_LOCK, "monitorlink:mirror");
        wake.acquire();
        ControlService.onChange(this::sendStatus);
        worker = new Thread(this::work, "ml-service");
        worker.start();
        return START_NOT_STICKY;
    }

    private boolean openProjection(Intent i) {
        Intent data = i.getParcelableExtra(EXTRA_DATA);
        MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
        projection = data == null ? null : m.getMediaProjection(i.getIntExtra(EXTRA_CODE, Activity.RESULT_CANCELED), data);
        if (projection == null) return false;
        projection.registerCallback(new MediaProjection.Callback() {
            @Override public void onStop() { finish("Android ekran ötürməsini dayandırdı (məsələn, telefon kilidləndi)"); }
        }, new Handler(Looper.getMainLooper()));
        screen = new MirrorScreen(this, projection);
        return true;
    }

    @Override public void onDestroy() {
        if (worker != null) finish("");
        super.onDestroy();
    }

    /** Asks the worker to end; it cleans up. Safe from any thread and more than once. */
    private void finish(String text) {
        if (stopping) return;
        endText = text;
        stopping = true;
        Status.codes.add("");
        Link l = link;
        if (l != null) l.closeAsync(Proto.BYE_USER);
        worker.interrupt();
    }

    private void work() {
        try {
            if (kind == BROWSER) browser();
            else connectLoop();
        } catch (InterruptedException ignored) {
            // finish() was called
        } catch (RuntimeException e) {
            Log.e("MonitorLink", "service", e);
            endText = "Xəta: " + e;
        }
        stopping = true;
        ControlService.onChange(null);
        ControlService.overlay(false, false);
        hotspot.stop();
        Helper h = helper;
        if (h != null) h.close();
        if (screen != null) screen.release();
        if (projection != null) projection.stop();
        if (wake.isHeld()) wake.release();
        Status.codePeer = null;
        running = null;
        Status.set(Status.IDLE, "Qoşulmayıb", endText);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void active(String title, String detail) {
        Status.set(Status.ACTIVE, title, detail);
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification(title));
    }

    private void connecting(String detail) {
        Status.set(Status.CONNECTING, "Qoşulur: " + monitorName, detail);
        getSystemService(NotificationManager.class).notify(NOTIFICATION, notification("Qoşulur: " + monitorName));
    }

    private void overlayOn() { if (!own) ControlService.overlay(prefs.landscape(), prefs.dim()); }

    // ---------------------------------------------------------------- the monitor's own display

    private final Helper.Events helperEvents = new Helper.Events() {
        @Override public void onHelperError(boolean fatal, String text) {
            if (fatal) {
                finish(text);
                return;
            }
            notice = text;
            Link l = link;
            if (l != null) l.send(Proto.NOTICE, new Out().str(text).done());
        }
        @Override public void onHelperGone(Helper h) {
            Helper.refresh(LinkService.this);
            if (stopping || helper != h) return;
            helper = null;
            // The next session looks for the helper again, or ends with an explanation.
            Link l = link;
            if (l != null) l.closeAsync("");
        }
    };

    /** The running helper. Waits a little, because the monitor starts it again after a loose cable. */
    private Helper helper() throws InterruptedException {
        long until = SystemClock.elapsedRealtime() + 12000;
        while (!stopping) {
            Helper h = helper;
            if (h != null && !h.isClosed()) return h;
            try {
                helper = Helper.connect(this, helperEvents);
            } catch (IOException e) {
                if (SystemClock.elapsedRealtime() > until) {
                    finish("Ayrı ekran dayanıb. Telefonu monitora kabellə yenidən taxın və qoşulun");
                    break;
                }
                Thread.sleep(1000);
            }
        }
        // finish() may have interrupted this very thread; the goodbyes that follow must still be sent.
        Thread.interrupted();
        throw new InterruptedException();
    }

    // ---------------------------------------------------------------- monitors with our application

    private void connectLoop() throws InterruptedException {
        long deadline = SystemClock.elapsedRealtime() + 25000;
        int wrongCodes = 0;
        while (!stopping) {
            try {
                connecting("");
                Link l = Link.open(open(), Link.ROLE_PHONE, store, pairing);
                store.keyAccepted(l.peerId());
                monitorId = l.peerId();
                monitorName = l.peerName();
                String why = session(l);
                if (Proto.BYE_USER.equals(why)) {
                    endText = "Monitordan ayrıldı";
                    return;
                }
                deadline = SystemClock.elapsedRealtime() + 90000;
            } catch (Link.PairingException e) {
                if (e.storedKey) {
                    store.keyRejected(e.peerId);
                } else if (++wrongCodes >= 4) {
                    endText = e.getMessage();
                    return;
                } else {
                    connecting("Kod səhvdir. Monitorda yeni kod göstəriləcək");
                }
                deadline = SystemClock.elapsedRealtime() + 25000;
            } catch (IOException e) {
                if (stopping) return;
                Log.w("MonitorLink", "connect", e);
                if (SystemClock.elapsedRealtime() > deadline) {
                    endText = "Monitora qoşulmaq alınmadı: " + e.getMessage();
                    return;
                }
                connecting("Yenidən cəhd edilir…");
            }
            Thread.sleep(1500);
        }
    }

    private Pipe open() throws IOException, InterruptedException {
        switch (kind) {
            case Pipe.BLUETOOTH: return Connector.bluetooth(this, address);
            case Pipe.USB: return Connector.usb(this);
            default:
                try {
                    return Connector.tcp(this, address, Proto.TCP_PORT, 4000);
                } catch (IOException e) {
                    // The monitor may have received another address since the last time.
                    String now = monitorId == null ? null : findAddress(monitorId, 4000);
                    if (now == null || now.equals(address)) throw e;
                    address = now;
                    return Connector.tcp(this, address, Proto.TCP_PORT, 4000);
                }
        }
    }

    private String findAddress(final String id, long waitMs) throws InterruptedException {
        final String[] ip = new String[1];
        final CountDownLatch seen = new CountDownLatch(1);
        try (BeaconListener l = new BeaconListener(this, (b, from) -> {
            if (b.id.equals(id)) { ip[0] = from; seen.countDown(); }
        })) {
            seen.await(waitMs, TimeUnit.MILLISECONDS);
        } catch (IOException ignored) { }
        return ip[0];
    }

    private final Link.PairingUi pairing = new Link.PairingUi() {
        @Override public void showCode(String code, String peer) { }
        @Override public void askCode(String peer) {
            Status.codes.clear();
            Status.codePeer = peer;
            Status.set(Status.CONNECTING, "Qoşulur: " + peer, "Monitorda görünən 6 rəqəmli kodu yazın");
        }
        @Override public String pollCode(long waitMs) throws IOException {
            String c;
            try { c = Status.codes.poll(waitMs, TimeUnit.MILLISECONDS); }
            catch (InterruptedException e) { throw new IOException("cancelled"); }
            if (c != null && c.isEmpty()) {
                if (!stopping) finish("Kod yazılmadı");
                throw new IOException("cancelled");
            }
            return c;
        }
        @Override public void codeDone() {
            Status.codePeer = null;
            Status.changed();
        }
    };

    /** Runs one connection until it ends and returns the reason. */
    private String session(Link first) throws InterruptedException {
        Session s = new Session(first);
        try {
            if (stopping) return "";
            if (!s.infoReady.await(10, TimeUnit.SECONDS) || first.isClosed()) return s.reason;
            if (first.kind() == Pipe.BLUETOOTH) {
                Link wifi = upgrade(s);
                if (wifi != null) {
                    s.end();
                    s = new Session(wifi);
                    if (!s.infoReady.await(10, TimeUnit.SECONDS) || wifi.isClosed()) return s.reason;
                }
            }
            s.begin();
            s.reader.join();
            return s.reason;
        } finally {
            s.end();
            link = null;
        }
    }

    /**
     * Bluetooth is too slow for a good picture, so it is used to arrange a Wi-Fi connection: over a
     * network both devices already share, or one the phone opens itself. Null means stay on Bluetooth.
     */
    private Link upgrade(Session s) throws InterruptedException {
        connecting("Bluetooth ilə Wi-Fi bağlantısı qurulur…");
        Link w = tryAddresses(s);
        if (w != null) return w;
        if (!hotspot.start(this, 12000)) return null;
        s.link.send(Proto.WIFI_OFFER, new Out().str(hotspot.ssid).str(hotspot.password == null ? "" : hotspot.password).done());
        long until = SystemClock.elapsedRealtime() + 35000;
        while (SystemClock.elapsedRealtime() < until && !s.link.isClosed()) {
            String ip = findAddress(s.link.peerId(), 1500);
            if (ip != null) s.addresses = Collections.singletonList(ip);
            w = tryAddresses(s);
            if (w != null) return w;
        }
        s.link.send(Proto.WIFI_CANCEL);
        hotspot.stop();
        return null;
    }

    private Link tryAddresses(Session s) throws InterruptedException {
        for (String ip : s.addresses) {
            if (Thread.interrupted()) throw new InterruptedException();
            try {
                Link l = Link.open(Connector.tcp(this, ip, Proto.TCP_PORT, 1200), Link.ROLE_PHONE, store, pairing);
                // The address could belong to another monitor on this network.
                if (l.peerId().equals(s.link.peerId())) return l;
                l.closeAsync("");
            } catch (IOException ignored) { }
        }
        return null;
    }

    private void sendStatus() {
        Link l = link;
        if (l == null) return;
        int f = (own || ControlService.enabled() ? Proto.STATUS_CONTROL : 0) | (soundOn(l) ? Proto.STATUS_AUDIO : 0)
                | (own ? Proto.STATUS_OWN : 0);
        l.send(Proto.PHONE_STATUS, new Out().u8(f).done());
    }

    private boolean soundOn(Link l) {
        return prefs.sound() && l.kind() != Pipe.BLUETOOTH
                && (own ? Build.VERSION.SDK_INT >= 31 : AudioStreamer.possible(this));
    }

    private final class Session implements Link.Listener {
        final Link link;
        final Thread reader;
        final CountDownLatch infoReady = new CountDownLatch(1);
        volatile String reason = "";
        volatile List<String> addresses = Collections.emptyList();
        private volatile int width = 1280, height = 720;
        /** The part of the monitor that shows the picture; 0 when it did not say. */
        private volatile int viewWidth, viewHeight;
        private volatile Helper display;
        private int[] displaySize;
        private volatile H264Streamer video;
        private AudioStreamer audio;

        Session(Link l) {
            link = l;
            LinkService.this.link = l;
            if (stopping) l.closeAsync(Proto.BYE_USER);
            reader = new Thread(() -> {
                String why = l.run(this);
                reason = why == null ? "" : why;
                infoReady.countDown();
            }, "ml-read");
            reader.start();
        }

        void begin() throws InterruptedException {
            boolean slow = link.kind() == Pipe.BLUETOOTH;
            sendStatus();
            overlayOn();
            int[] box = slow ? new int[] {640, 400} : prefs.box();
            // A portrait monitor gets the same number of pixels, turned.
            boolean tall = height > width;
            int w = Math.min(width, tall ? box[1] : box[0]);
            int h = Math.min(height, tall ? box[0] : box[1]);
            link.setMaxVideoFrames(slow ? 3 : 8);
            if (own) {
                Helper d = helper();
                synchronized (this) {
                    displaySize = displaySize();
                    if (slow) d.video(link, displaySize, 12, 0.2, 600000);
                    else d.video(link, displaySize, 30, 0.17, 10000000);
                    display = d;
                }
                if (soundOn(link)) d.audio();
            } else {
                mirror(slow, w, h);
            }
            String how = link.kind() == Pipe.USB ? "USB kabel ilə"
                    : slow ? "Bluetooth ilə: görüntü sadələşdirilib. Yaxşı keyfiyyət üçün Wi-Fi və ya kabel seçin"
                    : "Wi-Fi ilə";
            if (own) how += "\nTətbiqlər monitorda açılır, telefonun ekranı sərbəstdir";
            active("Qoşulub: " + link.peerName(), how);
        }

        /** The size of the monitor's own display: the shape of the monitor within the chosen quality. */
        private int[] displaySize() {
            int[] box = link.kind() == Pipe.BLUETOOTH ? new int[] {640, 400} : prefs.box();
            int[] view = viewWidth > 0 && viewHeight > 0 ? new int[] {viewWidth, viewHeight} : new int[] {width, height};
            boolean tall = view[1] > view[0];
            return Screen.fit(view, tall ? box[1] : box[0], tall ? box[0] : box[1]);
        }

        /** The picture's place on the monitor changed, for example its buttons were hidden. */
        private synchronized void follow() {
            if (display == null) return;
            int[] now = displaySize();
            if (Arrays.equals(now, displaySize)) return;
            displaySize = now;
            display.resize(now);
        }

        private void mirror(boolean slow, int w, int h) {
            video = slow ? new H264Streamer(screen, link, w, h, 12, 0.2, 600000)
                         : new H264Streamer(screen, link, w, h, 30, 0.17, 10000000);
            video.start(() -> finish("Telefon ekranı kodlaya bilmədi. Keyfiyyəti azaldıb yenidən yoxlayın"));
            if (soundOn(link)) {
                audio = new AudioStreamer(AudioStreamer.playback(projection), link,
                        () -> link.send(Proto.NOTICE, new Out().str(AudioStreamer.FAILED).done()));
                audio.start();
            }
        }

        void end() {
            link.close(stopping ? Proto.BYE_USER : "");
            if (video != null) video.stop();
            if (audio != null) audio.stop();
            if (display != null) display.pause();
            video = null;
            audio = null;
            display = null;
        }

        @Override public void onMessage(int type, In in) {
            switch (type) {
                case Proto.INFO: {
                    width = Math.max(320, in.i32());
                    height = Math.max(240, in.i32());
                    List<String> ips = new ArrayList<>();
                    for (int n = in.u8(); n > 0; n--) ips.add(in.str());
                    addresses = ips;
                    if (in.left() >= 8) {
                        viewWidth = in.i32();
                        viewHeight = in.i32();
                    }
                    infoReady.countDown();
                    follow();
                    break;
                }
                case Proto.TOUCH: {
                    if (own) {
                        pass(type, in);
                        break;
                    }
                    int n = in.u8();
                    int[] id = new int[n], x = new int[n], y = new int[n];
                    for (int i = 0; i < n; i++) {
                        id[i] = in.u8();
                        x[i] = in.u16();
                        y[i] = in.u16();
                    }
                    ControlService.touch(id, x, y);
                    break;
                }
                case Proto.KEY: if (own) pass(type, in); else ControlService.key(in.u8()); break;
                case Proto.LAUNCH: if (own) pass(type, in); else ControlService.launch(in.str()); break;
                case Proto.KEYFRAME_REQ: {
                    if (own) pass(type, in);
                    H264Streamer v = video;
                    if (v != null) v.requestKey();
                    break;
                }
                case Proto.APPS_REQ: new Thread(this::sendApps, "ml-apps").start(); break;
                default: break; // newer monitor, unknown message
            }
        }

        private void pass(int type, In in) {
            Helper d = display;
            if (d != null) d.pass(type, in.data);
        }

        private void sendApps() {
            AppCatalog c = new AppCatalog(LinkService.this);
            Out o = new Out(4096).u16(c.apps.size());
            for (AppCatalog.App a : c.apps) o.str(a.component).str(a.label);
            link.sendBulk(Proto.APPS, o.done());
            int px = link.kind() == Pipe.BLUETOOTH ? 56 : 112;
            for (int i = 0; i < c.apps.size() && !link.isClosed(); i++) {
                byte[] png = c.icon(i, px);
                if (png != null) link.sendBulk(Proto.APP_ICON, new Out(png.length + 2).u16(i).raw(png).done());
            }
        }
    }

    // ---------------------------------------------------------------- monitors with only a browser

    private void browser() throws InterruptedException {
        int[] box = prefs.box();
        int[] quality = {55, 68, 80};
        final int boxW = Math.min(box[0], 1280), boxH = Math.min(box[1], 720);
        final int q = quality[prefs.quality()];
        final int[][] size = {{boxW, boxH}};
        final JpegStreamer jpeg = own ? null : new JpegStreamer(screen, boxW, boxH, q);
        final AppCatalog catalog = new AppCatalog(this);
        final byte[][] icons = new byte[catalog.apps.size()][];
        final boolean[] connected = {false};
        if (own) helper().jpeg(size[0], q); else jpeg.start();
        BrowserServer server = null;
        try {
            server = new BrowserServer(new BrowserServer.Host() {
                @Override public byte[] frame(long[] seen, long waitMs) throws InterruptedException {
                    if (!own) return jpeg.next(seen, waitMs);
                    Helper h = helper;
                    return h == null ? null : h.nextFrame(seen, waitMs);
                }
                private void pass(int type, Out o) {
                    Helper h = helper;
                    if (h != null) h.pass(type, o.done());
                }
                @Override public void touch(int[] ids, int[] xs, int[] ys) {
                    if (!own) {
                        ControlService.touch(ids, xs, ys);
                        return;
                    }
                    Out o = new Out().u8(ids.length);
                    for (int i = 0; i < ids.length; i++) o.u8(ids[i]).u16(xs[i]).u16(ys[i]);
                    pass(Proto.TOUCH, o);
                }
                @Override public void key(int code) {
                    if (own) pass(Proto.KEY, new Out().u8(code)); else ControlService.key(code);
                }
                @Override public void launch(String component) {
                    if (own) pass(Proto.LAUNCH, new Out().str(component)); else ControlService.launch(component);
                }
                @Override public void size(int w, int h) {
                    Helper d = helper;
                    if (!own || d == null || w < 160 || h < 160) return;
                    boolean tall = h > w;
                    size[0] = Screen.fit(new int[] {w, h}, tall ? boxH : boxW, tall ? boxW : boxH);
                    d.resize(size[0]);
                }
                @Override public boolean ownScreen() { return own; }
                @Override public String notice() {
                    String n = notice;
                    notice = "";
                    return n;
                }
                @Override public boolean controlEnabled() { return own || ControlService.enabled(); }
                @Override public String appsJson() {
                    StringBuilder b = new StringBuilder("[");
                    for (AppCatalog.App a : catalog.apps) {
                        if (b.length() > 1) b.append(',');
                        b.append("{\"c\":").append(BrowserServer.quote(a.component))
                                .append(",\"n\":").append(BrowserServer.quote(a.label)).append('}');
                    }
                    return b.append(']').toString();
                }
                @Override public byte[] icon(int i) {
                    if (i < 0 || i >= icons.length) return null;
                    synchronized (icons) {
                        if (icons[i] == null) icons[i] = catalog.icon(i, 96);
                        return icons[i];
                    }
                }
                @Override public void changed(String code, boolean in) {
                    if (in && !connected[0]) {
                        connected[0] = true;
                        overlayOn();
                    }
                }
            }, asset("index.html"), asset("monitor.apk"), BrowserServer.PORT);
            String shown = null;
            while (!stopping) {
                if (own && helper == null) helper().jpeg(size[0], q);
                List<String> ips = Connector.localAddresses();
                StringBuilder b = new StringBuilder();
                if (ips.isEmpty()) {
                    b.append("Telefonun hotspotunu açın və monitoru ona qoşun, yaxud hər ikisini eyni Wi-Fi-a qoşun.");
                } else {
                    b.append("Monitorun brauzerində bu ünvanı açın:\n");
                    for (String ip : ips) b.append("http://").append(ip).append(':').append(BrowserServer.PORT).append('\n');
                    b.append("Kod: ").append(server.code());
                    b.append("\n\nSəs bu rejimdə ötürülmür: telefonu monitora Bluetooth və ya AUX ilə qoşun.");
                }
                String now = b.toString() + connected[0];
                if (!now.equals(shown)) {
                    shown = now;
                    active(connected[0] ? "Brauzer qoşulub" : "Brauzer gözlənilir", b.toString());
                }
                Thread.sleep(1500);
            }
        } catch (IOException e) {
            endText = "Brauzer rejimi başlamadı: " + e.getMessage();
        } finally {
            if (server != null) server.close();
            if (jpeg != null) jpeg.stop();
        }
    }

    private byte[] asset(String name) throws IOException {
        try (InputStream in = getAssets().open(name)) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) > 0; ) o.write(b, 0, n);
            return o.toByteArray();
        }
    }

    // ---------------------------------------------------------------- notification

    private Notification notification(String text) {
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = getSystemService(NotificationManager.class);
            nm.createNotificationChannel(new NotificationChannel("link", "Monitor bağlantısı", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "link");
        } else {
            b = new Notification.Builder(this);
        }
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, LinkService.class).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE);
        return b.setSmallIcon(R.drawable.ic_stat).setContentTitle("MonitorLink").setContentText(text)
                .setContentIntent(open).setOngoing(true)
                .addAction(new Notification.Action.Builder(null, "Dayandır", stop).build())
                .build();
    }
}
