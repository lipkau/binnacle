package net.lipkau.binnacle.probe;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Notices when a recording was cut off. The unit ends Car Probe whenever it goes to sleep, and a power cut does it too.
 * The timeline then says which time is missing and why, and the app shows the time if it is long.
 */
final class Interruption {
    static final long BEAT_MS = 30_000;
    /** A shorter one is only the restart itself, and nothing the owner has to know. */
    private static final long SHOWN_FROM_MS = 60_000;

    private Interruption() {}

    /** Notes that the recording is running now. */
    static void beat(Context c) {
        // The recorder still runs for a moment after the owner stopped it.
        if (Prefs.get(c).getBoolean(Prefs.RECORDING, false)) Prefs.get(c).edit().putLong(Prefs.RECORDED_UNTIL, System.currentTimeMillis()).apply();
    }

    /** The owner ended the recording, so what comes next isn't missing. */
    static void forget(Context c) {
        Prefs.get(c).edit().remove(Prefs.RECORDED_UNTIL).remove(Prefs.NOT_RECORDED).apply();
    }

    /** Called when a recording starts. Tells what is missing if the one before was cut off. */
    static void check(Context c) {
        SharedPreferences prefs = Prefs.get(c);
        long until = prefs.getLong(Prefs.RECORDED_UNTIL, 0);
        long now = System.currentTimeMillis();
        beat(c);
        if (until == 0) return;
        List<ApplicationExitInfo> exits = exits(c, until);
        for (ApplicationExitInfo e : exits) {
            Report.eventAt(e.getTimestamp(), "REC", "Android ended Car Probe: reason " + e.getReason() + " importance " + e.getImportance()
                    + " " + Redact.text(e.getDescription()));
        }
        // While the unit was off there was nothing to record.
        long from = Math.max(until, now - SystemClock.elapsedRealtime());
        if (!exits.isEmpty()) from = Math.max(from, exits.get(0).getTimestamp());
        long missing = Math.max(0, now - from);
        Report.event("REC", "the recording was cut off: " + missing / 1000 + " s are missing before this");
        if (missing < SHOWN_FROM_MS) return;
        prefs.edit().putString(Prefs.NOT_RECORDED, format("d MMM HH:mm", from) + " to " + format("HH:mm", now)).apply();
    }

    private static String format(String pattern, long at) {
        return new SimpleDateFormat(pattern, Locale.ENGLISH).format(new Date(at));
    }

    /** How the app's process ended since then, oldest first. */
    private static List<ApplicationExitInfo> exits(Context c, long since) {
        List<ApplicationExitInfo> found = new ArrayList<>();
        if (Build.VERSION.SDK_INT < 30) return found;
        try {
            for (ApplicationExitInfo e : c.getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 0)) {
                if (e.getTimestamp() >= since) found.add(0, e);
            }
        } catch (RuntimeException e) {
            Report.error("exit reasons", e);
        }
        return found;
    }
}
