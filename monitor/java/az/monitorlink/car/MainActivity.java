package az.monitorlink.car;

import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.hardware.usb.UsbDevice;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.SurfaceHolder;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import az.monitorlink.common.Link;
import az.monitorlink.common.Out;
import az.monitorlink.common.Proto;
import java.util.List;

public final class MainActivity extends Activity implements Host.Ui {
    private final Handler main = new Handler(Looper.getMainLooper());
    private Host host;
    private MirrorView mirror;
    private GridView grid;
    private boolean menu, wide;
    private Link greeted;
    private long lastHint;
    /** The phone whose menu was already opened by itself. */
    private String welcomed = "";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setContentView(R.layout.main);
        setVolumeControlStream(AudioManager.STREAM_MUSIC);
        host = Host.get(this);
        Intent s = new Intent(this, HostService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s);

        mirror = findViewById(R.id.mirror);
        mirror.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h) { host.video.setSurface(h.getSurface()); }
            @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int height) { }
            @Override public void surfaceDestroyed(SurfaceHolder h) { host.video.setSurface(null); }
        });
        ((View) mirror.getParent()).addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> host.view(r - l, b - t));
        mirror.listen(m -> {
            hintControl();
            host.send(Proto.TOUCH, m);
        });

        grid = findViewById(R.id.apps);
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((p, v, i, id) -> {
            hintControl();
            host.send(Proto.LAUNCH, new Out().str(host.apps.get(i).component).done());
            menu(false);
        });

        click(R.id.b_screen, () -> menu(false));
        click(R.id.b_apps, () -> menu(true));
        click(R.id.b_back, () -> key(Proto.KEY_BACK));
        click(R.id.b_home, () -> key(Proto.KEY_HOME));
        click(R.id.b_recent, () -> key(Proto.KEY_RECENTS));
        click(R.id.b_wide, () -> wide(true));
        click(R.id.b_show, () -> wide(false));
        click(R.id.b_off, host::disconnect);
        click(R.id.open_wifi, () -> open(Settings.ACTION_WIFI_SETTINGS));
        click(R.id.open_bluetooth, () -> open(Settings.ACTION_BLUETOOTH_SETTINGS));
        click(R.id.find_usb, this::chooseUsb);
        click(R.id.forget, this::forget);
        click(R.id.wireless, this::wireless);
        menu(false);
    }

    @Override protected void onStart() {
        super.onStart();
        host.ui(this);
        onHost();
        onApps();
        if (host.width > 0) onVideoSize(host.width, host.height);
        main.post(refresh);
    }

    @Override protected void onStop() {
        host.ui(null);
        main.removeCallbacks(refresh);
        super.onStop();
    }

    /** The first page shows the current addresses and Bluetooth state, which change without notice. */
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (host.link == null) showWays();
            main.postDelayed(this, 2000);
        }
    };

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | View.SYSTEM_UI_FLAG_FULLSCREEN | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
        }
    }

    /** The head unit's own Back key acts on the phone while it is connected. */
    @Override public void onBackPressed() {
        if (menu) menu(false);
        else if (host.link != null) key(Proto.KEY_BACK);
        else moveTaskToBack(true);
    }

    private void click(int id, Runnable r) { findViewById(id).setOnClickListener(v -> r.run()); }
    private void show(int id, boolean on) { findViewById(id).setVisibility(on ? View.VISIBLE : View.GONE); }
    private void text(int id, String s) { ((TextView) findViewById(id)).setText(s); }

    private void open(String action) {
        try { startActivity(new Intent(action)); }
        catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(this, "Bu ayarı monitorun öz menyusundan açın", Toast.LENGTH_LONG).show();
        }
    }

    // ---------------------------------------------------------------- connected

    private void key(int code) {
        hintControl();
        menu(false);
        host.send(Proto.KEY, new byte[] {(byte) code});
    }

    private void menu(boolean on) {
        menu = on;
        grid.setVisibility(on ? View.VISIBLE : View.GONE);
        ((Button) findViewById(R.id.b_apps)).setTextColor(getResources().getColor(on ? R.color.accent : R.color.text));
        ((Button) findViewById(R.id.b_screen)).setTextColor(getResources().getColor(on ? R.color.text : R.color.accent));
        if (on && host.apps.isEmpty()) host.send(Proto.APPS_REQ, new byte[0]);
    }

    private void wide(boolean on) {
        wide = on;
        if (on) menu(false);
        show(R.id.bar, !on);
        show(R.id.b_show, on);
    }

    private void hintControl() {
        long now = System.currentTimeMillis();
        if (host.control || now - lastHint < 6000) return;
        lastHint = now;
        Toast.makeText(this, "Telefonda MonitorLink-i açıb «Monitordan toxunuşla idarə» icazəsini verin", Toast.LENGTH_LONG).show();
    }

    @Override public void onVideoSize(int w, int h) { mirror.videoSize(w, h); }
    @Override public void onNotice(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }
    @Override public void onApps() { adapter.notifyDataSetChanged(); }

    @Override public void onHost() {
        Link l = host.link;
        String code = host.code;
        show(R.id.code_panel, code != null);
        if (code != null) {
            text(R.id.code_text, host.codePeer + " qoşulmaq istəyir. Bu kodu telefonda yazın:");
            text(R.id.code, code);
        }
        // Until the first picture arrives the page explains what is going on.
        boolean picture = l != null && host.width > 0;
        show(R.id.welcome, !picture);
        text(R.id.headline, l == null ? "Telefon gözlənilir" : l.peerName() + " qoşuldu, görüntü gəlir…");
        text(R.id.note, host.note);
        show(R.id.note, !host.note.isEmpty());
        if (l == null) showWays();
        if (picture) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (l != null && l != greeted) {
            greeted = l;
            menu(false);
            if (wide) wide(true);
        }
        // Our own display starts empty, so the menu is shown first; after a short interruption it is not.
        // The menu is its home, so the two keys of the phone's own screen have nothing to do there.
        show(R.id.b_home, !host.own);
        show(R.id.b_recent, !host.own);
        if (picture && host.own && !welcomed.equals(l.peerId())) {
            welcomed = l.peerId();
            menu(true);
        }
    }

    // ---------------------------------------------------------------- waiting

    private void showWays() {
        List<String> ips = Announcer.addresses();
        StringBuilder b = new StringBuilder("Wi-Fi: ");
        if (ips.isEmpty()) {
            b.append("monitor heç bir şəbəkədə deyil. Telefonun hotspotunu açıb monitoru ona qoşun.");
        } else {
            b.append("hazırdır, ünvan ");
            for (int i = 0; i < ips.size(); i++) b.append(i > 0 ? ", " : "").append(ips.get(i));
        }
        text(R.id.wifi, b.toString());

        BluetoothAdapter a = host.bluetooth();
        String bt;
        try {
            if (a == null) bt = "bu monitorda Bluetooth tətbiqlərə açıq deyil. Wi-Fi və ya USB istifadə edin.";
            else if (!a.isEnabled()) bt = "söndürülüb. Ayarlardan açın.";
            else bt = "hazırdır. Telefonu «" + a.getName() + "» ilə bir dəfə cütləşdirin.";
        } catch (SecurityException e) {
            bt = "icazə verilməyib.";
        }
        text(R.id.bluetooth, "Bluetooth: " + bt);
        boolean ready = host.usb.available();
        text(R.id.usb, "USB kabel: " + (!ready ? "bu monitorun USB girişi telefon qoşulmasını dəstəkləmir."
                : host.usb.wireless() ? "yalnız telefonu hazırlayır. Taxın, «Telefon hazırdır» yazılanda çıxarıb Wi-Fi və ya Bluetooth ilə qoşulun."
                : "telefonu monitorun USB girişinə taxın və icazəni təsdiqləyin."));
        show(R.id.wireless_row, ready);
        text(R.id.wireless, host.usb.wireless() ? "Kabelsiz işlətmə: açıqdır" : "Kabelsiz işlətmə: bağlıdır");
    }

    private void wireless() {
        final boolean on = host.usb.wireless();
        new AlertDialog.Builder(this).setTitle("Kabelsiz işlətmə")
                .setMessage("Açıq olanda kabel yalnız telefonu hazırlayır:\n\n"
                        + "1. Telefonu monitorun USB girişinə taxın.\n"
                        + "2. «Telefon hazırdır» yazılanda kabeli çıxarın.\n"
                        + "3. Telefonda Wi-Fi və ya Bluetooth ilə qoşulun.\n\n"
                        + "Telefon söndürülüb yandırılandan və ya USB rejimi dəyişəndən sonra bunu təkrarlayın.\n\n"
                        + "Bağlı olanda telefon kabellə qoşulur və kabel çıxanda ayrı ekran dayanır.")
                .setPositiveButton(on ? "Söndür" : "Yandır", (d, w) -> {
                    host.usb.wireless(!on);
                    showWays();
                })
                .setNegativeButton("Bağla", null).show();
    }

    private void chooseUsb() {
        final List<UsbDevice> list = host.usb.devices();
        if (list.isEmpty()) {
            Toast.makeText(this, "USB-də cihaz görünmür. Kabelin data ötürdüyünü və başqa USB girişini yoxlayın.", Toast.LENGTH_LONG).show();
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) {
            UsbDevice d = list.get(i);
            String n = d.getProductName() == null ? "" : d.getProductName();
            String m = d.getManufacturerName() == null ? "" : d.getManufacturerName();
            names[i] = (m + " " + n).trim() + String.format("  (%04x:%04x)", d.getVendorId(), d.getProductId());
        }
        new AlertDialog.Builder(this).setTitle("Telefonu seçin")
                .setItems(names, (d, i) -> host.usb.choose(list.get(i)))
                .setNegativeButton("Bağla", null).show();
    }

    private void forget() {
        new AlertDialog.Builder(this).setTitle("Tanınan telefonlar silinsin?")
                .setMessage("Növbəti qoşulmada hər telefon üçün yenidən kod tələb olunacaq.")
                .setPositiveButton("Sil", (d, w) -> host.store.forgetAll())
                .setNegativeButton("Ləğv et", null).show();
    }

    private final BaseAdapter adapter = new BaseAdapter() {
        @Override public int getCount() { return host == null ? 0 : host.apps.size(); }
        @Override public Object getItem(int i) { return host.apps.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public View getView(int i, View v, ViewGroup parent) {
            if (v == null) v = getLayoutInflater().inflate(R.layout.app, parent, false);
            Host.App a = host.apps.get(i);
            ((ImageView) v.findViewById(R.id.icon)).setImageBitmap(a.icon);
            ((TextView) v.findViewById(R.id.label)).setText(a.label);
            return v;
        }
    };
}
