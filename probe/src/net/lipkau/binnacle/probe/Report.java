package net.lipkau.binnacle.probe;

import android.content.Context;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Append-only report files. All writes go through one background thread, in order. */
final class Report {
    private static final long MAX_TIMELINE_BYTES = 16L * 1024 * 1024;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final AtomicInteger EVENTS = new AtomicInteger();
    private static final AtomicInteger DROPPED = new AtomicInteger();
    private static final AtomicInteger WRITE_FAILURES = new AtomicInteger();
    /** Operator marks and test results are few and are kept even after the timeline is full. */
    private static final Set<String> KEEP = new java.util.HashSet<>(java.util.Arrays.asList("MARK", "ANSWER", "TEST", "CALL", "BUTTON", "WAKE", "BOOT", "REC", "DRIVE"));
    /** The only categories kept during a drive. None of them can carry text from navigation or other apps. */
    private static final Set<String> WHILE_DRIVING = new java.util.HashSet<>(java.util.Arrays.asList("DRIVE", "REC", "BOOT", "APP", "MARK", "ANSWER", "CAMERA"));
    private static volatile boolean driving;
    private static final Set<String> ERRORS = ConcurrentHashMap.newKeySet();
    private static final SimpleDateFormat TIME = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT);
    private static volatile File dir;

    private Report() {}

    static void init(Context context) {
        dir = new File(context.getFilesDir(), "report");
        dir.mkdirs();
    }

    static File dir() {
        return dir;
    }

    static int eventCount() {
        return EVENTS.get();
    }

    static int droppedCount() {
        return DROPPED.get();
    }

    static int writeFailures() {
        return WRITE_FAILURES.get();
    }

    static void event(String category, String message) {
        eventAt(System.currentTimeMillis(), category, message);
    }

    static void setDriving(boolean on) {
        driving = on;
    }

    static boolean driving() {
        return driving;
    }

    static void eventAt(long wallMillis, String category, String message) {
        if (driving && !WHILE_DRIVING.contains(category)) return;
        long uptime = SystemClock.elapsedRealtime() / 1000;
        EVENTS.incrementAndGet();
        IO.execute(() -> {
            File file = new File(dir, "timeline.log");
            if (file.length() > MAX_TIMELINE_BYTES && !KEEP.contains(category)) {
                DROPPED.incrementAndGet();
                return;
            }
            String line = TIME.format(new Date(wallMillis)) + " up=" + uptime + "s [" + category + "] " + message + "\n";
            writeFile(file, line.getBytes(StandardCharsets.UTF_8), true);
        });
    }

    /** Records each distinct failure once, because polling can hit the same one every few seconds. */
    static void error(String where, Throwable t) {
        if (!ERRORS.add(where + t)) return;
        append("errors.txt", new Date() + " " + where + ": " + t);
    }

    static void write(String name, String content) {
        writeBytes(name, content.getBytes(StandardCharsets.UTF_8));
    }

    static void writeBytes(String name, byte[] content) {
        IO.execute(() -> writeFile(new File(dir, name), content, false));
    }

    static void append(String name, String line) {
        byte[] bytes = (line + "\n").getBytes(StandardCharsets.UTF_8);
        IO.execute(() -> writeFile(new File(dir, name), bytes, true));
    }

    /**
     * Runs work on the writer thread, so no report file changes while it runs; events wait in the queue meanwhile.
     * The work must not wait for the writer itself, for example through flush().
     */
    static <T> T exclusive(java.util.concurrent.Callable<T> work) throws Exception {
        try {
            return IO.submit(work).get();
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            throw e;
        }
    }

    /** Waits until everything queued so far is on disk. Returns false if that took too long. */
    static boolean flush() {
        try {
            IO.submit(() -> { }).get(30, TimeUnit.SECONDS);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static void writeFile(File file, byte[] bytes, boolean append) {
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            try (FileOutputStream out = new FileOutputStream(file, append)) {
                out.write(bytes);
            }
        } catch (IOException e) {
            // Counted and shown on the save screen, since the report itself may be what cannot be written.
            WRITE_FAILURES.incrementAndGet();
        }
    }
}
