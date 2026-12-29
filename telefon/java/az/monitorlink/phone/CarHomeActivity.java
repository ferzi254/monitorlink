package az.monitorlink.phone;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextClock;
import android.widget.TextView;

/**
 * What the monitor's own display shows while no application is open on it. Only the helper opens it
 * (the manifest asks for a permission that adb shell has); the phone's screen never shows it.
 */
public final class CarHomeActivity extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        TextClock clock = new TextClock(this);
        clock.setFormat12Hour("HH:mm");
        clock.setFormat24Hour("HH:mm");
        clock.setTextSize(88);
        clock.setTextColor(getColor(R.color.text));
        clock.setGravity(Gravity.CENTER);
        TextView hint = new TextView(this);
        hint.setText("Tətbiq açmaq üçün «Menyu» düyməsinə toxunun");
        hint.setTextSize(18);
        hint.setTextColor(getColor(R.color.soft));
        hint.setGravity(Gravity.CENTER);
        box.addView(clock);
        box.addView(hint);
        setContentView(box);
    }

    /** Leaving it would empty the display. */
    @Override public void onBackPressed() { }
}
