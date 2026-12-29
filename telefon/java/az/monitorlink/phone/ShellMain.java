package az.monitorlink.phone;

import android.annotation.TargetApi;
import android.content.ComponentName;
import android.content.Context;
import android.hardware.input.InputManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.util.Log;
import android.view.InputDevice;
import android.view.InputEvent;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import az.monitorlink.common.In;
import az.monitorlink.common.Link;
import az.monitorlink.common.Out;
import az.monitorlink.common.Pipe;
import az.monitorlink.common.Proto;
import java.io.BufferedReader;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * The helper that gives the monitor a display of its own. It is started over USB debugging with
 *
 *   CLASSPATH=(this APK) app_process /system/bin --nice-name=monitorlink-helper az.monitorlink.phone.ShellMain
 *
 * and so has the rights of "adb shell", which include opening applications on another display and
 * injecting touches there. It serves only our own application: at start it makes up a key and hands
 * it over in a broadcast that no ordinary application can send or receive (HelperReceiver).
 */
@TargetApi(29)
public final class ShellMain {
    private static final String NAME = "monitorlink-helper";
    private static final String TAG = "MonitorLink";
    private static final String APP = "az.monitorlink.phone";
    private static final String HOME = "az.monitorlink.phone/.CarHomeActivity";
    /** How long opened applications survive a lost connection. */
    private static final long KEEP_MS = 60000;

    private static CarDisplay display;
    private static Touch touch;
    private static Context context;
    private static volatile Session current;
    private static String port, key;

    public static void main(String... args) {
        int uid = Process.myUid();
        if (Build.VERSION.SDK_INT < 29 || (uid != Process.SHELL_UID && uid != 0)) {
            System.err.println("Android 10+ and adb shell are required");
            return;
        }
        try {
            if (keepOlder()) return;
            endOlder();
            Looper.prepareMainLooper();
            context = ShellContext.create();
            display = new CarDisplay(context);
            touch = new Touch();
            final ServerSocket server = new ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"));
            final byte[] secret = new byte[32];
            new SecureRandom().nextBytes(secret);
            port = String.valueOf(server.getLocalPort());
            key = Link.hex(secret);
            introduce();
            thread("accept", () -> accept(server, secret));
            thread("again", ShellMain::answerNewer);
            thread("update", ShellMain::watchUpdate);
            thread("app", ShellMain::watchApp);
            if (Build.VERSION.SDK_INT >= 33) thread("awake", ShellMain::keepAwake);
            Looper.loop();
        } catch (Exception e) {
            Log.e(TAG, "helper", e);
        }
        System.exit(1);
    }

    private static void thread(String name, Runnable r) { new Thread(r, "ml-" + name).start(); }

    /** Tells the application how to reach this process. */
    private static void introduce() {
        String out = exec("am", "broadcast", "--include-stopped-packages", "-n", "az.monitorlink.phone/.HelperReceiver",
                "--ei", "port", port, "--es", "key", key);
        if (out.contains("result=" + HelperReceiver.START_WAITING)) {
            exec("am", "start-foreground-service", "-n", "az.monitorlink.phone/.LinkService", "-a", LinkService.ACTION_WAIT);
        }
    }

    /**
     * A loose cable must not close what is open on the monitor: when a copy of the same version is
     * already running, it only introduces itself again and this one is not needed.
     */
    private static boolean keepOlder() {
        try (LocalSocket s = new LocalSocket()) {
            s.connect(new LocalSocketAddress(NAME));
            // Any application may take this name; only a real older copy has our rights.
            if (s.getPeerCredentials().getUid() != Process.myUid()) return false;
            s.setSoTimeout(8000);
            new DataOutputStream(s.getOutputStream()).writeUTF(String.valueOf(System.getenv("CLASSPATH")));
            return new DataInputStream(s.getInputStream()).readBoolean();
        } catch (IOException e) {
            return false;
        }
    }

