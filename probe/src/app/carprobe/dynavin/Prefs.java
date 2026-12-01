package app.carprobe.dynavin;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static final String RADIO_APP = "radio_app";
    static final String PHONE_APP = "phone_app";
    static final String HOME_APP = "home_app";
    static final String WAKE_APP = "wake_app";
    static final String RECORDING = "recording";
    /** Renamed whenever the scan collects more, so an update asks for a new scan. */
    static final String SCAN_DONE = "scan_done_v2";
    /** Set from the start of a drive until the user says the car is parked, including over a restart. */
    static final String DRIVE_OPEN = "drive_open";
    static final String STEP = "step";
    static final String BOOTS = "boots";
    static final String LAST_BOOT = "last_boot";
    static final String STEP_NAME = "step_name";
    static final String LAST_EXPORT = "last_export";

    private Prefs() {}

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("probe", Context.MODE_PRIVATE);
    }
}
