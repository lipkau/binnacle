package net.lipkau.binnacle.probe;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;

import net.lipkau.binnacle.shared.Server;

import java.io.IOException;

import javax.net.ssl.SSLException;

/**
 * Whether the probe server knows this car, and the two ways to introduce it. Everything here that uses the network
 * starts with a tap, after the user said the car is parked, and runs on its own thread.
 */
final class Connection {
    /** The code on the screen while the owner approves it. */
    static final class Waiting {
        final Pairing.Offer offer;
        private final long deadline;

        Waiting(Pairing.Offer offer) {
            this.offer = offer;
            // Not the clock's time: the unit sets that from the network or the GPS at any moment.
            deadline = SystemClock.elapsedRealtime() + offer.expiresInMs;
        }

        long secondsLeft() {
            return Math.max(0, (deadline - SystemClock.elapsedRealtime() + 999) / 1000);
        }
    }

    private static final long MIN_INTERVAL_MS = 50;

    /** What the last attempt or check came to. */
    static volatile String status = "";
    static volatile Waiting waiting;
    private static volatile boolean busy;
    private static volatile boolean onScreen;
    private static volatile boolean cancelled;
    private static volatile Thread thread;

    private Connection() {}

    static boolean busy() {
        return busy;
    }

    /** Whether the server accepted this car the last time it was asked, or hasn't been asked yet. */
    static boolean ready(Context c) {
        SharedPreferences prefs = Prefs.get(c);
        return prefs.contains(Prefs.DEVICE_KEY) && !prefs.contains(Prefs.CONNECTION_PROBLEM);
    }

    static String text(Context c) {
        SharedPreferences prefs = Prefs.get(c);
        String problem = prefs.getString(Prefs.CONNECTION_PROBLEM, null);
        String now;
        if (!prefs.contains(Prefs.DEVICE_KEY)) now = "Not connected.";
        else if (problem != null) now = "Not connected. " + problem;
        else now = status.isEmpty() ? "Connected. Not checked since Car Probe started." : "Connected.";
        return status.isEmpty() || status.equals(problem) ? now : now + "\n" + status;
    }

    /** The code is asked about only while it is on the screen. */
    static void onScreen(boolean visible) {
        onScreen = visible;
    }

    static void cancel() {
        cancelled = true;
        Thread running = thread;
        // Only the wait for an approval can be cancelled, not a request that may already have connected the car.
        if (waiting != null && running != null) running.interrupt();
        waiting = null;
    }

    /** Gets a code from the server and waits until the owner has approved it on a phone. */
    static void byPhone(Context context) {
        run(context, "Asking the server for a code…", c -> {
            String credential = Pairing.newCredential();
            Pairing.Offer offer = Pairing.start(credential);
            if (cancelled) return "Cancelled.";
            Waiting w = new Waiting(offer);
            waiting = w;
            status = "Waiting for your approval on the phone…";
            while (true) {
                try {
                    Thread.sleep(Math.max(MIN_INTERVAL_MS, offer.intervalMs));
                } catch (InterruptedException e) {
                    return "Cancelled.";
                }
                if (cancelled) return "Cancelled.";
                if (w.secondsLeft() == 0) return "The code expired. Connect again for a new one.";
                if (moving()) return "Stopped, because the car is driving.";
                if (!onScreen) continue;
                Pairing.State state;
                try {
                    state = Pairing.state(credential);
                } catch (Server.Failure f) {
                    if (!f.retry) throw f;
                    status = f.getMessage() + " Still trying.";
                    continue;
                } catch (IOException e) {
                    status = offline(e) + " Still trying.";
                    continue;
                }
                if (state.name.equals(Pairing.State.CONNECTED)) return connected(c, credential, "phone");
                if (!state.name.equals(Pairing.State.PENDING)) return state.message + " Connect again for a new code.";
                status = state.message.isEmpty() ? "Waiting for your approval on the phone…" : state.message;
            }
        });
    }

    /** Sends the passphrase once. It isn't kept. */
    static void byPassphrase(Context context, String passphrase) {
        run(context, "Sending the passphrase…", c -> {
            String credential = Pairing.newCredential();
            Pairing.passphrase(credential, passphrase);
            return connected(c, credential, "passphrase");
        });
    }