    private static void answerNewer() {
        try {
            LocalServerSocket server = new LocalServerSocket(NAME);
            while (true) {
                try (LocalSocket s = server.accept()) {
                    if (s.getPeerCredentials().getUid() != Process.myUid()) continue;
                    s.setSoTimeout(3000);
                    boolean same = new DataInputStream(s.getInputStream()).readUTF().equals(System.getenv("CLASSPATH"));
                    if (same) introduce();
                    new DataOutputStream(s.getOutputStream()).writeBoolean(same);
                } catch (IOException e) {
                    Log.w(TAG, "again", e);
                }
            }
        } catch (IOException e) {
            Log.w(TAG, "again", e);
        }
    }

    /**
     * Some phones end the application together with its services when it is wiped from the list of
     * recent ones, and Android does not bring them back reliably. When its process disappears while
     * it was in use, it is asked whether it wants to wait for a browser again (introduce).
     */
    private static void watchApp() {
        String pid = null;
        boolean used = false;
        while (true) {
            SystemClock.sleep(pid == null ? 20000 : 5000);
            if (pid == null) {
                pid = findApp();
                used = false;
            }
            if (pid == null) continue;
            if (APP.equals(processName(pid))) {
                // Low while something is visible or a foreground service runs, 900 and more in the background.
                String adj = read(new File("/proc/" + pid + "/oom_score_adj"));
                if (adj.matches("-?\\d+")) used = Integer.parseInt(adj) < 500;
            } else {
                pid = null;
                if (used) introduce();
            }
        }
    }

    private static String findApp() {
        File[] all = new File("/proc").listFiles();
        if (all != null) for (File f : all) {
            if (f.getName().matches("\\d+") && APP.equals(processName(f.getName()))) return f.getName();
        }
        return null;
    }

    private static String processName(String pid) {
        String s = read(new File("/proc/" + pid + "/cmdline"));
        int end = s.indexOf(0);
        return end < 0 ? s : s.substring(0, end);
    }

