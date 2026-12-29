package az.monitorlink.phone;

import android.accessibilityservice.AccessibilityService;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import az.monitorlink.common.Proto;

/**
 * Carries out what is done on the monitor: touches, the navigation keys and opening applications.
 * It also owns the invisible window that turns the phone to landscape and dims it.
 */
public final class ControlService extends AccessibilityService {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static volatile ControlService live;
    private static volatile Runnable onChange;
    private static boolean wantWindow, wantLandscape, wantDim;

    private TouchInjector injector;
    private Display display;
    private View window;

    static boolean enabled() { return live != null; }

    /** Called whenever the user switches the permission on or off. */
    static void onChange(Runnable r) { onChange = r; }

    /** Coordinates are 0..65535 across the picture. */
    static void touch(final int[] ids, final int[] xs, final int[] ys) {
        MAIN.post(() -> {
            ControlService s = live;
            if (s == null) return;
            int[] size = Screen.size(s.display);
            int[] px = new int[ids.length], py = new int[ids.length];
            for (int i = 0; i < ids.length; i++) {
                px[i] = Math.min(size[0] - 1, (int) (xs[i] * (long) size[0] / 65536));
                py[i] = Math.min(size[1] - 1, (int) (ys[i] * (long) size[1] / 65536));
            }
            s.injector.update(ids, px, py);
        });
    }

    static void key(final int code) {
        MAIN.post(() -> {
            ControlService s = live;
            if (s == null) return;
            switch (code) {
                case Proto.KEY_BACK: s.performGlobalAction(GLOBAL_ACTION_BACK); break;
                case Proto.KEY_HOME: s.performGlobalAction(GLOBAL_ACTION_HOME); break;
                case Proto.KEY_RECENTS: s.performGlobalAction(GLOBAL_ACTION_RECENTS); break;
                case Proto.KEY_NOTIFICATIONS: s.performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS); break;
                default: break;
            }
        });
    }

    /** An enabled accessibility service may open activities while its application is in the background. */
    static void launch(final String component) {
        MAIN.post(() -> {
            ControlService s = live;
            ComponentName c = ComponentName.unflattenFromString(component);
            if (s == null || c == null) return;
            Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(c)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try { s.startActivity(i); } catch (ActivityNotFoundException | SecurityException ignored) { }
        });
    }

    static void overlay(final boolean landscape, final boolean dim) {
        MAIN.post(() -> {
            wantWindow = landscape || dim;
            wantLandscape = landscape;
            wantDim = dim;
            if (live != null) live.applyWindow();
        });
    }

    private void applyWindow() {
        WindowManager wm = getSystemService(WindowManager.class);
        if (window != null) {
            wm.removeViewImmediate(window);
            window = null;
        }
        if (!wantWindow) return;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        if (wantLandscape) p.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
        if (wantDim) p.screenBrightness = 0.01f;
        View v = new View(this);
        try {
            wm.addView(v, p);
            window = v;
        } catch (RuntimeException ignored) { }
    }

    @Override protected void onServiceConnected() {
        display = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        injector = new TouchInjector(this);
        live = this;
        applyWindow();
        changed();
    }

    @Override public boolean onUnbind(Intent intent) {
        if (window != null) {
            getSystemService(WindowManager.class).removeViewImmediate(window);
            window = null;
        }
        live = null;
        changed();
        return super.onUnbind(intent);
    }

    private static void changed() {
        Runnable r = onChange;
        if (r != null) r.run();
        Status.changed();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
}
