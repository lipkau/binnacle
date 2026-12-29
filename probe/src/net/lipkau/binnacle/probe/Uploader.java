package net.lipkau.binnacle.probe;

import android.content.Context;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.Server;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Keeps saved reports in an outbox until the server confirms it has them, so a report survives a failed upload, a
 * restart or a newer save. Uploads run only when the user starts them while parked; nothing here needs the network.
 */
final class Uploader {
    /** Reports larger than this are uploaded only after the user agreed, because a phone hotspot may be paying. */
    static final long ASK_ABOVE = 25L * 1024 * 1024;
    private static final int MAX_WAITING = 5;
    static final long[] RETRY_MS = {10_000, 30_000};

    static volatile String status = "";
    /** The answer to the last key check, for step 1. */
    static volatile String keyStatus = "";
    private static volatile boolean running;

    private Uploader() {}

    static File outbox(Context c) {
        File dir = new File(c.getFilesDir(), "outbox");
        dir.mkdirs();
        return dir;
    }

    /** Oldest first. */
    static File[] waiting(Context c) {
        File[] files = outbox(c).listFiles((dir, name) -> name.endsWith(".zip"));
        if (files == null) return new File[0];
        Arrays.sort(files, (a, b) -> a.getName().compareTo(b.getName()));
        return files;
    }

    static long waitingBytes(Context c) {
        long total = 0;
        for (File f : waiting(c)) total += f.length();
        return total;
    }

    static boolean running() {
        return running;
    }

    /**
     * Copies a saved report into the outbox. The oldest waiting reports make room, so storage can't fill up. When the
     * copy fails, {@link Prefs#QUEUE_PROBLEM} tells the user until a later report gets in.
     */
    static void queue(Context c, File zip) {
        File target = new File(outbox(c), zip.getName());
        File part = new File(outbox(c), zip.getName() + ".part");
        try {
            try (InputStream in = new FileInputStream(zip); OutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            if (!part.renameTo(target)) throw new IOException("could not rename " + part.getName());
        } catch (IOException e) {
            part.delete();
            Report.error("queue upload", e);
            String problem = queueProblem(zip.getName(), zip.length(), c.getFilesDir().getUsableSpace(), e);
            Prefs.get(c).edit().putString(Prefs.QUEUE_PROBLEM, problem).apply();
            return;
        }
        Prefs.get(c).edit().remove(Prefs.QUEUE_PROBLEM).apply();
        File[] all = waiting(c);
        for (int i = 0; i < all.length - MAX_WAITING; i++) {
            Report.event("UPLOAD", "dropped from the outbox, too many waiting: " + all[i].getName());
            all[i].delete();
        }
    }

    static String queueProblem(String name, long bytes, long free, IOException e) {
        String start = name + " will not be uploaded: ";
        String again = "tap Save the report again. The new report also contains the earlier recordings.";
        if (free < bytes) {
            return start + "the unit's storage is full (" + bytes / 1024 + " KB needed, " + free / 1024 + " KB free). "
                    + "Delete files or apps you don't need, then " + again;
        }
        return start + "it could not be copied to the reports that wait here (" + e.getMessage() + "). To retry, " + again;
    }

    /** Asks the server whether it accepts the entered device key. The caller has checked that the car is parked. */
    static void checkKey(Context context) {
        if (running) return;
        String key = Prefs.get(context).getString(Prefs.DEVICE_KEY, null);
        running = true;
        keyStatus = "Checking the device key…";
        new Thread(() -> {
            try {
                Reports.checkKey(key);
                keyStatus = "The server accepts the device key.";
            } catch (Server.Failure f) {
                keyStatus = "Device key not confirmed: " + f.getMessage();
            } catch (IOException | RuntimeException e) {
                keyStatus = "Device key saved but not checked: no connection to the server (" + e.getClass().getSimpleName()
                        + "). It is checked again before an upload.";
            } finally {
                Report.event("UPLOAD", keyStatus);
                running = false;
            }
        }, "upload").start();
    }

    /**
     * Uploads every waiting report, oldest first, retrying twice when that can help. A report the server refuses stays
     * waiting and doesn't hold up the others. Runs on its own thread and reports through {@link #status}. The caller has
     * checked that the car is parked.
     */
    static void start(Context context) {
        if (running) return;
        Context c = context.getApplicationContext();
        String key = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
        running = true;
        new Thread(() -> {
            try {
                File[] files = waiting(c);
                int sent = 0;
                StringBuilder refused = new StringBuilder();
                for (int i = 0; i < files.length; i++) {
                    if (Report.driving()) {
                        status = "Stopped: a drive is being recorded." + refused;
                        return;
                    }
                    String name = files[i].getName();
                    try {
                        send(files[i], key, i + 1, files.length);
                        sent++;
                    } catch (Server.Failure f) {
                        Report.event("UPLOAD", name + " failed: " + f.getMessage());
                        if (!f.onlyThisReport) {
                            status = "Not uploaded: " + f.getMessage() + " The report stays waiting." + refused;
                            return;
                        }
                        refused.append("\n").append(name).append(" stays waiting: ").append(f.getMessage());
                    }
                }
                if (files.length == 0) status = "Nothing waiting.";
                else if (sent == files.length) status = "All " + sent + " reports are on the server.";
                else status = "Uploaded " + sent + " of " + files.length + " reports." + refused;
            } finally {
                running = false;
            }
        }, "upload").start();
    }

    /** Returns once the server has the report, which then leaves the outbox. */
    private static void send(File zip, String key, int number, int count) throws Server.Failure {
        String sha256;
        try {
            sha256 = Checks.sha256(zip);
        } catch (IOException e) {
            throw new Server.Failure("Could not read it: " + e.getMessage(), false, true);
        }
        long before = 0;
        for (int attempt = 0; ; attempt++) {
            try {
                Reports.Held held = Reports.held(sha256, key);
                // As long as each attempt gets further, a weak connection only makes the upload slow.
                if (held.bytes > before) attempt = 0;
                before = held.bytes;
                if (!held.complete) {
                    // All of it but not confirmed means the server never checked it, so it gets the report again.
                    long offset = held.bytes < zip.length() ? held.bytes : 0;
                    if (offset > 0) Report.event("UPLOAD", zip.getName() + " continues at byte " + offset + " of " + zip.length());
                    Reports.upload(zip, sha256, key, offset, (done, total) ->
                            status = "Uploading report " + number + " of " + count + ": " + done * 100 / Math.max(1, total) + "%");
                }
                Report.event("UPLOAD", zip.getName() + " received by the server, sha256 " + sha256);
                zip.delete();
                return;
            } catch (Server.Failure f) {
                if (!f.retry || attempt >= RETRY_MS.length) throw f;
            } catch (IOException | RuntimeException e) {
                if (attempt >= RETRY_MS.length) {
                    throw new Server.Failure("no connection to the server (" + e.getClass().getSimpleName()
                            + "). Check the Wi-Fi.", false);
                }
            }
            status = "Upload failed, trying again in " + RETRY_MS[attempt] / 1000 + " s…";
            try {
                Thread.sleep(RETRY_MS[attempt]);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Server.Failure("The upload was interrupted.", false);
            }
        }
    }
}
