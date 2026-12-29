package az.monitorlink.car;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/** Keeps the connection (and the phone's sound) alive while another application is on the screen. */
public final class HostService extends Service {
    @Override public IBinder onBind(Intent intent) { return null; }

    @SuppressWarnings("deprecation")
    @Override public void onCreate() {
        super.onCreate();
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new NotificationChannel("host", "Telefon bağlantısı", NotificationManager.IMPORTANCE_LOW));
            b = new Notification.Builder(this, "host");
        } else {
            b = new Notification.Builder(this);
        }
        int flags = Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0;
        startForeground(1, b.setSmallIcon(R.drawable.ic_stat).setContentTitle("MonitorLink Ekran")
                .setContentText("Telefon üçün hazırdır")
                .setContentIntent(PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), flags))
                .build());
        Host.get(this).start();
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) { return START_STICKY; }

    /** Swiping the application away from the recent list ends it completely. */
    @Override public void onTaskRemoved(Intent rootIntent) { stopSelf(); }

    @Override public void onDestroy() {
        Host.get(this).stop();
        super.onDestroy();
    }
}
