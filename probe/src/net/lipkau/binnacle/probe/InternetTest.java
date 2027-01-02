package net.lipkau.binnacle.probe;

import android.content.Context;
import android.net.ConnectivityManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import net.lipkau.binnacle.shared.Server;

import java.io.IOException;
import java.net.HttpURLConnection;

/**
 * Finds out whether the unit reaches the internet while Z-Link shows Android Auto or CarPlay. For that the unit turns
 * its Wi-Fi into a hotspot for the phone, which ends the connection it had. Checks go on behind other apps for as long
 * as {@link RecorderService} runs. Everything but the request itself happens on the main thread.
 */
final class InternetTest {
    static final long EVERY_MS = 15_000;
    static final long LENGTH_MS = 5 * 60_000;
    private static final int TIMEOUT_MS = 10_000;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());

    /** The checks made before, during or after a connection. */
    private static final class Tally {
        int checks;
        int online;
        int withoutNetwork;
    }

    private static Context context;
    private static boolean running;
    private static long startedAt;
    private static Tally before = new Tally();
    private static Tally during = new Tally();
    private static Tally after = new Tally();
    /** How long after the last disconnect a check got through, or -1. */
    private static long backAfter = -1;
    private static String result = "Not tested yet";

    private static boolean connected;
    /** When Z-Link last reported the end of a connection, or 0. */
    private static long disconnectedAt;
    /** Counts changes of {@link #connected}, and tests, to recognize a check that one of them overtook. */
    private static int period;

    private InternetTest() {}

    static boolean running() {
        return running;
    }

    /** What Z-Link's broadcast says. Followed also without a test, which may start during a connection. */
    static void zlink(String status) {
        boolean now = "CONNECTED".equals(status);
        if (!now && !"DISCONNECT".equals(status) || now == connected) return;
        connected = now;
        period++;
        disconnectedAt = now ? 0 : SystemClock.elapsedRealtime();
        backAfter = -1;
    }

    static void start(Context c) {
        if (running) return;
        context = c.getApplicationContext();
        running = true;
        period++;
        startedAt = SystemClock.elapsedRealtime();
        before = new Tally();
        during = new Tally();
        after = new Tally();
        disconnectedAt = 0;
        backAfter = -1;
        Report.event("TEST", "internet test started, Z-Link connected=" + connected);
        check();
    }

    /** Ends the test, either because its time is over or because nothing keeps Car Probe running any more. */
    static void stop(String why) {
        if (!running) return;
        running = false;
        period++;
        result = summary();
        Report.event("TEST", "internet test ended (" + why + "): " + result.replace('\n', ' '));
    }

    static String status() {
        if (!running) return result;
        long left = Math.max(0, LENGTH_MS - (SystemClock.elapsedRealtime() - startedAt)) / 1000;
        return "Testing for another " + left + " s. Android Auto or CarPlay: " + (connected ? "connected" : "not connected") + ".\n" + counts();
    }

    private static void check() {
        if (!running) return;
        int asked = period;
        long began = SystemClock.elapsedRealtime();
        ConnectivityManager networks = context.getSystemService(ConnectivityManager.class);
        boolean network = networks.getActiveNetwork() != null;
        new Thread(() -> {
            String problem = null;
            try {
                request();
            } catch (IOException | RuntimeException e) {
                problem = e.getClass().getSimpleName(); // The message could hold an address.
            }
            String failed = problem;
            HANDLER.post(() -> checked(asked, began, network, failed));
        }, "internet-test").start();
    }

    /** Returns if anything answered with the server's certificate. Even an error page shows that there is internet. */
    private static void request() throws IOException {
        // Anyone may ask for this page, so the car's credential stays out of it.
        HttpURLConnection http = Server.open("/healthz", "none");
        try {
            http.setConnectTimeout(TIMEOUT_MS);
            http.setReadTimeout(TIMEOUT_MS);
            // A connection kept from the check before would say nothing about this moment.
            http.setRequestProperty("Connection", "close");
            http.getResponseCode();
        } finally {
            http.disconnect();
        }
    }

    private static void checked(int asked, long began, boolean network, String problem) {
        // Another test may be running by now, with its own checks.
        if (!running || began < startedAt) return;
        long now = SystemClock.elapsedRealtime();
        boolean overtaken = asked != period;
        Report.event("TEST", "internet check: Z-Link connected=" + connected + (overtaken ? " (changed during the check, not counted)" : "")
                + " network=" + network + " " + (problem == null ? "online" : "failed: " + problem) + " after " + (now - began) + "ms");
        if (!overtaken) {
            Tally t = connected ? during : disconnectedAt > 0 ? after : before;
            t.checks++;
            if (problem == null) t.online++;
            else if (!network) t.withoutNetwork++;
            if (t == after && problem == null && backAfter < 0) backAfter = now - disconnectedAt;
        }
        if (now - startedAt >= LENGTH_MS) stop("time is over");
        else HANDLER.postDelayed(InternetTest::check, Math.max(0, began + EVERY_MS - now));
    }

    private static String summary() {
        String answer;
        if (during.checks == 0) {
            answer = "No answer: Z-Link didn't report a connection during a check. Start the test before the phone connects.";
        } else if (during.online == during.checks) {
            answer = "The unit has internet while Android Auto or CarPlay is connected.";
        } else if (during.online > 0) {
            answer = "The unit has internet only some of the time while Android Auto or CarPlay is connected.";
        } else if (before.online + after.online > 0) {
            answer = "The unit has no internet while Android Auto or CarPlay is connected.";
        } else {
            answer = "No answer: the unit was never online, also without Android Auto or CarPlay. Give it internet first.";
        }
        return answer + "\n" + counts();
    }

    private static String counts() {
        return "Online before: " + counts(before) + ". While connected: " + counts(during) + ". After: " + counts(after)
                + (backAfter < 0 ? "." : ", back within " + (backAfter + 999) / 1000 + " s.");
    }

    private static String counts(Tally t) {
        if (t.checks == 0) return "not checked";
        return t.online + " of " + t.checks + (t.withoutNetwork == 0 ? "" : " (" + t.withoutNetwork + " without any network)");
    }
}