    /** The beginning of a small file, or an empty string. */
    private static String read(File f) {
        byte[] b = new byte[128];
        try (FileInputStream in = new FileInputStream(f)) {
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, "US-ASCII").trim();
        } catch (IOException e) {
            return "";
        }
    }

    /** Another copy may still run from an earlier start. */
    private static void endOlder() {
        File[] all = new File("/proc").listFiles();
        if (all == null) return;
        for (File f : all) {
            if (!f.getName().matches("\\d+") || Integer.parseInt(f.getName()) == Process.myPid()) continue;
            byte[] b = new byte[NAME.length()];
            try (FileInputStream in = new FileInputStream(new File(f, "cmdline"))) {
                if (in.read(b) == b.length && NAME.equals(new String(b, "US-ASCII"))) Process.killProcess(Integer.parseInt(f.getName()));
            } catch (IOException ignored) { }
        }
    }

    /** After the application is updated or removed this process would keep running outdated code. */
    private static void watchUpdate() {
        String apk = System.getenv("CLASSPATH");
        while (apk == null || new File(apk).exists()) SystemClock.sleep(5000);
        System.exit(0);
    }

    /**
     * The monitor's display has a screen timeout of its own, and a touch does not end it: when it has
     * run out, touches are ignored, and since Android 16 the applications there are stopped as well.
     */
    @TargetApi(33)
    private static void keepAwake() {
        try {
            Object binder = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, "power");
            Object power = Class.forName("android.os.IPowerManager$Stub").getMethod("asInterface", IBinder.class).invoke(null, binder);
            Method active = Class.forName("android.os.IPowerManager")
                    .getMethod("userActivity", int.class, long.class, int.class, int.class);
            while (true) {
                int id = display.id(0);
                if (id >= 0) {
                    active.invoke(power, id, SystemClock.uptimeMillis(), 0, 0);
                    // So that the first touch after the phone went to sleep does not have to wait.
                    touch.prepare();
                }
                SystemClock.sleep(4000);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w(TAG, "keep awake", e);
        } catch (InterruptedException ignored) { }
    }

    private static String exec(String... command) {
        StringBuilder out = new StringBuilder();
        try {
            java.lang.Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
            p.getOutputStream().close();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                for (String l; (l = r.readLine()) != null; ) out.append(l).append('\n');
            }
            p.waitFor();
        } catch (IOException | InterruptedException e) {
            out.append("Error: ").append(e);
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- serving the application

    private static void accept(ServerSocket server, byte[] key) {
        // Every application on the phone can connect, so strangers may only take a few places.
        final Semaphore strangers = new Semaphore(8);
        while (true) {
            strangers.acquireUninterruptibly();
            try {
                Socket s = server.accept();
                thread("client", () -> {
                    Link l = null;
                    try {
                        s.setTcpNoDelay(true);
                        // Without the key the handshake fails, whoever connects.
                        l = Link.open(new Pipe(Pipe.WIFI, s.getInputStream(), s.getOutputStream(), 4000, s),
                                Link.ROLE_MONITOR, new HelperKey(key), null);
                    } catch (IOException e) {
                        // Also the application's own check whether this process is alive.
                        Log.i(TAG, "client: " + e.getMessage());
                    } finally {
                        strangers.release();
                    }
                    if (l != null) serve(l);
                });
            } catch (IOException e) {
                strangers.release();
                Log.w(TAG, "accept", e);
                SystemClock.sleep(200);
            }
        }
    }

    private static void serve(Link l) {
        Session s = new Session(l), old;
        synchronized (ShellMain.class) {
            old = current;
            current = s;
        }
        if (old != null) {
            // Its streamers must let go of the display before the new ones take it.
            old.link.closeAsync(Proto.BYE_REPLACED);
            try { old.ended.await(5, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
        }
        String why;
        try {
            why = l.run(s);
        } finally {
            s.end();
        }
        if (!Proto.BYE_USER.equals(why)) SystemClock.sleep(KEEP_MS);
        synchronized (ShellMain.class) {
            if (current != s) return;
            current = null;
            touch.release();
            display.release();
        }
    }

    private static final class Session implements Link.Listener {
        final Link link;
        final CountDownLatch ended = new CountDownLatch(1);
        private H264Streamer video;
        private JpegStreamer jpeg;
        private AudioStreamer audio;
        private boolean refusalTold;

        Session(Link l) { link = l; }

        /** Ends the streams; what is open on the display stays open. */
        private void pause() {
            if (video != null) video.stop();
            if (jpeg != null) jpeg.stop();
            if (audio != null) audio.stop();
            video = null;
            jpeg = null;
            audio = null;
            touch.update(new int[0], new int[0], new int[0]);
        }

        void end() {
            pause();
            ended.countDown();
        }

        @Override public void onMessage(int type, In in) {
            switch (type) {
                case Proto.H_VIDEO: {
                    display.resize(in.i32(), in.i32());
                    if (video != null) video.stop();
                    int fps = in.i32();
                    double bits = in.i32() / 1000.0;
                    // The display already has the size of the picture, so there is nothing to scale down.
                    video = new H264Streamer(display, link, 4096, 4096, fps, bits, in.i32());
                    video.start(() -> error(true, "Telefon görüntünü kodlaya bilmədi. Keyfiyyəti azaldıb yenidən yoxlayın"));
                    prepareDisplay();
                    break;
                }
                case Proto.H_JPEG: {
                    display.resize(in.i32(), in.i32());
                    if (jpeg != null) jpeg.stop();
                    jpeg = new JpegStreamer(display, 4096, 4096, in.i32());
                    jpeg.start();
                    prepareDisplay();
                    break;
                }
                case Proto.H_JPEG_WANT: {
                    final JpegStreamer j = jpeg;
                    final long[] seen = {in.i64()};
                    if (j != null) thread("frame", () -> {
                        try {
                            byte[] f = j.next(seen, 1000);
                            if (f != null) link.send(Proto.H_JPEG_FRAME, new Out(f.length + 8).i64(seen[0]).raw(f).done());
                        } catch (InterruptedException ignored) { }
                    });
                    break;
                }
                case Proto.H_STOP: pause(); break;
                case Proto.H_SIZE: display.resize(in.i32(), in.i32()); break;
                case Proto.H_AUDIO:
                    if (audio == null && Build.VERSION.SDK_INT >= 31) {
                        audio = new AudioStreamer(ShellMain::openSubmix, link, () -> error(false, AudioStreamer.FAILED));
                        audio.start();
                    }
                    break;
                case Proto.H_SLOW: if (video != null) video.congested(); break;
                case Proto.KEYFRAME_REQ: if (video != null) video.requestKey(); break;
                case Proto.TOUCH: {
                    int n = in.u8();
                    int[] id = new int[n], x = new int[n], y = new int[n];
                    for (int i = 0; i < n; i++) {
                        id[i] = in.u8();
                        x[i] = in.u16();
                        y[i] = in.u16();
                    }
                    touch.update(id, x, y);
                    break;
                }
                case Proto.KEY: {
                    int k = in.u8();
                    if (k == Proto.KEY_BACK) touch.key(KeyEvent.KEYCODE_BACK);
                    else if (k == Proto.KEY_HOME) thread("home", () -> open(HOME));
                    break;
                }
                case Proto.LAUNCH: {
                    final String component = in.str();
                    thread("launch", () -> {
                        ComponentName c = ComponentName.unflattenFromString(component);
                        if (c != null && !open(c.flattenToShortString())) error(false, "Bu tətbiq monitorun ekranında açılmır");
                    });
                    break;
                }
                default: break;
            }
        }

        /** Fatal means that no picture can be made at all. */
        private void error(boolean fatal, String text) { link.send(Proto.H_ERROR, new Out().u8(fatal ? 1 : 0).str(text).done()); }

        /** Without this the picture is fine and nothing reacts, with no hint why. */
        void touchRefused(boolean always) {
            if (refusalTold) return;
            refusalTold = true;
            error(false, always ? "Telefon toxunuşa icazə vermir. Tərtibatçı seçimlərində «USB sazlama (Təhlükəsizlik ayarları)» "
                    + "bəndini yandırın və telefonu söndürüb yandırın"
                    : "Bu telefonun ekranı sönülü olanda toxunuş işləmir. Telefonun ekranını yandırın");
        }

        private void prepareDisplay() {
            thread("prepare", () -> {
                try {
                    int id = display.id(5000);
                    if (id < 0) return;
                    // An empty display produces no picture at all.
                    if (display.takeFresh()) {
                        open(HOME);
                        // Before Android 13 the helper may not make a display that applications fully trust.
                        if (Build.VERSION.SDK_INT < 33) {
                            error(false, "Android 13-dən köhnə telefonlarda bəzi səhifələr və klaviatura telefonun ekranında açıla bilər");
                        }
                    }
                    // Optional comforts; a phone that does not know them still works.
                    if (Build.VERSION.SDK_INT >= 31) {
                        // Portrait-only applications then use the wide display instead of turning it.
                        exec("wm", "set-ignore-orientation-request", "-d", String.valueOf(id), "true");
                        // The keyboard belongs on the monitor, not on the phone.
                        Object wm = Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").invoke(null);
                        wm.getClass().getMethod("setDisplayImePolicy", int.class, int.class).invoke(wm, id, 0);
                    }
                } catch (ReflectiveOperationException | RuntimeException e) {
                    Log.w(TAG, "display settings", e);
                } catch (InterruptedException ignored) { }
            });
        }

    }

    /** Opens an application on the monitor's display; one that is open on the phone moves over. */
    private static boolean open(String component) {
        try {
            int id = display.id(5000);
            if (id < 0) return false;
            String out = exec("am", "start", "--display", String.valueOf(id), "-a", "android.intent.action.MAIN",
                    "-c", "android.intent.category.LAUNCHER", "-f", "0x10200000", "-n", component);
            if (!out.contains("Error") && !out.contains("Exception")) return true;
            Log.w(TAG, out);
        } catch (InterruptedException ignored) { }
        return false;
    }

    /** Everything the phone plays; while this is open the phone's own speaker is silent. */
    @TargetApi(31)
    private static AudioRecord openSubmix(android.media.AudioFormat format, int bytes) {
        return new AudioRecord.Builder().setContext(context).setAudioSource(MediaRecorder.AudioSource.REMOTE_SUBMIX)
                .setAudioFormat(format).setBufferSizeInBytes(bytes).build();
    }

    // ---------------------------------------------------------------- input

    /** Turns "these fingers are down" into the event stream Android expects. */
    private static final class Touch {
        private final InputManager input = (InputManager) context.getSystemService(Context.INPUT_SERVICE);
        private final Method inject = InputManager.class.getMethod("injectInputEvent", InputEvent.class, int.class);
        private final Method setDisplay = InputEvent.class.getMethod("setDisplayId", int.class);
        private final List<int[]> fingers = new ArrayList<>(); // number, pointer id, x, y
        private final PowerManager power = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
        private long downTime;
        /** This phone does not let us inject anything at all. */
        private boolean refused;
        private TouchPad pad;
        private boolean padFailed;
        /** The fingers that are down now were put down on the pad. */
        private boolean onPad;

        Touch() throws NoSuchMethodException { }

        /** Whether injected input would be ignored. */
        private boolean needsPad() { return Build.VERSION.SDK_INT >= 33 && (refused || !power.isInteractive()); }

        /** The imitated hardware, or null when this phone does not allow it. */
        private TouchPad pad() {
            if (Build.VERSION.SDK_INT < 33 || padFailed) return null;
            try {
                String id = display.uniqueId();
                if (id == null) return null;
                if (pad != null && !pad.display.equals(id)) release();
                if (pad == null) pad = new TouchPad(input, id);
            } catch (IOException | ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "pad", e);
                padFailed = true;
            }
            return pad;
        }

        synchronized void prepare() { if (needsPad()) pad(); }

        synchronized void release() {
            if (pad != null) pad.close();
            pad = null;
        }

        private void tellRefused() {
            Session s = current;
            if (s != null) s.touchRefused(refused);
        }

        synchronized void update(int[] ids, int[] xs, int[] ys) {
            if (fingers.isEmpty()) {
                if (ids.length == 0) return;
                onPad = needsPad() && pad() != null;
                if (!onPad && needsPad()) tellRefused();
            }
            boolean before = refused;
            if (onPad) touchPad(ids, xs, ys);
            else inject(ids, xs, ys);
            if (refused && !before) {
                // The very first touch has just been refused; it is repeated the other way.
                fingers.clear();
                onPad = pad() != null;
                if (onPad) touchPad(ids, xs, ys);
                else tellRefused();
            }
        }

        private void touchPad(int[] ids, int[] xs, int[] ys) {
            List<TouchPad.Finger> all = new ArrayList<>();
            boolean[] used = new boolean[TouchPad.FINGERS];
            for (int i = fingers.size() - 1; i >= 0; i--) {
                int[] f = fingers.get(i);
                int at = indexOf(ids, f[0]);
                if (at >= 0) {
                    f[2] = xs[at];
                    f[3] = ys[at];
                } else {
                    fingers.remove(i);
                }
                used[f[1]] = true;
                all.add(new TouchPad.Finger(f[1], at >= 0, display.natural(f[2], f[3])));
            }
            for (int i = 0; i < ids.length; i++) {
                boolean known = false;
                for (int[] f : fingers) known |= f[0] == ids[i];
                int pointer = 0;
                while (pointer < used.length && used[pointer]) pointer++;
                if (known || pointer == used.length) continue;
                used[pointer] = true;
                fingers.add(new int[] {ids[i], pointer, xs[i], ys[i]});
                all.add(new TouchPad.Finger(pointer, true, display.natural(xs[i], ys[i])));
            }
            try {
                if (pad != null) pad.send(all);
            } catch (IOException e) {
                Log.w(TAG, "pad", e);
                release();
            }
        }

        private void inject(int[] ids, int[] xs, int[] ys) {
            for (int i = fingers.size() - 1; i >= 0; i--) {
                if (indexOf(ids, fingers.get(i)[0]) >= 0) continue;
                send(fingers.size() == 1 ? MotionEvent.ACTION_UP : pointer(MotionEvent.ACTION_POINTER_UP, i));
                fingers.remove(i);
            }
            boolean moved = false;
            for (int[] f : fingers) {
                int i = indexOf(ids, f[0]);
                moved |= f[2] != xs[i] || f[3] != ys[i];
                f[2] = xs[i];
                f[3] = ys[i];
            }
            if (moved) send(MotionEvent.ACTION_MOVE);
            for (int i = 0; i < ids.length; i++) {
                boolean known = false;
                for (int[] f : fingers) known |= f[0] == ids[i];
                if (known) continue;
                int pointer = 0;
                for (boolean used = true; used; ) {
                    used = false;
                    for (int[] f : fingers) used |= f[1] == pointer;
                    if (used) pointer++;
                }
                fingers.add(new int[] {ids[i], pointer, xs[i], ys[i]});
                if (fingers.size() == 1) {
                    downTime = SystemClock.uptimeMillis();
                    send(MotionEvent.ACTION_DOWN);
                } else {
                    send(pointer(MotionEvent.ACTION_POINTER_DOWN, fingers.size() - 1));
                }
            }
        }

        private static int pointer(int action, int index) { return action | index << MotionEvent.ACTION_POINTER_INDEX_SHIFT; }

        private static int indexOf(int[] a, int v) {
            for (int i = 0; i < a.length; i++) if (a[i] == v) return i;
            return -1;
        }

        private void send(int action) {
            int n = fingers.size();
            MotionEvent.PointerProperties[] p = new MotionEvent.PointerProperties[n];
            MotionEvent.PointerCoords[] c = new MotionEvent.PointerCoords[n];
            for (int i = 0; i < n; i++) {
                int[] f = fingers.get(i);
                p[i] = new MotionEvent.PointerProperties();
                p[i].id = f[1];
                p[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
                float[] at = display.locate(f[2], f[3]);
                c[i] = new MotionEvent.PointerCoords();
                c[i].x = at[0];
                c[i].y = at[1];
                c[i].pressure = 1;
                c[i].size = 1;
            }
            MotionEvent e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, n, p, c, 0, 0, 1, 1, 0, 0,
                    InputDevice.SOURCE_TOUCHSCREEN, 0);
            inject(e);
            e.recycle();
        }

        synchronized void key(int code) {
            if (needsPad()) {
                backOnPad();
                return;
            }
            if (Build.VERSION.SDK_INT < 34 && fingers.isEmpty() && !focused()) focus();
            long t = SystemClock.uptimeMillis();
            for (int action = KeyEvent.ACTION_DOWN; action <= KeyEvent.ACTION_UP; action++) {
                inject(new KeyEvent(t, SystemClock.uptimeMillis(), action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0,
                        InputDevice.SOURCE_KEYBOARD));
            }
            if (refused) backOnPad();
        }

        /** Back is the only key that is ever sent. */
        private void backOnPad() {
            if (goBack()) return;
            try {
                if (pad() != null) pad.back();
                else tellRefused();
            } catch (IOException e) {
                Log.w(TAG, "pad", e);
                release();
            }
        }

        /** Asks the open app itself to go back: Xiaomi drops the Back key, even a real one, while the phone's screen is off. */
        private boolean goBack() {
            if (Build.VERSION.SDK_INT < 34) return false;
            try {
                if (!focused()) focusTask();
                // Otherwise the phone's own screen would go back.
                if (!focused()) return false;
                Object tasks = tasks();
                Class<?> remote = Class.forName("android.os.RemoteCallback");
                Class<?> listener = Class.forName("android.os.RemoteCallback$OnResultListener");
                Object nobody = remote.getConstructor(listener).newInstance(
                        Proxy.newProxyInstance(listener.getClassLoader(), new Class<?>[] {listener}, (o, m, a) -> null));
                Object info = tasks.getClass().getMethod("startBackNavigation", remote,
                        Class.forName("android.window.BackAnimationAdapter")).invoke(tasks, nobody, null);
                if (info == null) return false;
                Object app = info.getClass().getMethod("getOnBackInvokedCallback").invoke(info);
                if (app != null) Class.forName("android.window.IOnBackInvokedCallback").getMethod("onBackInvoked").invoke(app);
                info.getClass().getMethod("onBackNavigationFinished", boolean.class).invoke(info, app != null);
                return app != null;
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "back", e);
                return false;
            }
        }

        private Object tasks() throws ReflectiveOperationException {
            return Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null);
        }

        /** Makes the monitor's display the one in use when a touch cannot be injected. */
        private void focusTask() throws ReflectiveOperationException {
            try {
                Object tasks = tasks();
                List<?> all = (List<?>) tasks.getClass().getMethod("getAllRootTaskInfosOnDisplay", int.class).invoke(tasks, display.id(0));
                for (Object t : all) {
                    if (!t.getClass().getField("visible").getBoolean(t)) continue;
                    tasks.getClass().getMethod("setFocusedRootTask", int.class).invoke(tasks, t.getClass().getField("taskId").getInt(t));
                    break;
                }
                for (int i = 0; i < 10 && !focused(); i++) SystemClock.sleep(50);
            } catch (InterruptedException ignored) { }
        }

        /** Whether the monitor's display was used last. Before Android 14 only that one receives keys. */
        private boolean focused() {
            try {
                Object tasks = tasks();
                Object top = tasks.getClass().getMethod(Build.VERSION.SDK_INT >= 31 ? "getFocusedRootTaskInfo" : "getFocusedStackInfo")
                        .invoke(tasks);
                return top != null && top.getClass().getField("displayId").getInt(top) == display.id(0);
            } catch (ReflectiveOperationException | RuntimeException e) {
                Log.w(TAG, "focus", e);
            } catch (InterruptedException ignored) { }
            return false;
        }

        /** Makes the monitor's display the one in use, with a touch that is taken back at once. */
        private void focus() {
            fingers.add(new int[] {-1, 0, 32768, 32768});
            downTime = SystemClock.uptimeMillis();
            send(MotionEvent.ACTION_DOWN);
            send(MotionEvent.ACTION_CANCEL);
            fingers.clear();
            for (int i = 0; i < 10 && !focused(); i++) SystemClock.sleep(50);
        }

        private void inject(InputEvent e) {
            try {
                int id = display.id(0);
                if (id < 0) return;
                setDisplay.invoke(e, id);
                inject.invoke(input, e, 0);
            } catch (InvocationTargetException ex) {
                Log.w(TAG, "inject", ex.getCause());
                // Xiaomi, for one, wants "USB debugging (Security settings)" for this.
                if (ex.getCause() instanceof SecurityException) refused = true;
            } catch (ReflectiveOperationException ex) {
                Log.w(TAG, "inject", ex);
            } catch (InterruptedException ignored) { }
        }
    }
}
