package net.lipkau.binnacle.launcher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.provider.Settings;
import android.widget.Toast;

/** Android's own settings screens. Dynavin may have removed some of them. */
final class Screens {
    private Screens() {}

    /** The panel over the dashboard, or else the full settings screen. Binnacle never changes the Wi-Fi itself. */
    static void wifi(Activity from) {
        open(from, new Intent(Settings.Panel.ACTION_WIFI), new Intent(Settings.ACTION_WIFI_SETTINGS));
    }

    /** Opens the first of these screens that the unit has, or says that it has none. */
    static void open(Activity from, Intent... screens) {
        for (Intent screen : screens) {
            try {
                from.startActivity(screen);
                return;
            } catch (ActivityNotFoundException | SecurityException e) {
                // Try the next one.
            }
        }
        Toast.makeText(from, R.string.no_settings, Toast.LENGTH_LONG).show();
    }
}
