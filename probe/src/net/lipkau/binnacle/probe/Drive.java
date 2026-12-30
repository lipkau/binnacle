package net.lipkau.binnacle.probe;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Records one drive: GPS position and speed next to every number the unit exposes, so the two can be compared
 * afterwards. The owner agreed to recording positions; text from the unit is still left out (see DriveFilter).
 */
final class Drive {
    static final String FOLDER = "drives";
    static final long MAX_MS = 2 * 60 * 60 * 1000L;

    private static final long WRITE_MS = 2000;
    private static final long POLL_MS = 5000;
    private static final long MIN_INTERVAL_MS = 500;
    private static final long DISTANCE_MS = 60_000;
    private static final int MAX_KEYS = 8000;
    private static final int MAX_ACCURACY_M = 30;
    private static final long MAX_UNIT_BYTES = 8L * 1024 * 1024;
    private static final int STOPPED_KMH = 5;
    /** Fixes further apart than this are a gap: the distance in between is unknown, not a straight line. */
    private static final long MAX_GAP_MS = 10_000;
    /** No fix for this long counts as a lost signal. */
    private static final long LOST_MS = 5_000;
    /** Faster than this between two fixes is a jump in the position, not driving. */
    private static final float MAX_MPS = 70;

    private static final class Sample {
        String written;
        String latest;
        long latestAt;
        long writtenAt = -MIN_INTERVAL_MS;
        int changes;
    }

    /** What the screen shows about the current or last drive. Never contains the speed, so nobody watches it. */
    static volatile String status = "";

    private final Context context;
    private final String file;
    private final long startedAt = SystemClock.elapsedRealtime();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<String, Sample> samples = new HashMap<>();
    private final Map<String, Integer> broadcasts = new TreeMap<>();
    private final Map<String, String> polled = new HashMap<>();
    private final StringBuilder buffer = new StringBuilder();
    private final LocationManager locations;
    private final HandlerThread worker = new HandlerThread("drive");
    private Handler background;
    private String gps;
    private boolean useGps;
    /** The newest fix, for the moving check. */
    private Location last;
    /** The last accurate fix that the distance was measured from. */
    private Location anchor;
    private long lastFixAt;
    private long lostSince = -1;
    private int losses;
    private int gaps;
    private int jumps;
    private double meters;
    private long distanceWrittenAt;
    private int fixes;
    private int ignoredKeys;
    private long unitBytes;
    private boolean full;
    private volatile boolean running;

    private final LocationListener listener = new LocationListener() {
        @Override public void onLocationChanged(Location location) { onFix(location); }
        @Override public void onProviderEnabled(String provider) { onProvider(true); }
        @Override public void onProviderDisabled(String provider) { onProvider(false); }
        @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
    };

