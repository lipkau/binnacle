package net.lipkau.binnacle.launcher;

import android.content.Context;
import android.os.Bundle;

import net.lipkau.binnacle.shared.Crash;
import net.lipkau.binnacle.shared.DeviceKey;

import java.io.File;
import java.io.IOException;

/**
 * Keeps a report of each crash, and gives it to Car Probe when Binnacle runs again. Car Probe uploads it, or drops it if
 * the owner turned that off there. docs/adr/0004-crash-reports.md says why Binnacle doesn't upload it itself.
 */
final class CrashReports {
    /** How long a crash waits for the reports of earlier ones to be handed over. */
    private static final long WAIT_MS = 2_000;

    private CrashReports() {}

    /** To be called before anything else that could crash. */
    static void start(Context c) {
        Crash crash = new Crash(c);
        Thread handover = Crash.kept(c).length == 0 ? null : new Thread(() -> handOver(c), "crash-handover");
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> {
            try {
                crash.keep(thread, error);
                // If Binnacle crashes at every start, this is the only time there is to hand anything over.
                if (handover != null && thread != handover) handover.join(WAIT_MS);
            } catch (Throwable t) {
                // Android still has to hear about the first crash.
            } finally {
                if (previous != null) previous.uncaughtException(thread, error);
            }
        });
        if (handover != null) handover.start();
    }

    /** What Car Probe doesn't take stays for the next start: it may be missing, or too old for this. */
    private static void handOver(Context c) {
        for (File f : Crash.kept(c)) {
            try {
                Bundle report = new Bundle();
                report.putString(Crash.ID, Crash.id(f));
                report.putString(Crash.TEXT, Crash.read(f));
                Bundle answer = c.getContentResolver().call(DeviceKey.PROVIDER, Crash.METHOD, null, report);
                if (answer != null && answer.getBoolean(Crash.TAKEN)) f.delete();
            } catch (IOException | RuntimeException e) {
                return;
            }
        }
    }
}
