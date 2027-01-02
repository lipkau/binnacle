package net.lipkau.binnacle.launcher;

import android.app.Application;
import android.content.Context;

/** Keeps the phone, media and car state while other apps are in front, because Android announces only changes. */
public final class BinnacleApp extends Application {
    Phones phones;
    Media media;
    UnitSettings unit;
    Updates updates;

    static BinnacleApp of(Context context) {
        return (BinnacleApp) context.getApplicationContext();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        CrashReports.start(this);
        phones = new Phones(this);
        media = new Media(this);
        unit = new UnitSettings(this);
        unit.start();
        updates = new Updates(this);
        connect();
    }

    /** Starts whatever is allowed by now. Safe to call repeatedly. */
    void connect() {
        phones.start();
        media.start();
    }
}
