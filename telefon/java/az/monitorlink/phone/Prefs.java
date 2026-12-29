package az.monitorlink.phone;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

final class Prefs {
    private final SharedPreferences p;

    Prefs(Context c) { p = c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    /** Applications open on a display of the monitor's own when the helper is running. */
    boolean own() { return p.getBoolean("own", true); }
    /** The browser of a monitor may begin by itself, without anything being pressed on the phone. */
    boolean standby() { return p.getBoolean("standby", false); }
    boolean landscape() { return p.getBoolean("landscape", true); }
    boolean dim() { return p.getBoolean("dim", false); }
    boolean sound() { return p.getBoolean("sound", true); }
    /** 0 low, 1 medium, 2 high. */
    int quality() { return p.getInt("quality", 1); }

    void set(String key, boolean v) { p.edit().putBoolean(key, v).apply(); }
    void quality(int v) { p.edit().putInt("quality", v).apply(); }

    // Browsers that need no code any more: hashes of their keys, the newest last.
    private static final int MAX_BROWSERS = 6;

    List<String> browsers() {
        String s = p.getString("browsers", "");
        return s.isEmpty() ? new ArrayList<>() : new ArrayList<>(Arrays.asList(s.split(",")));
    }

    synchronized void addBrowser(String hash) {
        List<String> all = browsers();
        all.add(hash);
        while (all.size() > MAX_BROWSERS) all.remove(0);
        p.edit().putString("browsers", TextUtils.join(",", all)).apply();
    }

    void forgetBrowsers() { p.edit().remove("browsers").apply(); }

    /** Largest picture sent for the chosen quality, long side first. */
    int[] box() {
        switch (quality()) {
            case 0: return new int[] {800, 480};
            case 2: return new int[] {1920, 1080};
            default: return new int[] {1280, 720};
        }
    }
}
