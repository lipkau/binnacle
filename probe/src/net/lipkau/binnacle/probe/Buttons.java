package net.lipkau.binnacle.probe;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.HashMap;
import java.util.Map;

/**
 * Matches the presses that reach Car Probe to the button the user was asked to press. Lives outside the screen,
 * because many buttons open another app. Used only on the main thread.
 */
final class Buttons {
    static final long WINDOW_MS = 10_000;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Map<String, String> RESULTS = new HashMap<>();
    private static final Runnable END = Buttons::end;
    private static String testing;
    private static String heard = "";
    private static String last;
    private static long lastAt;

    private Buttons() {}

    /** Collects what arrives during the next ten seconds under this name. */
    static void test(String id) {
        end();
        testing = id;
        heard = "";
        Report.event("BUTTON", id + ": waiting for the press");
        HANDLER.postDelayed(END, WINDOW_MS);
    }

    private static void end() {
        HANDLER.removeCallbacks(END);
        if (testing == null) return;
        RESULTS.put(testing, heard.isEmpty() ? "Nothing arrived" : "Arrived: " + heard);
        Report.event("BUTTON", testing + ": " + (heard.isEmpty() ? "nothing arrived" : "arrived " + heard));
        testing = null;
    }

    static void heard(String press) {
        last = press;
        lastAt = SystemClock.elapsedRealtime();
        if (testing != null) heard += (heard.isEmpty() ? "" : ", ") + press;
    }

    static String status(String id) {
        if (id.equals(testing)) return heard.isEmpty() ? "Press it now" : "Arrived: " + heard;
        return RESULTS.getOrDefault(id, "Not tested yet");
    }

    /** The press just before a call changed, which is probably what answered or ended it. */
    static String justBefore() {
        long ago = SystemClock.elapsedRealtime() - lastAt;
        return last == null || ago > WINDOW_MS ? "no button seen in the 10 s before" : "last button " + last + " " + ago + " ms before";
    }
}
