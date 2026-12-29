package net.lipkau.binnacle.probe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** Lets waiting reports upload, and resumes recording after the unit starts, so the start-up sequence ends up in the timeline. */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        SharedPreferences prefs = Prefs.get(context);
        Report.event("BOOT", String.valueOf(intent.getAction()));
        // Some units send both boot broadcasts. Two signals whose start times are within a minute are one boot.
        long bootedAt = System.currentTimeMillis() - android.os.SystemClock.elapsedRealtime();
        if (Math.abs(prefs.getLong(Prefs.LAST_BOOT, 0) - bootedAt) > 60_000) {
            prefs.edit().putLong(Prefs.LAST_BOOT, bootedAt).putInt(Prefs.BOOTS, prefs.getInt(Prefs.BOOTS, 0) + 1).apply();
        }
        Uploader.schedule(context);
        if (!prefs.getBoolean(Prefs.RECORDING, false)) return;
        try {
            RecorderService.start(context, RecorderService.WHY_BOOT);
        } catch (RuntimeException e) {
            Report.error("start recording after boot", e);
        }
    }
}
