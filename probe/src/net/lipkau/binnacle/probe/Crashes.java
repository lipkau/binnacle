package net.lipkau.binnacle.probe;

import android.content.Context;
import android.content.SharedPreferences;

import net.lipkau.binnacle.shared.Crash;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * The crash reports of Car Probe and of the launcher that wait for {@link Uploader}, apart from the saved reports, so
 * that neither takes the other's place. A crash loop ends here: each crash of a version is taken once, and only a few a day.
 */
final class Crashes {
    private static final int MAX_WAITING = 5;
    /** The server takes 20 reports a day, and the saved ones need room too. */
    private static final int MAX_A_DAY = 5;
    private static final long DAY_MS = 24 * 60 * 60_000L;
    /** How many crashes are remembered as taken. */
    private static final int MAX_SEEN = 50;
    private static final int MAX_CHARS = 128 * 1024;
    /** One line for each crash that was taken: when, and its ID. */
    private static final String SEEN = "seen";
    private static final Pattern VALID_ID = Pattern.compile("[0-9a-f]{64}");

    private Crashes() {}

    private static File folder(Context c) {
        File dir = new File(c.getFilesDir(), "crashes");
        dir.mkdirs();
        return dir;
    }

    /** Oldest first. */
    static File[] waiting(Context c) {
        File[] files = folder(c).listFiles((dir, name) -> name.endsWith(".zip"));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        return files;
    }

    static boolean isCrash(Context c, File zip) {
        return folder(c).equals(zip.getParentFile());
    }

    static boolean on(Context c) {
        return Prefs.get(c).getBoolean(Prefs.CRASH_REPORTS, true);
    }

    /** Off also deletes what waits. The launcher doesn't know the setting: what it hands over then is dropped. */
    static synchronized void set(Context c, boolean on) {
        Prefs.get(c).edit().putBoolean(Prefs.CRASH_REPORTS, on).commit();
        Report.event("UPLOAD", "crash reports " + (on ? "on" : "off"));
        if (on) return;
        for (File f : waiting(c)) f.delete();
        for (File f : Crash.kept(c)) f.delete();
    }

    /** Takes over what Car Probe's own last runs left. */
    static void collect(Context c) {
        for (File f : Crash.kept(c)) {
            try {
                if (take(c, Crash.id(f), Crash.read(f))) f.delete();
            } catch (IOException | RuntimeException e) {
                // This runs at every start, so it must never be a reason to crash itself.
                Report.error("crash report", e);
            }
        }
    }

    /** Returns whether the report was dealt with, which includes dropping it. False if it could not be stored. */
    static synchronized boolean take(Context c, String id, String text) {
        // The ID is compared with lines of a file, and the text comes from another app, even if it is our own.
        if (id == null || text == null || !VALID_ID.matcher(id).matches() || text.length() > MAX_CHARS) return true;
        if (!on(c) || waiting(c).length >= MAX_WAITING) return true;
        SharedPreferences prefs = c.getSharedPreferences("crashes", Context.MODE_PRIVATE);
        String seen = prefs.getString(SEEN, "");
        if (seen.contains(id)) return true;
        String[] lines = seen.isEmpty() ? new String[0] : seen.split("\n");
        long now = System.currentTimeMillis();
        int today = 0;
        for (String line : lines) {
            long age = now - Long.parseLong(line.substring(0, line.indexOf(' ')));
            // The unit's clock can jump back, and a time in the future must not count forever.
            if (age >= 0 && age < DAY_MS) today++;
        }
        if (today >= MAX_A_DAY) return true;
        try {
            Crash.write(new File(folder(c), "crash-" + now + "-" + id.substring(0, 8) + ".zip"), zip(text));
        } catch (IOException e) {
            return false;
        }
        StringBuilder next = new StringBuilder();
        for (int i = Math.max(0, lines.length - MAX_SEEN + 1); i < lines.length; i++) next.append(lines[i]).append('\n');
        prefs.edit().putString(SEEN, next.append(now).append(' ').append(id).toString()).commit();
        Uploader.crashWaits(c);
        return true;
    }

    /** The server takes only ZIP files and never opens one. crash.txt tells this one from a saved report. */
    private static byte[] zip(String text) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry("crash.txt"));
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return bytes.toByteArray();
    }
}
