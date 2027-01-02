package net.lipkau.binnacle.probe;

import android.app.Application;
import android.content.Context;
import android.util.Log;

import net.lipkau.binnacle.shared.Crash;

public final class ProbeApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Report.init(this);
        Report.setDriving(Prefs.get(this).getBoolean(Prefs.DRIVE_OPEN, false));
        handleCrashes(this);
        Crashes.collect(this);
    }

    static void handleCrashes(Context c) {
        Crash crash = new Crash(c);
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                if (Crashes.on(c)) {
                    crash.keep(thread, error);
                    Uploader.planAfterCrash(c);
                }
                Report.append("errors.txt", "CRASH on " + thread.getName() + "\n" + Log.getStackTraceString(error));
                Report.flush();
            } catch (Throwable t) {
                // Out of memory, for example. Android still has to hear about the first crash.
            } finally {
                if (previous != null) previous.uncaughtException(thread, error);
            }
        });
    }
}
