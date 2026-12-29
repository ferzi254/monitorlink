package az.monitorlink.phone;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.ActivityNotFoundException;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.hardware.usb.UsbAccessory;
import android.hardware.usb.UsbManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import az.monitorlink.common.Pipe;
import az.monitorlink.common.Proto;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity implements Status.Listener {
    private static final int REQUEST_PERMISSIONS = 1;
    private static final int REQUEST_CAPTURE = 2;
    private static final String ACTION_USB = "az.monitorlink.phone.USB_PERMISSION";

    private static final class Target {
        final int kind;
        final String address, id, name;
        Target(int kind, String address, String id, String name) {
            this.kind = kind;
            this.address = address;
            this.id = id;
            this.name = name;
        }
    }

    private Prefs prefs;
    private Target pending;
    private Runnable afterPermissions;
    private AlertDialog codeDialog;
    private AlertDialog searchDialog;
    private BeaconListener search;
    private BroadcastReceiver usbReceiver;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = new Prefs(this);
        setContentView(R.layout.main);
        click(R.id.stop, LinkService::stopRunning);
        click(R.id.wifi, this::searchWifi);
        click(R.id.bluetooth, () -> withPermissions(this::chooseBluetooth, bluetoothPermissions()));
        click(R.id.usb, this::startUsb);
        click(R.id.browser, () -> begin(new Target(LinkService.BROWSER, "", null, "Brauzer")));
        click(R.id.cast, this::openCast);
        click(R.id.control, () -> open(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));
        click(R.id.app_info, () -> open(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", getPackageName(), null))));

        click(R.id.own_help, this::ownHelp);
        toggle(R.id.own, "own", prefs.own() && Helper.possible());
        findViewById(R.id.own).setEnabled(Helper.possible());
        findViewById(R.id.own_help).setVisibility(Helper.possible() ? View.VISIBLE : View.GONE);

        Switch standby = findViewById(R.id.standby);
        standby.setEnabled(Helper.possible());
        standby.setChecked(prefs.standby());
        standby.setOnCheckedChangeListener((v, on) -> {
            // Also called when onStatus() shows that the notification's button has switched it off.
            if (on == prefs.standby()) return;
            prefs.set("standby", on);
            String[] p = on && Build.VERSION.SDK_INT >= 33 ? new String[] {Manifest.permission.POST_NOTIFICATIONS} : new String[0];
            withPermissions(() -> LinkService.updateWaiting(this), p);
            onStatus();
        });
        click(R.id.forget, () -> {
            LinkService.forgetBrowsers(this);
            onStatus();
        });

        toggle(R.id.landscape, "landscape", prefs.landscape());
        toggle(R.id.dim, "dim", prefs.dim());
        toggle(R.id.sound, "sound", prefs.sound() && Build.VERSION.SDK_INT >= 29);
        TextView note = findViewById(R.id.sound_note);
        if (Build.VERSION.SDK_INT >= 29) {
            note.setText("Bəzi tətbiqlər (məsələn, zənglər və qorunan musiqi) səsin götürülməsinə icazə vermir. "
                    + "Onlar üçün telefonu monitora Bluetooth ilə də qoşun.");
        } else {
            findViewById(R.id.sound).setEnabled(false);
            note.setText("Səsi ötürmək üçün Android 10 lazımdır. Bu telefonda səs üçün Bluetooth və ya AUX istifadə edin.");
        }
        int[] ids = {R.id.q0, R.id.q1, R.id.q2};
        RadioGroup q = findViewById(R.id.quality);
        q.check(ids[prefs.quality()]);
        q.setOnCheckedChangeListener((g, id) -> prefs.quality(id == R.id.q0 ? 0 : id == R.id.q2 ? 2 : 1));

        usbReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) {
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) startUsb();
            }
        };
        IntentFilter f = new IntentFilter(ACTION_USB);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(usbReceiver, f);
        if (state == null) onUsbIntent(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        onUsbIntent(intent);
    }

    private void onUsbIntent(Intent i) {
        if (UsbManager.ACTION_USB_ACCESSORY_ATTACHED.equals(i.getAction()) && !LinkService.isRunning()) startUsb();
    }

    @Override protected void onResume() {
        super.onResume();
        Status.listen(this);
        onStatus();
        Helper.refresh(this);
        LinkService.updateWaiting(this);
    }

    @Override protected void onPause() {
        Status.listen(null);
        super.onPause();
    }

    @Override protected void onStop() {
        if (searchDialog != null) searchDialog.dismiss();
        super.onStop();
    }

    @Override protected void onDestroy() {
        unregisterReceiver(usbReceiver);
        if (codeDialog != null) codeDialog.dismiss();
        super.onDestroy();
    }

    private void click(int id, Runnable r) { findViewById(id).setOnClickListener(v -> r.run()); }

    private void toggle(int id, String key, boolean value) {
        Switch s = findViewById(id);
        s.setChecked(value);
        s.setOnCheckedChangeListener((v, on) -> {
            prefs.set(key, on);
            onStatus();
        });
    }

    private void open(Intent i) {
        try { startActivity(i); }
        catch (ActivityNotFoundException | SecurityException e) { toast("Bu telefonda həmin ayar səhifəsi açılmadı"); }
    }

    private void toast(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    // ---------------------------------------------------------------- status

    @Override public void onStatus() {
        boolean idle = Status.state == Status.IDLE || Status.state == Status.WAITING;
        ((TextView) findViewById(R.id.title)).setText(Status.title);
        TextView detail = findViewById(R.id.detail);
        detail.setText(Status.detail);
        detail.setVisibility(Status.detail == null || Status.detail.isEmpty() ? View.GONE : View.VISIBLE);
        findViewById(R.id.stop).setVisibility(idle ? View.GONE : View.VISIBLE);
        findViewById(R.id.modes).setVisibility(idle ? View.VISIBLE : View.GONE);

        ((TextView) findViewById(R.id.own_note)).setText(!Helper.possible()
                ? "Bunun üçün Android 10 lazımdır. Bu telefonda monitor telefonun öz ekranını göstərir."
                : Helper.alive
                ? "Hazırdır. Tətbiqlər monitorda açılır, telefonun ekranı sərbəst qalır."
                : "Hazır deyil, ona görə monitor telefonun öz ekranını göstərəcək. Hazırlamaq üçün «Necə açılır?» düyməsinə toxunun.");

        ((Switch) findViewById(R.id.standby)).setChecked(prefs.standby());
        ((TextView) findViewById(R.id.standby_note)).setText(Helper.possible()
                ? "Telefon arxa fonda gözləyir. Monitorun brauzerində telefonun ünvanını açıb «Başlat»a toxunursunuz, "
                + "kod yalnız ilk dəfə istənir. Bunun üçün aşağıdakı «Ayrı ekran» hazır olmalıdır."
                : "Bunun üçün Android 10 lazımdır.");
        int known = prefs.browsers().size();
        TextView forget = findViewById(R.id.forget);
        forget.setText("Tanınan monitorları unut (" + known + ")");
        forget.setVisibility(known == 0 ? View.GONE : View.VISIBLE);

        boolean control = ControlService.enabled();
        boolean needless = Helper.alive && prefs.own() && !control;
        ((TextView) findViewById(R.id.control_note)).setText(needless
                ? "Ayrı ekranda bu icazə lazım deyil, toxunuş onsuz da işləyir."
                : control
                ? "Açıqdır. Monitordakı toxunuşlar telefonda işləyir."
                : "Əlçatanlıq ayarlarında «MonitorLink – monitordan idarə» xidmətini açın. Telefonun üfüqi çevrilməsi və "
                + "tətbiqlərin monitordan açılması da buna bağlıdır."
                + (Build.VERSION.SDK_INT >= 33 ? "\n\nAndroid «məhdud ayar» yazıb icazə vermirsə: tətbiq məlumatını açın, "
                + "yuxarıdakı ⋮ menyusundan «Məhdud ayarlara icazə ver» seçin və yenidən yoxlayın." : ""));
        findViewById(R.id.control).setVisibility(control || needless ? View.GONE : View.VISIBLE);
        findViewById(R.id.app_info).setVisibility(control || needless || Build.VERSION.SDK_INT < 33 ? View.GONE : View.VISIBLE);

        if (Status.codePeer != null && codeDialog == null) askCode(Status.codePeer);
        if (Status.codePeer == null && codeDialog != null) {
            codeDialog.dismiss();
            codeDialog = null;
        }
    }

    private void ownHelp() {
        new AlertDialog.Builder(this)
                .setTitle("Ayrı ekranı hazırlamaq")
                .setMessage("1. Telefonun ayarlarında «Telefon haqqında» bölməsini açın və «Yığma nömrəsi»nə 7 dəfə toxunun.\n"
                        + "2. «Tərtibatçı seçimləri»ndə «USB sazlama»nı yandırın. Xiaomi, Redmi və POCO-da «USB sazlama (Təhlükəsizlik ayarları)» bəndini də yandırıb telefonu söndürüb yandırın.\n"
                        + "3. Android monitorda «MonitorLink Ekran» açıq ikən telefonu ona data kabeli ilə taxın.\n"
                        + "4. Telefonda çıxan «USB sazlamaya icazə verilsin?» sualında «Həmişə icazə ver» seçib təsdiqləyin.\n\n"
                        + "Kabelsiz işlətmək üçün əvvəlcə monitorda «Kabelsiz işlətmə»ni yandırın, yoxsa kabel çıxanda ayrı ekran dayanır. "
                        + "Telefon söndürülüb yandırılandan sonra kabeli bir dəfə yenidən taxmaq lazımdır.\n\n"
                        + "USB sazlama açıq ikən tanımadığınız cihazdan gələn belə sualı təsdiqləməyin.")
                .setPositiveButton("Ayarları aç", (d, w) -> open(new Intent(
                        Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1
                                ? Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS : Settings.ACTION_DEVICE_INFO_SETTINGS)))
                .setNegativeButton("Bağla", null)
                .show();
    }

    private void askCode(String peer) {
        final EditText e = field(InputType.TYPE_CLASS_NUMBER);
        e.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6)});
        codeDialog = new AlertDialog.Builder(this)
                .setTitle("Monitordakı kod")
                .setMessage(peer + " ekranında görünən 6 rəqəmi yazın. Bu, yalnız birinci dəfə lazımdır.")
                .setView(e)
                .setCancelable(false)
                .setPositiveButton("Qoşul", (d, w) -> Status.codes.add(e.getText().toString().trim()))
                .setNegativeButton("Ləğv et", (d, w) -> Status.codes.add(""))
                .show();
    }

    private EditText field(int type) {
        EditText e = new EditText(this);
        e.setInputType(type);
        e.setGravity(Gravity.CENTER);
        e.setTextSize(24);
        return e;
    }

    // ---------------------------------------------------------------- choosing a monitor

    private void searchWifi() {
        final List<Target> found = new ArrayList<>();
        final ArrayAdapter<String> names = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        try {
            search = new BeaconListener(this, (b, ip) -> runOnUiThread(() -> {
                for (int i = 0; i < found.size(); i++) {
                    if (found.get(i).id.equals(b.id)) {
                        found.set(i, new Target(Pipe.WIFI, ip, b.id, b.name));
                        return;
                    }
                }
                found.add(new Target(Pipe.WIFI, ip, b.id, b.name));
                names.add(b.name + "\n" + ip);
            }));
        } catch (IOException e) {
            search = null;
        }
        searchDialog = new AlertDialog.Builder(this)
                .setTitle("Monitor axtarılır…")
                .setAdapter(names, (d, i) -> begin(found.get(i)))
                .setPositiveButton("IP yaz", (d, w) -> typeAddress())
                .setNeutralButton("Necə?", (d, w) -> wifiHelp())
                .setNegativeButton("Bağla", null)
                .create();
        searchDialog.setOnDismissListener(d -> {
            if (search != null) search.close();
            search = null;
            searchDialog = null;
        });
        searchDialog.show();
    }

    private void wifiHelp() {
        new AlertDialog.Builder(this)
                .setTitle("Wi-Fi ilə qoşulma")
                .setMessage("1. Telefonda hotspotu (mobil nöqtəni) açın.\n"
                        + "2. Monitorun Wi-Fi ayarlarında telefonun şəbəkəsinə qoşulun.\n"
                        + "3. Monitorda «MonitorLink Ekran» tətbiqini açın.\n\n"
                        + "Telefon və monitor eyni Wi-Fi-a qoşulsa da olar.")
                .setPositiveButton("Axtar", (d, w) -> searchWifi())
                .show();
    }

    private void typeAddress() {
        final EditText e = field(InputType.TYPE_CLASS_PHONE);
        new AlertDialog.Builder(this)
                .setTitle("Monitorun IP ünvanı")
                .setMessage("Ünvan monitorda, MonitorLink Ekran səhifəsində yazılıb.")
                .setView(e)
                .setPositiveButton("Qoşul", (d, w) -> {
                    String ip = e.getText().toString().trim();
                    if (ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) begin(new Target(Pipe.WIFI, ip, null, ip));
                    else toast("IP ünvanı düzgün deyil. Nümunə: 192.168.43.25");
                })
                .setNegativeButton("Ləğv et", null)
                .show();
    }

    private void chooseBluetooth() {
        BluetoothAdapter a = Connector.bluetooth(this);
        if (a == null) {
            toast("Bu telefonda Bluetooth yoxdur");
            return;
        }
        final List<Target> list = new ArrayList<>();
        final ArrayAdapter<String> names = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        try {
            if (!a.isEnabled()) {
                open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
                toast("Bluetooth-u açın və monitoru cütləşdirin");
                return;
            }
            for (BluetoothDevice d : a.getBondedDevices()) {
                String name = d.getName() == null ? d.getAddress() : d.getName();
                list.add(new Target(Pipe.BLUETOOTH, d.getAddress(), null, name));
                names.add(name);
            }
        } catch (SecurityException e) {
            toast("Bluetooth icazəsi verilməyib");
            return;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(list.isEmpty() ? "Cütləşdirilmiş cihaz yoxdur" : "Monitoru seçin")
                .setPositiveButton("Yeni cihaz cütləşdir", (d, w) -> open(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS)))
                .setNegativeButton("Bağla", null);
        if (!list.isEmpty()) b.setAdapter(names, (d, i) -> begin(list.get(i)));
        b.show();
    }

    private void startUsb() {
        UsbAccessory a = Connector.accessory(this);
        if (a == null) {
            new AlertDialog.Builder(this)
                    .setTitle("USB kabel ilə qoşulma")
                    .setMessage("1. Monitorda «MonitorLink Ekran» tətbiqini açın.\n"
                            + "2. Telefonu data ötürən kabel ilə monitorun USB girişinə taxın.\n"
                            + "3. Monitorda USB icazəsini təsdiqləyin. Telefon özü bu tətbiqi təklif edəcək.")
                    .setPositiveButton("Oldu", null)
                    .show();
            return;
        }
        UsbManager m = getSystemService(UsbManager.class);
        if (!m.hasPermission(a)) {
            int flags = Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0;
            m.requestPermission(a, PendingIntent.getBroadcast(this, 0, new Intent(ACTION_USB).setPackage(getPackageName()), flags));
            return;
        }
        begin(new Target(Pipe.USB, Proto.AOA_MODEL, null, "USB monitor"));
    }

    /** Miracast is built into Android; its settings page has a different name on some phones. */
    private void openCast() {
        String[] actions = {"android.settings.CAST_SETTINGS", "android.settings.WIFI_DISPLAY_SETTINGS",
                "com.samsung.wfd.LAUNCH_WFD_PICKER_DLG"};
        for (String s : actions) {
            try {
                startActivity(new Intent(s));
                return;
            } catch (ActivityNotFoundException | SecurityException ignored) { }
        }
        toast("Bu telefonda simsiz ekran ötürməsi tapılmadı");
    }

    // ---------------------------------------------------------------- permissions and start

    private String[] bluetoothPermissions() {
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 31) p.add(Manifest.permission.BLUETOOTH_CONNECT);
        // Needed to open the temporary Wi-Fi network for the monitor.
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.NEARBY_WIFI_DEVICES);
        else if (Build.VERSION.SDK_INT >= 26) {
            p.add(Manifest.permission.ACCESS_FINE_LOCATION);
            p.add(Manifest.permission.ACCESS_COARSE_LOCATION);
        }
        return p.toArray(new String[0]);
    }

    /** Asks for what is missing and continues either way; each feature copes with a refusal. */
    private void withPermissions(Runnable then, String... wanted) {
        List<String> missing = new ArrayList<>();
        for (String p : wanted) if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) missing.add(p);
        if (missing.isEmpty()) {
            then.run();
            return;
        }
        afterPermissions = then;
        requestPermissions(missing.toArray(new String[0]), REQUEST_PERMISSIONS);
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] results) {
        Runnable r = afterPermissions;
        afterPermissions = null;
        if (request == REQUEST_PERMISSIONS && r != null) r.run();
    }

    private void begin(Target t) {
        if (LinkService.isRunning()) return;
        if (!prefs.own() || !Helper.possible()) {
            mirror(t);
            return;
        }
        // With debugging on, the monitor is starting the helper over the same cable right now.
        boolean coming = t.kind == Pipe.USB && Settings.Global.getInt(getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1;
        final AtomicBoolean decided = new AtomicBoolean();
        final AlertDialog wait = !coming ? null : new AlertDialog.Builder(this)
                .setTitle("Ayrı ekran hazırlanır…")
                .setMessage("«USB sazlamaya icazə verilsin?» sualı çıxsa, təsdiqləyin.")
                .setCancelable(false)
                .setNegativeButton("Gözləmə, telefonun ekranını göstər", (d, w) -> { if (decided.compareAndSet(false, true)) mirror(t); })
                .show();
        final long until = SystemClock.elapsedRealtime() + (coming ? 45000 : 0);
        new Thread(() -> {
            boolean ready = Helper.running(this);
            while (!ready && !decided.get() && SystemClock.elapsedRealtime() < until) {
                SystemClock.sleep(700);
                ready = Helper.running(this);
            }
            final boolean own = ready;
            runOnUiThread(() -> {
                if (!decided.compareAndSet(false, true) || isDestroyed()) return;
                if (wait != null) wait.dismiss();
                if (own) ownScreen(t); else mirror(t);
            });
        }, "ml-helper-wait").start();
    }

    /** The monitor gets its own display: nothing of the phone's screen is captured, so no consent is needed. */
    private void ownScreen(Target t) {
        String[] p = Build.VERSION.SDK_INT >= 33 ? new String[] {Manifest.permission.POST_NOTIFICATIONS} : new String[0];
        withPermissions(() -> launch(service(t).putExtra(LinkService.EXTRA_OWN, true)), p);
    }

    /** The monitor shows a copy of the phone's screen. */
    private void mirror(Target t) {
        if (LinkService.isRunning()) return;
        List<String> p = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) p.add(Manifest.permission.POST_NOTIFICATIONS);
        if (Build.VERSION.SDK_INT >= 29 && prefs.sound() && t.kind != LinkService.BROWSER) p.add(Manifest.permission.RECORD_AUDIO);
        withPermissions(() -> {
            pending = t;
            MediaProjectionManager m = getSystemService(MediaProjectionManager.class);
            // Android 14 would otherwise offer to share a single application.
            startActivityForResult(Build.VERSION.SDK_INT >= 34
                    ? m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                    : m.createScreenCaptureIntent(), REQUEST_CAPTURE);
        }, p.toArray(new String[0]));
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        if (request != REQUEST_CAPTURE) return;
        Target t = pending;
        pending = null;
        if (result != RESULT_OK || data == null || t == null) {
            toast("Ekranı ötürmək üçün icazə lazımdır");
            return;
        }
        launch(service(t).putExtra(LinkService.EXTRA_CODE, result).putExtra(LinkService.EXTRA_DATA, data));
    }

    private Intent service(Target t) {
        return new Intent(this, LinkService.class)
                .putExtra(LinkService.EXTRA_KIND, t.kind)
                .putExtra(LinkService.EXTRA_ADDRESS, t.address)
                .putExtra(LinkService.EXTRA_ID, t.id)
                .putExtra(LinkService.EXTRA_NAME, t.name);
    }

    private void launch(Intent i) {
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
    }
}
