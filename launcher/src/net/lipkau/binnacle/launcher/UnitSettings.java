package net.lipkau.binnacle.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;

import java.util.Collections;
import java.util.List;

/**
 * The speed and the radio, which the Dynavin keeps in Android's settings, where any app can read them. Android announces
 * each change. On another unit the settings are missing and nothing is known.
 */
final class UnitSettings {
    static final int UNKNOWN = -1;
    static final String SPEED = "DSetting_Can_speedValue";
    static final String PLAYING = "DSetting_Menu_mediaData";
    static final String FM_FAVOURITES = "DSetting_Radio_fm_preList";
    static final String DAB_FAVOURITES = "Dnv_Radio_dab_preList_2";

    /** Above this it is no speed. The unit writes 65535 while it knows none. */
    private static final int FASTEST = 300;
    /**
     * Android doesn't announce a value that is written again unchanged, so a steady speed looks like a car that stopped
     * sending it. On a recorded drive the longest pause while moving was 7.4 seconds. At a longer stop the 0 goes away too.
     */
    static final long SPEED_EXPIRES_MS = 15_000;

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable forgetSpeed = this::forgetSpeed;
    /** km/h, or UNKNOWN. */
    int speed = UNKNOWN;
    /** Whether the unit has said what it plays since it woke or Binnacle started. */
    private boolean playingAnnounced;
    Runnable onSpeed = () -> { };
    Runnable onRadio = () -> { };

    UnitSettings(Context context) {
        this.context = context;
    }

    void start() {
        observe(this::readSpeed, SPEED);
        observe(() -> {
            playingAnnounced = true;
            onRadio.run();
        }, PLAYING);
        observe(() -> onRadio.run(), FM_FAVOURITES, DAB_FAVOURITES);
        // What was before the unit slept says nothing about now.
        context.registerReceiver(new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                playingAnnounced = false;
                forgetSpeed();
                onRadio.run();
            }
        }, new IntentFilter(Intent.ACTION_SCREEN_OFF));
    }

    /**
     * What the unit says it plays, or null when it doesn't say. A text from before the unit slept or Binnacle started counts
     * only while the radio has a media session: it had one on the unit whenever it played, and none during a call.
     */
    Tuner tuner(boolean radioHasSession) {
        return playingAnnounced || radioHasSession ? Tuner.parse(get(PLAYING)) : null;
    }

    /** The unit keeps one list for each band. The one for AM has never been seen filled, so it isn't read. */
    List<String> favourites(Tuner.Band band) {
        if (band != Tuner.Band.FM && band != Tuner.Band.DAB) return Collections.emptyList();
        return Tuner.favourites(band, get(band == Tuner.Band.FM ? FM_FAVOURITES : DAB_FAVOURITES));
    }

    /** Only after an announcement: a value that was there before can be from the last drive. */
    private void readSpeed() {
        int now = UNKNOWN;
        try {
            now = Integer.parseInt(String.valueOf(get(SPEED)));
        } catch (NumberFormatException e) {
            // Not a speed.
        }
        handler.removeCallbacks(forgetSpeed);
        speed = now < 0 || now > FASTEST ? UNKNOWN : now;
        if (speed != UNKNOWN) handler.postDelayed(forgetSpeed, SPEED_EXPIRES_MS);
        onSpeed.run();
    }

    private void forgetSpeed() {
        handler.removeCallbacks(forgetSpeed);
        speed = UNKNOWN;
        onSpeed.run();
    }

    private void observe(Runnable changed, String... keys) {
        ContentObserver observer = new ContentObserver(handler) {
            @Override public void onChange(boolean self) { changed.run(); }
        };
        for (String key : keys) {
            context.getContentResolver().registerContentObserver(Settings.System.getUriFor(key), false, observer);
        }
    }

    private String get(String key) {
        return Settings.System.getString(context.getContentResolver(), key);
    }
}