    private static String connected(Context c, String credential, String how) {
        SharedPreferences prefs = Prefs.get(c);
        String old = prefs.getString(Prefs.DEVICE_KEY, null);
        // Written before anything else can fail: the server accepts it already.
        prefs.edit().putString(Prefs.DEVICE_KEY, credential).remove(Prefs.CONNECTION_PROBLEM).commit();
        waiting = null;
        Report.event("CONNECT", "connected by " + how);
        try {
            // Also tells the server that the credential arrived; it forgets one that is never used.
            Reports.checkKey(credential);
            if (old != null) Pairing.disconnect(old);
        } catch (Server.KeyRefused e) {
            return refused(c, credential, e);
        } catch (IOException | RuntimeException e) {
            // Every upload and update asks again.
            Report.event("CONNECT", "not checked: " + e.getClass().getSimpleName());
        }
        return "The server knows this car now.";
    }

    /** Asks the server whether it still accepts this car. */
    static void check(Context context) {
        run(context, "Asking the server…", c -> {
            String key = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
            try {
                Reports.checkKey(key);
            } catch (Server.KeyRefused e) {
                return refused(c, key, e);
            }
            accepted(c, key);
            return status;
        });
    }

    /** Forgets the credential here in any case, and asks the server to end it. */
    static void disconnect(Context context) {
        run(context, "Disconnecting…", c -> {
            SharedPreferences prefs = Prefs.get(c);
            String key = prefs.getString(Prefs.DEVICE_KEY, null);
            prefs.edit().remove(Prefs.DEVICE_KEY).remove(Prefs.CONNECTION_PROBLEM).commit();
            Report.event("CONNECT", "disconnected");
            try {
                Pairing.disconnect(key);
                return "Disconnected.";
            } catch (IOException e) {
                return "Disconnected on this unit. The server couldn't be told: " + (e instanceof Server.Failure ? e.getMessage() : offline(e));
            }
        });
    }

    /** Remembers that the server refused this car, so that nothing else is started in vain. Returns why. */
    static String refused(Context c, String key, Server.KeyRefused why) {
        SharedPreferences prefs = Prefs.get(c);
        if (key.equals(prefs.getString(Prefs.DEVICE_KEY, null))) {
            prefs.edit().putString(Prefs.CONNECTION_PROBLEM, why.getMessage()).apply();
            status = why.getMessage();
        }
        return why.getMessage();
    }

    static void accepted(Context c, String key) {
        SharedPreferences prefs = Prefs.get(c);
        if (!key.equals(prefs.getString(Prefs.DEVICE_KEY, null))) return;
        prefs.edit().remove(Prefs.CONNECTION_PROBLEM).apply();
        status = "The server accepts this car.";
    }

    static String offline(IOException e) {
        // Certificates are valid for a time, so a unit whose clock is years behind refuses every server.
        if (e instanceof SSLException) return "No secure connection to the server. Check the unit's date and time, and the Wi-Fi.";
        return "No connection to the server (" + e.getClass().getSimpleName() + "). Check the Wi-Fi.";
    }

    private static boolean moving() {
        RecorderService service = RecorderService.instance;
        return Report.driving() || service != null && service.driveMoving();
    }

    private interface Work {
        /** Returns what to show at the end. */
        String run(Context c) throws IOException;
    }

    private static void run(Context context, String start, Work work) {
        if (busy) return;
        Context c = context.getApplicationContext();
        busy = true;
        cancelled = false;
        status = start;
        thread = new Thread(() -> {
            String result;
            try {
                result = work.run(c);
            } catch (Server.Failure f) {
                result = f.getMessage();
            } catch (IOException e) {
                result = offline(e);
            } catch (RuntimeException e) {
                Report.error("connection", e);
                result = "Something went wrong (" + e.getClass().getSimpleName() + "). Try again.";
            }
            waiting = null;
            status = result;
            Report.event("CONNECT", result);
            busy = false;
        }, "connect");
        thread.start();
    }
}
