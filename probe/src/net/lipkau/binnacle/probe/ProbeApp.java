package net.lipkau.binnacle.probe;

import android.app.Application;
import android.util.Log;

public final class ProbeApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Report.init(this);
        Report.setDriving(Prefs.get(this).getBoolean(Prefs.DRIVE_OPEN, false));
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            Report.append("errors.txt", "CRASH on " + thread.getName() + "\n" + Log.getStackTraceString(error));
            Report.flush();
            if (previous != null) previous.uncaughtException(thread, error);
        });
    }
}