    private final Runnable write = new Runnable() {
        @Override public void run() {
            checkSignal();
            flush();
            updateStatus();
            if (running) main.postDelayed(this, WRITE_MS);
        }
    };

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            boolean baseline = polled.isEmpty();
            try {
                pollProperties(baseline);
            } catch (Throwable t) {
                Report.error("drive: properties", t);
            }
            pollSettings(baseline);
            if (running) background.postDelayed(this, POLL_MS);
        }
    };

    Drive(Context context) {
        this.context = context;
        this.locations = context.getSystemService(LocationManager.class);
        this.file = FOLDER + "/drive-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date()) + ".tsv";
    }

    static boolean hasGps(Context c) {
        LocationManager m = c.getSystemService(LocationManager.class);
        return m != null && m.getAllProviders().contains(LocationManager.GPS_PROVIDER);
    }

    static boolean gpsOn(Context c) {
        LocationManager m = c.getSystemService(LocationManager.class);
        return m != null && m.isProviderEnabled(LocationManager.GPS_PROVIDER);
    }

    @SuppressLint("MissingPermission")
    void start(String onScreen) {
        running = true;
        useGps = hasGps(context);
        gps = useGps ? "waiting for a signal" : "not available on this unit";
        synchronized (this) {
            buffer.append("# started ").append(new Date()).append("\n# left on screen: ").append(onScreen)
                    .append("\n# gps: ").append(useGps).append("\n# ms_since_start\tsource\tkey\tvalue\n");
        }
        if (useGps) {
            try {
                locations.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, listener, Looper.getMainLooper());
            } catch (RuntimeException e) {
                gps = "failed to start";
                Report.error("drive: gps", e);
            }
        }
        worker.start();
        background = new Handler(worker.getLooper());
        background.post(poll);
        main.postDelayed(write, WRITE_MS);
        updateStatus();
        Report.event("DRIVE", "started " + file);
    }

    void stop(String why) {
        if (!running) return;
        running = false;
        main.removeCallbacks(write);
        try {
            locations.removeUpdates(listener);
        } catch (RuntimeException e) {
            Report.error("drive: gps stop", e);
        }
        background.removeCallbacksAndMessages(null);
        worker.quitSafely();
        last = null;
        anchor = null;
        flush();
        String summary = summary(why);
        Report.append(file, summary);
        Report.event("DRIVE", "ended: " + why);
        status = "Ended (" + why + "). " + describe();
    }

    boolean running() {
        return running;
    }

    /** True if a recent GPS fix says the car is moving. */
    boolean moving() {
        Location l = last;
        return running && l != null && l.hasSpeed() && l.getSpeed() * 3.6 > STOPPED_KMH
                && SystemClock.elapsedRealtimeNanos() - l.getElapsedRealtimeNanos() < 3_000_000_000L;
    }

    /** Takes the numbers out of a vendor broadcast. */
    void broadcast(Intent intent) {
        if (!running) return;
        String action = String.valueOf(intent.getAction());
        synchronized (this) {
            broadcasts.put(action, broadcasts.getOrDefault(action, 0) + 1);
        }
        try {
            extras(action, "", intent.getExtras(), 0);
        } catch (Throwable t) {
            unit(action, "extras", "<unreadable>");
        }
    }

    private void extras(String action, String prefix, Bundle bundle, int depth) {
        if (bundle == null) return;
        for (String key : bundle.keySet()) {
            Object value;
            try {
                value = bundle.get(key);
            } catch (RuntimeException e) {
                value = null;
            }
            boolean hidden = Redact.privateKey(key) || Redact.callerKey(key);
            if (value instanceof Bundle && depth < 2 && !hidden) {
                extras(action, prefix + (key.matches("[A-Za-z0-9_]{1,40}") ? key : "<key>") + ".", (Bundle) value, depth + 1);
            } else {
                DriveFilter.collect(key, value, (k, v) -> unit(action, prefix + k, v));
            }
        }
    }

    private void onFix(Location l) {
        if (!running) return;
        fixes++;
        gps = null;
        long at = l.getElapsedRealtimeNanos() / 1_000_000 - startedAt;
        synchronized (this) {
            if (lostSince >= 0) {
                line(now(), "gps", "signal", "back after " + (now() - lostSince) / 1000 + " s");
                lostSince = -1;
            }
            line(at, "gps", "lat", String.format(Locale.ROOT, "%.7f", l.getLatitude()));
            line(at, "gps", "lon", String.format(Locale.ROOT, "%.7f", l.getLongitude()));
            if (l.hasAltitude()) line(at, "gps", "altitude_m", String.format(Locale.ROOT, "%.1f", l.getAltitude()));
            if (l.hasBearing()) line(at, "gps", "bearing", String.format(Locale.ROOT, "%.1f", l.getBearing()));
            if (l.hasSpeed()) line(at, "gps", "speed_kmh", String.format(Locale.ROOT, "%.1f", l.getSpeed() * 3.6));
            if (l.hasSpeedAccuracy()) line(at, "gps", "speed_accuracy_kmh", String.format(Locale.ROOT, "%.1f", l.getSpeedAccuracyMetersPerSecond() * 3.6));
            if (l.hasAccuracy()) line(at, "gps", "accuracy_m", String.valueOf(Math.round(l.getAccuracy())));
        }
        lastFixAt = now();
        last = l;
        addDistance(l);
        if (now() - distanceWrittenAt >= DISTANCE_MS) {
            distanceWrittenAt = now();
            synchronized (this) {
                line(now(), "gps", "distance_km", kilometers());
            }
        }
    }

    /** Adds the way from the last accurate fix, unless the two are too far apart in time, or this is drift or a jump. */
    private void addDistance(Location l) {
        if (!l.hasAccuracy() || l.getAccuracy() > MAX_ACCURACY_M) return;
        Location from = anchor;
        if (from == null) {
            anchor = l;
            return;
        }
        long gapMs = (l.getElapsedRealtimeNanos() - from.getElapsedRealtimeNanos()) / 1_000_000;
        float d = from.distanceTo(l);
        if (gapMs > MAX_GAP_MS) {
            gaps++;
            anchor = l;
        } else if (gapMs > 0 && d * 1000f / gapMs > MAX_MPS) {
            jumps++;
            anchor = l;
        } else if (d < Math.max(l.getAccuracy(), from.getAccuracy()) || l.hasSpeed() && l.getSpeed() <= 0.5f) {
            // Standing still or crawling, GPS wanders by a few metres. Keep the anchor until the car has really moved.
            if (l.hasSpeed() && l.getSpeed() <= 0.5f) anchor = l;
        } else {
            meters += d;
            anchor = l;
        }
    }

    /** Notes in the recording when the signal is lost, so a gap in the data is not mistaken for standing still. */
    private void checkSignal() {
        if (!useGps || fixes == 0 || lostSince >= 0 || now() - lastFixAt < LOST_MS) return;
        lostSince = lastFixAt;
        losses++;
        gps = "signal lost";
        synchronized (this) {
            line(now(), "gps", "signal", "lost");
        }
    }

    private void onProvider(boolean on) {
        if (!running) return;
        gps = on ? "waiting for a signal" : "turned off";
        synchronized (this) {
            line(now(), "gps", "enabled", String.valueOf(on));
        }
    }

    private void pollProperties(boolean baseline) throws Exception {
        for (String line : Scan.exec(3, "getprop").split("\n")) {
            int split = line.indexOf("]: [");
            if (split < 2 || !line.endsWith("]")) continue;
            String key = line.substring(1, split);
            if (!Scan.sensitiveProperty(key)) changed("property", key, line.substring(split + 4, line.length() - 1), baseline);
        }
    }

    private void pollSettings(boolean baseline) {
        for (String table : new String[] {"system", "global", "secure"}) {
            try (Cursor c = context.getContentResolver().query(Uri.parse("content://settings/" + table),
                    new String[] {"name", "value"}, null, null, null)) {
                while (c != null && c.moveToNext()) changed("setting/" + table, c.getString(0), c.getString(1), baseline);
            } catch (Throwable t) {
                Report.error("drive: settings " + table, t);
            }
        }
    }

    /**
     * Writes each value once at the start and then whenever it changes. Starting values are needed to read the changes,
     * but text at the start says nothing, so only its later changes are noted.
     */
    private void changed(String source, String key, String value, boolean baseline) {
        if (key == null) return;
        String now = String.valueOf(value);
        String before = polled.put(source + "|" + key, now);
        if (!baseline && now.equals(before)) return;
        DriveFilter.collect(key, value, (k, v) -> {
            if (!baseline || !DriveFilter.TEXT.equals(v)) unit(source, k, v);
        });
    }

    /** Records a changed value at most twice a second. A value that changed faster is written by the next flush. */
    private synchronized void unit(String source, String key, String value) {
        String id = source + "\t" + key;
        Sample s = samples.get(id);
        if (s == null) {
            if (samples.size() >= MAX_KEYS) {
                ignoredKeys++;
                return;
            }
            s = new Sample();
            samples.put(id, s);
        }
        s.latest = value;
        s.latestAt = now();
        writeIfDue(id, s, false);
    }

    private void writeIfDue(String id, Sample s, boolean force) {
        if (s.latest.equals(s.written) || !force && s.latestAt - s.writtenAt < MIN_INTERVAL_MS || full) return;
        int before = buffer.length();
        buffer.append(s.latestAt).append('\t').append(id).append('\t').append(s.latest).append('\n');
        unitBytes += buffer.length() - before;
        if (s.written != null) s.changes++;
        s.written = s.latest;
        s.writtenAt = s.latestAt;
        if (unitBytes > MAX_UNIT_BYTES) {
            full = true;
            buffer.append("# limit reached: only GPS is recorded from here\n");
        }
    }

    private void line(long at, String source, String key, String value) {
        buffer.append(at).append('\t').append(source).append('\t').append(key).append('\t').append(value).append('\n');
    }

    private synchronized void flush() {
        for (Map.Entry<String, Sample> e : samples.entrySet()) writeIfDue(e.getKey(), e.getValue(), true);
        if (buffer.length() == 0) return;
        buffer.setLength(buffer.length() - 1); // append() ends the line again
        Report.append(file, buffer.toString());
        buffer.setLength(0);
    }

    private long now() {
        return SystemClock.elapsedRealtime() - startedAt;
    }

    private String kilometers() {
        return String.format(Locale.ROOT, "%.2f", meters / 1000);
    }

    private synchronized int changing() {
        int n = 0;
        for (Sample s : samples.values()) if (s.changes > 0) n++;
        return n;
    }

    private void updateStatus() {
        if (running) status = "Recording. " + describe();
    }

    private String describe() {
        return now() / 60_000 + " min, GPS " + (gps == null ? fixes + " readings" : gps)
                + ", " + changing() + " changing values from the unit.";
    }

    private synchronized String summary(String why) {
        StringBuilder s = new StringBuilder("# ended: ").append(why).append(" after ").append(now() / 1000).append(" s\n# gps readings ")
                .append(fixes).append(", distance_km ").append(kilometers()).append(", signal lost ").append(losses)
                .append(" times, gaps left out ").append(gaps).append(", jumps left out ").append(jumps).append("\n# keys seen ").append(samples.size())
                .append(", changing ").append(changing()).append(", ignored after limit ").append(ignoredKeys)
                .append(", size limit reached ").append(full);
        for (Map.Entry<String, Integer> e : broadcasts.entrySet()) s.append("\n# broadcasts ").append(e.getKey()).append(' ').append(e.getValue());
        return s.toString();
    }
}
