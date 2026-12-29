package net.lipkau.binnacle.launcher;

import android.app.Application;
import android.content.Context;

/** Keeps the phone and media state while other apps are in front, because Android announces only changes. */
public final class BinnacleApp extends Application {
    Phones phones;
    Media media;
    Updates updates;

    static BinnacleApp of(Context context) {
        return (BinnacleApp) context.getApplicationContext();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        phones = new Phones(this);
        media = new Media(this);
        updates = new Updates(this);
        connect();
    }

    /** Starts whatever is allowed by now. Safe to call repeatedly. */
    void connect() {
        phones.start();
        media.start();
    }
}
