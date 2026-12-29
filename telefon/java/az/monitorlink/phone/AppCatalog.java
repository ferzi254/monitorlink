package az.monitorlink.phone;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import java.io.ByteArrayOutputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** The phone's application menu: everything that has a launcher icon, in alphabetical order. */
final class AppCatalog {
    static final class App {
        final String component, label;
        private final ResolveInfo info;
        App(String component, String label, ResolveInfo info) {
            this.component = component;
            this.label = label;
            this.info = info;
        }
    }

    final List<App> apps = new ArrayList<>();
    private final PackageManager pm;

    AppCatalog(Context c) {
        pm = c.getPackageManager();
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo r : pm.queryIntentActivities(i, 0)) {
            if (r.activityInfo.packageName.equals(c.getPackageName())) continue;
            String component = new ComponentName(r.activityInfo.packageName, r.activityInfo.name).flattenToShortString();
            apps.add(new App(component, String.valueOf(r.loadLabel(pm)), r));
        }
        Collator az = Collator.getInstance(new Locale("az"));
        Collections.sort(apps, (a, b) -> az.compare(a.label, b.label));
    }

    /** PNG icon, or null when the application has none that can be drawn. */
    byte[] icon(int index, int px) {
        if (index < 0 || index >= apps.size()) return null;
        try {
            Drawable d = apps.get(index).info.loadIcon(pm);
            Bitmap b = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
            d.setBounds(0, 0, px, px);
            d.draw(new Canvas(b));
            ByteArrayOutputStream o = new ByteArrayOutputStream(8192);
            b.compress(Bitmap.CompressFormat.PNG, 100, o);
            b.recycle();
            return o.toByteArray();
        } catch (RuntimeException | OutOfMemoryError e) {
            return null;
        }
    }
}
