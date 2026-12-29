package net.lipkau.binnacle.probe;

import android.content.Context;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Records when the unit changes one of its own settings. Dynavin keeps the station, the speed and the button setup in
 * Android's settings, where any app can read them.
 */
final class SettingsWatch {
    static final String CATEGORY = "SETTING";
    static final String FM_STATION = "DSetting_Menu_radio_title";
    static final String DAB_STATION = "DSetting_Menu_dab_title";

    private static final String[] TABLES = {"system", "global", "secure"};
    private static final Pattern VENDOR = Pattern.compile("(?i)^(dsetting|dnv|dynavin|dynaway|zlink|com\\.(dnv|dynavin|zjinnova)\\.)");
    /** What the unit stores about phones and calls can name a contact. */
    private static final Pattern PHONE = Pattern.compile("(?i)phone|call");
    private static final Pattern PLAIN = Pattern.compile("true|false|-?\\d{1,6}");
    private static final int MAX_VALUE = 300;
    /** A setting that changes all the time must not fill the timeline. */
    private static final int MAX_CHANGES = 500;
    private static final long POLL_MS = 10_000;
    private static final long SETTLE_MS = 200;

    private final Context context;
    private final Map<String, String> values = new ConcurrentHashMap<>();
    private final Map<String, Integer> changes = new HashMap<>();
    private final Set<String> notified = new HashSet<>();
    private final HandlerThread worker = new HandlerThread("settings");
    private Handler background;
    private ContentObserver observer;
    private boolean started;

    private final Runnable check = this::check;
    /** Also without a notification: whether Android sends one decides how the launcher has to follow the station. */
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            check();
            background.postDelayed(this, POLL_MS);
        }
    };

    SettingsWatch(Context context) {
        this.context = context;
    }

    void start() {
        worker.start();
        background = new Handler(worker.getLooper());
        observer = new ContentObserver(background) {
            @Override public void onChange(boolean self, Uri uri) {
                if (uri != null && uri.getLastPathSegment() != null) notified.add(uri.getLastPathSegment());
                background.removeCallbacks(check);
                background.postDelayed(check, SETTLE_MS);
            }
        };
        background.post(poll);
        for (String table : TABLES) context.getContentResolver().registerContentObserver(uri(table), true, observer);
    }

    void stop() {
        if (observer != null) context.getContentResolver().unregisterContentObserver(observer);
        worker.quit();
    }

    /** The value as the unit stores it, or null. */
    String value(String key) {
        return values.get(key);
    }

    private static Uri uri(String table) {
        return Uri.parse("content://settings/" + table);
    }

    private void check() {
        // The drive recording reads the settings itself, and keeps only their numbers.
        if (Report.driving()) return;
        for (String table : TABLES) {
            try (Cursor c = context.getContentResolver().query(uri(table), new String[] {"name", "value"}, null, null, null)) {
                while (c != null && c.moveToNext()) read(c.getString(0), c.getString(1));
            } catch (Throwable t) {
                Report.error("settings watch: " + table, t);
            }
        }
        notified.clear();
        started = true;
    }

    private void read(String key, String value) {
        if (key == null || !VENDOR.matcher(key).find()) return;
        String now = String.valueOf(value);
        if (now.equals(values.put(key, now)) || !started) return;
        int count = changes.merge(key, 1, Integer::sum);
        if (count > MAX_CHANGES) return;
        Report.event(CATEGORY, key + "=" + shown(key, now) + (notified.contains(key) ? " (notified)" : " (found by polling)")
                + (count == MAX_CHANGES ? " (later changes are left out)" : ""));
    }

    private static String shown(String key, String value) {
        if (PHONE.matcher(key).find() && !PLAIN.matcher(value).matches()) return "<text>";
        String text = Redact.value(key, value);
        return text.length() > MAX_VALUE ? text.substring(0, MAX_VALUE) + "..." : text;
    }
}
