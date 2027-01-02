package net.lipkau.binnacle.shared;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Writes down why the app crashed, in a file of its own that Car Probe takes over when the app runs again.
 * docs/adr/0004-crash-reports.md says what is in it and how it gets to the server.
 */
public final class Crash {
    /** The method of Car Probe's provider that takes a crash report from the launcher, and what goes with it. */
    public static final String METHOD = "crash";
    public static final String ID = "id";
    public static final String TEXT = "text";
    /** In the answer: Car Probe dealt with the report, so the launcher can delete its copy. */
    public static final String TAKEN = "taken";

    /** How many wait in the app that crashed. The first ones stay, because a crash can cause the later ones. */
    public static final int MAX_KEPT = 5;
    private static final String SUFFIX = ".txt";
    private static final int MAX_CAUSES = 8;
    /** Enough to get past a recursion's repetitions, and keeps a report at a few kilobytes. */
    private static final int MAX_FRAMES = 60;
    /** What makes two crashes the same one. Further down, the same bug can have different callers. */
    private static final int FRAMES_COMPARED = 10;

    /**
     * All that is kept of an exception's message: names from code, and the numbers of an index that is out of bounds. Any
     * other word could be a contact, a phone, a message or a street, and no pattern tells those from the rest.
     */
    private static final Pattern FROM_CODE = Pattern.compile(
            "(?<![\\w.@/-])(?:javax?|androidx?|dalvik|libcore|com\\.android|net\\.lipkau\\.binnacle)(?:\\.[A-Za-z_$][\\w$]*)+(?:\\(\\))?"
                    + "|(?i)\\b(?:index|length|size|begin|end)\\s?[=:]?\\s?-?\\d{1,6}(?![\\w.])");

    private final File dir;
    private final String app;
    private final String version;

    /** Asks Android for the version now, because a crashing app should do as little as possible. */
    public Crash(Context c) {
        dir = dir(c);
        app = c.getPackageName();
        String v = "unknown";
        try {
            PackageInfo info = c.getPackageManager().getPackageInfo(app, 0);
            v = info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException e) {
            // The report is still worth having.
        }
        version = v;
    }

    /** Called while the app crashes: writes one small file, and never fails. */
    public synchronized void keep(Thread thread, Throwable error) {
        try {
            File file = new File(dir, id(error) + SUFFIX);
            if (file.exists() || files(dir).length >= MAX_KEPT) return;
            dir.mkdirs();
            write(file, text(thread, error, new Date()).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            // Android still has to hear about the crash itself.
        }
    }

    private static File dir(Context c) {
        return new File(c.getFilesDir(), "crash");
    }

    /** What the last runs left. */
    public static File[] kept(Context c) {
        return files(dir(c));
    }

    private static File[] files(File dir) {
        File[] files = dir.listFiles((d, name) -> name.endsWith(SUFFIX));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        return files;
    }

    /** Which crash of which version a kept file is about. */
    public static String id(File kept) {
        return kept.getName().substring(0, kept.getName().length() - SUFFIX.length());
    }

    public static String read(File kept) throws IOException {
        return new String(Files.readAllBytes(kept.toPath()), StandardCharsets.UTF_8);
    }

    /** The car can cut the power at any moment, and half a file must not look like a whole one. */
    public static void write(File target, byte[] content) throws IOException {
        File part = new File(target.getPath() + ".part");
        try (FileOutputStream out = new FileOutputStream(part)) {
            out.write(content);
            out.getFD().sync();
        }
        if (!part.renameTo(target)) throw new IOException("could not rename " + part.getName());
    }

    private String id(Throwable error) {
        StringBuilder s = new StringBuilder(app).append('\n').append(version);
        int causes = 0;
        for (Throwable t = error; t != null && causes++ < MAX_CAUSES; t = t.getCause()) {
            s.append('\n').append(t.getClass().getName());
            StackTraceElement[] frames = t.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, FRAMES_COMPARED); i++) s.append('\n').append(frames[i]);
        }
        return Checks.sha256(s.toString().getBytes(StandardCharsets.UTF_8));
    }

    private String text(Thread thread, Throwable error, Date now) {
        StringBuilder s = new StringBuilder("Crash report\nApp: ").append(app)
                .append("\nVersion: ").append(version)
                .append("\nTime: ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.ROOT).format(now))
                .append("\nThread: ").append(thread.getName()).append("\n\n");
        int causes = 0;
        // Not Android's own text of it, which has the messages in full and leaves out a missing connection altogether.
        for (Throwable t = error; t != null && causes < MAX_CAUSES; t = t.getCause()) {
            if (causes++ > 0) s.append("Caused by: ");
            s.append(t.getClass().getName());
            String message = t.getMessage();
            if (message != null) s.append(": ").append(redact(message));
            s.append('\n');
            StackTraceElement[] frames = t.getStackTrace();
            for (int i = 0; i < Math.min(frames.length, MAX_FRAMES); i++) s.append("\tat ").append(frames[i]).append('\n');
            if (frames.length > MAX_FRAMES) s.append("\t... ").append(frames.length - MAX_FRAMES).append(" more\n");
        }
        return s.toString();
    }

    /** The message with everything but {@link #FROM_CODE} replaced by "…". */
    static String redact(String message) {
        StringBuilder s = new StringBuilder();
        Matcher m = FROM_CODE.matcher(message);
        int end = 0;
        while (m.find()) {
            s.append(gap(message.substring(end, m.start()))).append(m.group());
            end = m.end();
        }
        return s.append(gap(message.substring(end))).toString().trim();
    }

    private static String gap(String left) {
        return left.trim().isEmpty() ? left : " … ";
    }
}
