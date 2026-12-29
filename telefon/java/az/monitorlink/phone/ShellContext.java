package az.monitorlink.phone;

import android.annotation.TargetApi;
import android.content.AttributionSource;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Process;
import android.util.Log;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;

/**
 * A context for a process that was started from the command line and therefore has no application.
 * System services see it as the "com.android.shell" package, which is who the process really is.
 */
@TargetApi(29)
final class ShellContext extends ContextWrapper {
    private static final String PACKAGE = "com.android.shell";

    private ShellContext(Context system) { super(system); }

    /** Requires a prepared main looper. */
    static ShellContext create() throws ReflectiveOperationException {
        Class<?> type = Class.forName("android.app.ActivityThread");
        Constructor<?> k = type.getDeclaredConstructor();
        k.setAccessible(true);
        Object thread = k.newInstance();
        field(type, "sCurrentActivityThread").set(null, thread);
        field(type, "mSystemThread").setBoolean(thread, true);
        if (Build.VERSION.SDK_INT >= 31) {
            optional("configuration", () -> {
                Constructor<?> c = Class.forName("android.app.ConfigurationController")
                        .getDeclaredConstructor(Class.forName("android.app.ActivityThreadInternal"));
                c.setAccessible(true);
                field(type, "mConfigurationController").set(thread, c.newInstance(thread));
            });
        }
        // Some manufacturers' audio and video code asks which application is running.
        optional("application", () -> {
            Class<?> bindType = Class.forName("android.app.ActivityThread$AppBindData");
            Constructor<?> c = bindType.getDeclaredConstructor();
            c.setAccessible(true);
            Object bind = c.newInstance();
            ApplicationInfo info = new ApplicationInfo();
            info.packageName = PACKAGE;
            field(bindType, "appInfo").set(bind, info);
            field(type, "mBoundApplication").set(thread, bind);
        });
        return new ShellContext((Context) type.getDeclaredMethod("getSystemContext").invoke(thread));
    }

    private interface Step { void run() throws ReflectiveOperationException; }

    private static void optional(String what, Step s) {
        try { s.run(); } catch (ReflectiveOperationException | RuntimeException e) { Log.w("MonitorLink", what, e); }
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        Field f = c.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    @Override public String getPackageName() { return PACKAGE; }
    @Override public String getOpPackageName() { return PACKAGE; }
    @Override public Context getApplicationContext() { return this; }

    @TargetApi(31)
    @Override public AttributionSource getAttributionSource() {
        return new AttributionSource.Builder(Process.myUid()).setPackageName(PACKAGE).build();
    }
}
