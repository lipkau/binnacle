package net.lipkau.binnacle.probe;

import android.content.Context;
import android.content.SharedPreferences;

final class Prefs {
    static final String RADIO_APP = "radio_app";
    static final String PHONE_APP = "phone_app";
    static final String HOME_APP = "home_app";
    static final String RECORDING = "recording";
    /** When the running recording was last alive. Absent once the owner stopped it. */
    static final String RECORDED_UNTIL = "recorded_until";
    /** The last longer time that a recording missed, as shown at the top right. */
    static final String NOT_RECORDED = "not_recorded";
    /** Renamed whenever the scan collects more, so an update asks for a new scan. */
    static final String SCAN_DONE = "scan_done_v2";
    /** Set from the start of a drive until the user says the car is parked, including over a restart. */
    static final String DRIVE_OPEN = "drive_open";
    static final String STEP = "step";
    static final String BOOTS = "boots";
    static final String LAST_BOOT = "last_boot";
    static final String STEP_NAME = "step_name";
    static final String LAST_EXPORT = "last_export";
    /** The report the open file picker is saving, so a newer save can't take its place. */
    static final String SAVE_TARGET = "save_target";
    /** Scan parts that failed last time, empty if none. */
    static final String SCAN_PROBLEMS = "scan_problems";
    /** Why the last saved report is not waiting for upload, as shown in step 13. Absent if it is. */
    static final String QUEUE_PROBLEM = "queue_problem";
    /**
     * This car's credential for the probe server: one that {@link Connection} made, or a device key typed into a
     * version before 2.5. Never in a report. Only {@link DeviceKeyProvider} gives it out, to the launcher.
     */
    static final String DEVICE_KEY = "device_key";
    /** Why the server refused the credential the last time. Absent if it didn't. */
    static final String CONNECTION_PROBLEM = "connection_problem";
    /** Whether small reports are uploaded without asking. On if absent. */
    static final String AUTO_UPLOAD = "auto_upload";
    /** Whether the crash reports of both apps are kept and uploaded. On if absent. */
    static final String CRASH_REPORTS = "crash_reports";
    /** The version that last ran, to notice an update and recheck notification access. */
    static final String SEEN_VERSION = "seen_version";

    private Prefs() {}

    static SharedPreferences get(Context c) {
        return c.getSharedPreferences("probe", Context.MODE_PRIVATE);
    }
}
