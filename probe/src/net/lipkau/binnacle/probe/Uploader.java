package net.lipkau.binnacle.probe;

import android.content.Context;
import android.content.SharedPreferences;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.Server;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * Keeps saved reports in an outbox until the server confirms it has them, so a report survives a failed upload, a
 * restart or a newer save. Small reports are uploaded without asking, unless the user turned that off; any other only
 * after the user tapped Upload. {@link Crashes} go out before the reports. {@link UploadJob} runs this whenever there is
 * a connection. Everything that has to survive a power cut is in the folders of both and in {@link #notes}.
 */
final class Uploader {
    /** Larger reports are uploaded only after the user agreed, because a phone hotspot may be paying. */
    static final long ASK_ABOVE = 25L * 1024 * 1024;
    private static final int MAX_WAITING = 5;
    static final long[] RETRY_MS = {10_000, 30_000};

    /** How often a small report may be sent from its beginning before the user has to agree. A large one: once. */
    private static final int MAX_STARTS = 4;
    /** Less than this isn't worth counting as a start. */
    private static final long COUNT_FROM = 1024 * 1024;
    /** How long to leave a server alone that limits requests or has no room. */
    private static final long LATER_MS = 60 * 60_000;
    /** Long enough for Android to end the process that crashed, so that a new one does the work. */
    private static final long AFTER_CRASH_MS = 60_000;

    // What the notes about a report start with; its file name follows.
    /** The user tapped Upload for it, so it goes out whatever its size is. */
    private static final String AGREED = "agreed:";
    /** Why it isn't sent again until the user taps Upload. */
    private static final String STOPPED = "stopped:";
    /** How often it was sent from its beginning. */
    private static final String STARTS = "starts:";

    /** Keeps the app running during an upload. */
    interface Holder {
        /** The upload ended. {@code again} asks for another run after a pause. */
        void done(boolean again);
    }

    /** The upload has to end now, for a reason that has nothing to do with the server. */
    private static final class Stopped extends Server.Failure {
        Stopped(String why) {
            super(why, true);
        }
    }

    /** The user turned crash reports off while this one was being sent. */
    private static final class Gone extends Server.Failure {
        Gone() {
            super("It was deleted.", false, true);
        }
    }

    /** How a run ended, and so when to try again. */
    private enum End {
        DONE,
        /** After a pause that gets longer each time. */
        RETRY,
        /** The connection is gone: as soon as there is one. */
        RECONNECT,
        /** After {@link #LATER_MS}. */
        LATER
    }

    static volatile String status = "";
    private static volatile boolean running;
    private static volatile String stop;
    private static Holder holder;
    /** Something changed during a run that it may not have seen, such as a new report. */
    private static boolean changed;

    private Uploader() {}

    private static SharedPreferences notes(Context c) {
        return c.getSharedPreferences("outbox", Context.MODE_PRIVATE);
    }

    private static void forget(Context c, String name) {
        notes(c).edit().remove(AGREED + name).remove(STOPPED + name).remove(STARTS + name).commit();
    }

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
            try (InputStream in = new FileInputStream(zip); FileOutputStream out = new FileOutputStream(part)) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                // The car can cut the power at any moment, and half a report must not look like a whole one.
                out.getFD().sync();
            }
            if (!part.renameTo(target)) throw new IOException("could not rename " + part.getName());
        } catch (IOException e) {
            part.delete();
            Report.error("queue upload", e);
            String problem = queueProblem(zip.getName(), zip.length(), c.getFilesDir().getUsableSpace(), e);
            Prefs.get(c).edit().putString(Prefs.QUEUE_PROBLEM, problem).apply();
            return;
        }
        forget(c, zip.getName());
        Prefs.get(c).edit().remove(Prefs.QUEUE_PROBLEM).apply();
        File[] all = waiting(c);
        for (int i = 0; i < all.length - MAX_WAITING; i++) {
            Report.event("UPLOAD", "dropped from the outbox, too many waiting: " + all[i].getName());
            all[i].delete();
            forget(c, all[i].getName());
        }
        schedule(c);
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

    static boolean automatic(Context c) {
        return Prefs.get(c).getBoolean(Prefs.AUTO_UPLOAD, true);
    }

    /** Off also takes back every earlier tap on Upload, so nothing leaves the unit until the next one. */
    static synchronized void setAutomatic(Context c, boolean on) {
        Prefs.get(c).edit().putBoolean(Prefs.AUTO_UPLOAD, on).commit();
        Report.event("UPLOAD", "automatic uploads " + (on ? "on" : "off"));
        if (on) {
            schedule(c);
            return;
        }
        SharedPreferences.Editor edit = notes(c).edit();
        for (File f : waiting(c)) edit.remove(AGREED + f.getName());
        edit.commit();
        UploadJob.cancel(c);
        // Crash reports have a setting of their own, so they still go out.
        schedule(c);
        if (running) stop("you turned automatic uploads off.");
    }

    private static boolean maySend(Context c, File f) {
        SharedPreferences notes = notes(c);
        if (notes.contains(STOPPED + f.getName())) return false;
        return notes.getBoolean(AGREED + f.getName(), false) || automatic(c) && f.length() <= ASK_ABOVE;
    }

    /** The oldest crash report, or else the oldest report that may be sent, that isn't in {@code tried}. */
    private static File next(Context c, Set<String> tried) {
        if (Crashes.on(c)) for (File f : Crashes.waiting(c)) if (!tried.contains(f.getName())) return f;
        for (File f : waiting(c)) if (!tried.contains(f.getName()) && maySend(c, f)) return f;
        return null;
    }

    /** Whether a run would send something. Never with a refused credential: the server blocks an address that keeps trying. */
    private static boolean hasWork(Context c) {
        return Connection.ready(c) && !Report.driving() && next(c, Collections.emptySet()) != null;
    }

    /** To be called when something changed that a waiting report may have waited for, except the connection. */
    static synchronized void schedule(Context c) {
        if (running) changed = true;
        else if (hasWork(c)) UploadJob.submit(c, 0);
    }

    /** Makes up for a job that Android lost, without shortening the pause of one that is waiting. */
    static synchronized void ensureScheduled(Context c) {
        if (!running && !UploadJob.waiting(c)) schedule(c);
    }

    /** A crash report was added. It is small and not urgent, so it doesn't shorten a pause either. */
    static synchronized void crashWaits(Context c) {
        if (running || !UploadJob.waiting(c)) schedule(c);
    }

    /**
     * Called while Car Probe crashes: asks Android to start it again later, because nothing else may do so for days. It
     * takes no lock, which another thread could hold, and the job checks again whether anything may be sent.
     */
    static void planAfterCrash(Context c) {
        if (Connection.ready(c) && !Report.driving() && !UploadJob.waiting(c)) UploadJob.submit(c, AFTER_CRASH_MS);
    }

    /**
     * The user tapped Upload: sends every waiting report now, also if Android doubts that the connection has internet.
     * What doesn't arrive now goes out later, like a small report.
     */
    static synchronized void start(Context context) {
        Context c = context.getApplicationContext();
        SharedPreferences.Editor edit = notes(c).edit();
        for (File f : waiting(c)) {
            edit.putBoolean(AGREED + f.getName(), true).remove(STOPPED + f.getName()).remove(STARTS + f.getName());
        }
        edit.commit();
        if (waiting(c).length == 0) status = "Nothing waiting.";
        // The job comes first, because it keeps the app running when the user leaves.
        schedule(c);
        run(c);
    }

    /** A job starts, or joins the run that a tap started. Returns false if there is nothing to do. */
    static synchronized boolean hold(Context context, Holder job) {
        if (!running && !run(context.getApplicationContext())) return false;
        holder = job;
        return true;
    }

    /** Android ends the job. Returns whether it should run again. */
    static synchronized boolean release(Context c, Holder job) {
        if (job == null || holder != job) return false;
        holder = null;
        // Android also says this about a job that setAutomatic() cancelled.
        if (stop == null) stop(UploadJob.online(c) ? "Android paused it." : "the connection is gone.");
        return hasWork(c);
    }

    private static void stop(String why) {
        stop = why;
        // A dead connection would otherwise keep the run waiting for many minutes. Closing it is network work.
        new Thread(Reports::abort, "upload-abort").start();
    }

    /** Ends the run at the next piece of data when a drive starts, so that it can't affect what the drive measures. */
    private static void checkStop() throws Stopped {
        String why = stop;
        if (why != null) throw new Stopped("The upload stopped: " + why);
        if (Report.driving()) throw new Stopped("The upload stopped: a drive is being recorded.");
    }

    private static void checkStop(File zip) throws Server.Failure {
        checkStop();
        if (!zip.exists()) throw new Gone();
    }

    private static boolean run(Context c) {
        // Connecting can replace the credential. It schedules the uploads when it is done.
        if (running || Connection.busy() || !hasWork(c)) return false;
        running = true;
        stop = null;
        new Thread(() -> {
            End end = End.RETRY;
            try {
                end = sendAll(c);
            } catch (RuntimeException e) {
                Report.error("upload", e);
                status = "The upload failed (" + e.getClass().getSimpleName() + ").";
            } finally {
                finish(c, end);
            }
        }, "upload").start();
        return true;
    }

    private static synchronized void finish(Context c, End end) {
        running = false;
        Holder job = holder;
        holder = null;
        boolean stopped = stop != null;
        boolean fresh = changed || end == End.RECONNECT;
        changed = false;
        boolean work = hasWork(c);
        if (job != null) job.done(work && end == End.RETRY && !fresh);
        if (!work) return;
        if (end == End.LATER) UploadJob.submit(c, LATER_MS);
        else if (fresh) UploadJob.submit(c, 0);
        // Without a job, Android already runs the one it stopped again, or the one from the tap is still waiting.
        else if (job == null && !stopped && !UploadJob.waiting(c)) UploadJob.submit(c, LATER_MS);
    }

    /** Sends every report that may be sent, oldest first. One the server refuses doesn't hold up the others. */
    private static End sendAll(Context c) {
        Set<String> tried = new HashSet<>();
        StringBuilder problems = new StringBuilder();
        int sent = 0;
        int crashes = 0;
        int crashesSent = 0;
        End end = End.DONE;
        File zip;
        while ((zip = next(c, tried)) != null) {
            String name = zip.getName();
            tried.add(name);
            boolean crash = Crashes.isCrash(c, zip);
            if (crash) crashes++;
            String key = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
            try {
                checkStop();
                if (key == null) return End.DONE;
                send(c, zip, key);
                if (crash) crashesSent++; else sent++;
            } catch (Gone f) {
                forget(c, name);
            } catch (Server.Failure f) {
                Report.event("UPLOAD", name + " failed: " + f.getMessage());
                if (f instanceof Stopped) {
                    status = f.getMessage();
                    return End.RETRY;
                }
                if (f instanceof Server.KeyRefused) {
                    status = Connection.refused(c, key, (Server.KeyRefused) f);
                    // Only if the car got a new credential meanwhile; without one there is no next run.
                    return End.RECONNECT;
                }
                if (!f.onlyThisReport) {
                    status = "Not uploaded: " + f.getMessage() + problems;
                    return !UploadJob.online(c) ? End.RECONNECT : f.retry ? End.RETRY : End.LATER;
                }
                if (f.retry) {
                    end = UploadJob.online(c) ? End.RETRY : End.RECONNECT;
                    problems.append("\n").append(name).append(" stays waiting: ").append(f.getMessage());
                } else if (crash) {
                    // Nobody is going to look after it, and it would take the place of another one.
                    zip.delete();
                    forget(c, name);
                } else {
                    notes(c).edit().putString(STOPPED + name, f.getMessage()).commit();
                }
            }
        }
        int all = tried.size() - crashes;
        status = (all == 0 ? crashesSent == 0 ? "" : crashesSent == 1 ? "A crash report is on the server." : crashesSent + " crash reports are on the server."
                : sent == all ? sent == 1 ? "The report is on the server." : "All " + sent + " reports are on the server."
                : "Uploaded " + sent + " of " + all + " reports.") + problems;
        return end;
    }

    /** Returns once the server has the report, which then leaves the outbox. */
    private static void send(Context c, File zip, String key) throws Server.Failure {
        String sha256;
        try {
            sha256 = Checks.sha256(zip);
        } catch (IOException e) {
            throw new Server.Failure("Could not read it: " + e.getMessage(), false, true);
        }
        long before = 0;
        for (int attempt = 0; ; attempt++) {
            try {
                checkStop(zip);
                Reports.Held held = Reports.held(sha256, key);
                // As long as each attempt gets further, a weak connection only makes the upload slow.
                if (held.bytes > before) attempt = 0;
                before = held.bytes;
                if (!held.complete) {
                    // All of it but not confirmed means the server never checked it, so it gets the report again.
                    long offset = held.bytes < zip.length() ? held.bytes : 0;
                    if (offset > 0) Report.event("UPLOAD", zip.getName() + " continues at byte " + offset + " of " + zip.length());
                    else mayStartAgain(c, zip);
                    boolean[] counted = {offset > 0};
                    Reports.upload(zip, sha256, key, offset, (done, total) -> {
                        checkStop(zip);
                        if (done >= Math.min(total, COUNT_FROM) && !counted[0]) {
                            counted[0] = true;
                            SharedPreferences notes = notes(c);
                            notes.edit().putInt(STARTS + zip.getName(), notes.getInt(STARTS + zip.getName(), 0) + 1).commit();
                        }
                        status = "Uploading " + zip.getName() + ": " + done * 100 / Math.max(1, total) + "%";
                    });
                }
                Report.event("UPLOAD", zip.getName() + " received by the server, sha256 " + sha256);
                zip.delete();
                forget(c, zip.getName());
                return;
            } catch (Server.Failure f) {
                checkStop(zip);
                if (!f.retry || attempt >= RETRY_MS.length) throw f;
            } catch (IOException | RuntimeException e) {
                checkStop(zip);
                if (attempt >= RETRY_MS.length) {
                    throw new Server.Failure("no connection to the server (" + e.getClass().getSimpleName()
                            + "). Check the Wi-Fi.", true);
                }
            }
            status = "The upload was interrupted, trying again in " + RETRY_MS[attempt] / 1000 + " s…";
            try {
                Thread.sleep(RETRY_MS[attempt]);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new Stopped("The upload was interrupted.");
            }
        }
    }

    /**
     * Mobile data costs money, so a report isn't sent from its beginning over and over. That happens with a server before
     * 1.2, one that dropped the first part after a week, or a proxy that refuses large requests.
     */
    private static void mayStartAgain(Context c, File zip) throws Server.Failure {
        int starts = notes(c).getInt(STARTS + zip.getName(), 0);
        if (starts < (zip.length() > ASK_ABOVE ? 1 : MAX_STARTS)) return;
        throw new Server.Failure("It was interrupted, and the server didn't keep the first part, so all " + size(zip.length())
                + " would be sent again.", false, true);
    }

    static String size(long bytes) {
        return bytes < 1024 * 1024 ? bytes / 1024 + " KB" : bytes / (1024 * 1024) + " MB";
    }

    /** What is being uploaded, what waits, and why. */
    static String text(Context c) {
        File[] files = waiting(c);
        StringBuilder s = new StringBuilder(status);
        if (s.length() > 0) s.append('\n');
        int crashes = Crashes.waiting(c).length;
        if (crashes > 0) s.append(crashes).append(crashes == 1 ? " crash report" : " crash reports").append(" waiting.\n");
        if (files.length == 0) return s.append("No saved reports waiting.").toString();
        s.append(files.length).append(files.length == 1 ? " report" : " reports").append(" waiting (")
                .append(size(waitingBytes(c))).append(").");
        if (Report.driving()) return s.append(" Uploads wait until you finish the drive in step 12.").toString();
        int ready = 0;
        for (File f : files) {
            String why = notes(c).getString(STOPPED + f.getName(), null);
            if (why != null) {
                s.append("\n").append(f.getName()).append(" is stopped: ").append(why).append(" Tap Upload now to try again.");
            } else if (maySend(c, f)) {
                ready++;
            } else if (automatic(c)) {
                s.append("\n").append(f.getName()).append(" is large (").append(size(f.length())).append("). Tap Upload now to send it.");
            } else {
                s.append("\n").append(f.getName()).append(" waits until you tap Upload now.");
            }
        }
        if (ready > 0 && !running) {
            s.append("\n").append(UploadJob.online(c) ? "Car Probe goes on by itself, also when you leave this screen." : "Waiting for a connection with internet. Then Car Probe goes on by itself.");
        }
        return s.toString();
    }
}
