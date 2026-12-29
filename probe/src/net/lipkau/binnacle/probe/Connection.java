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
    private static final int PASSPHRASE_ATTEMPTS = 3;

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

    static synchronized void cancel() {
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
                if (cancelled) return "Cancelled.";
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
                if (state.name.equals(Pairing.State.CONNECTED)) return connected(c, credential, "phone", true);
                if (!state.name.equals(Pairing.State.PENDING)) return state.message + " Connect again for a new code.";
                status = state.message.isEmpty() ? "Waiting for your approval on the phone…" : state.message;
            }
        });
    }

    /** Sends the passphrase once. It isn't kept. */
    static void byPassphrase(Context context, String passphrase) {
        run(context, "Sending the passphrase…", c -> {
            String credential = Pairing.newCredential();
            for (int attempt = 1; ; attempt++) {
                try {
                    // The same credential each time, so it doesn't matter if only the answer got lost.
                    Pairing.passphrase(credential, passphrase);
                    break;
                } catch (Server.Failure f) {
                    throw f;
                } catch (IOException e) {
                    if (attempt == PASSPHRASE_ATTEMPTS) throw e;
                }
            }
            return connected(c, credential, "passphrase", false);
        });
    }

    private static String connected(Context c, String credential, String how, boolean cancellable) {
        String old = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
        if (!adopt(c, credential, cancellable)) {
            Thread.interrupted(); // The tap on Cancel would stop this request too.
            try {
                Pairing.disconnect(credential);
            } catch (IOException e) {
                // Nobody has the credential any more, and the server drops an unused one by itself.
                Report.event("CONNECT", "cancelled connection not ended: " + e.getClass().getSimpleName());
            }
            return "Cancelled.";
        }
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
            return "The server allowed this car, but the connection broke before the last check. It is checked again before an upload or update.";
        }
        return "The server knows this car now.";
    }

    /**
     * Keeps the credential, unless the owner cancelled while the approval was on its way. It is written before anything
     * else can fail: the server accepts it already.
     */
    private static synchronized boolean adopt(Context c, String credential, boolean cancellable) {
        if (cancellable && cancelled) return false;
        Prefs.get(c).edit().putString(Prefs.DEVICE_KEY, credential).remove(Prefs.CONNECTION_PROBLEM).commit();
        waiting = null;
        return true;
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
            Uploader.schedule(c);
        }, "connect");
        thread.start();
    }
}
