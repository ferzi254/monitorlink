package az.monitorlink.phone;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    private final SharedPreferences p;

    Prefs(Context c) { p = c.getSharedPreferences("settings", Context.MODE_PRIVATE); }

    /** Applications open on a display of the monitor's own when the helper is running. */
    boolean own() { return p.getBoolean("own", true); }
    boolean landscape() { return p.getBoolean("landscape", true); }
    boolean dim() { return p.getBoolean("dim", false); }
    boolean sound() { return p.getBoolean("sound", true); }
    /** 0 low, 1 medium, 2 high. */
    int quality() { return p.getInt("quality", 1); }

    void set(String key, boolean v) { p.edit().putBoolean(key, v).apply(); }
    void quality(int v) { p.edit().putInt("quality", v).apply(); }

    /** Largest picture sent for the chosen quality, long side first. */
    int[] box() {
        switch (quality()) {
            case 0: return new int[] {800, 480};
            case 2: return new int[] {1920, 1080};
            default: return new int[] {1280, 720};
        }
    }
}
