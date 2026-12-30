package net.lipkau.binnacle.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Pattern;

/** What the owner answered. An answer stays in the report for good, so each one says when it was given and with which version. */
final class Answers {
    static final String FILE = "answers.txt";

    /** What the answer's version and time are kept under; the question's key follows. */
    private static final String VERSION = "answer_version_";
    private static final String TIME = "answer_time_";
    /** A line as Car Probe 2.8 and earlier wrote it. */
    private static final Pattern OLD = Pattern.compile("(?m)^(?!\\d{4}-\\d\\d-\\d\\d |Car Probe )(?=\\S)");

    private Answers() {}

    static void write(Context c, String key, String answer) {
        long now = System.currentTimeMillis();
        String version = version(c);
        Prefs.get(c).edit().putString(VERSION + key, version).putLong(TIME + key, now).apply();
        Report.append(FILE, format("yyyy-MM-dd HH:mm:ss", now) + " Car Probe " + version + ": " + key + " = " + answer);
    }

    /** Marks the answers that have no date. */
    static String markOld(String file) {
        return OLD.matcher(file).replaceAll("Car Probe 2.8 or earlier, date unknown: ");
    }

    /** What to say about an answer that another version asked for, or null if this one did. */
    static String earlier(Context c, String key) {
        SharedPreferences prefs = Prefs.get(c);
        String version = prefs.getString(VERSION + key, null);
        if (version == null) return "Answered with Car Probe 2.8 or earlier.";
        return version.equals(version(c)) ? null
                : "Answered on " + format("d MMM HH:mm", prefs.getLong(TIME + key, 0)) + " with Car Probe " + version + ".";
    }

    private static String format(String pattern, long at) {
        return new SimpleDateFormat(pattern, Locale.ENGLISH).format(new Date(at));
    }

    private static String version(Context c) {
        try {
            PackageInfo info = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }
}
