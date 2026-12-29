package net.lipkau.binnacle.probe;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.Installer;
import net.lipkau.binnacle.shared.Server;

import java.io.File;
import java.io.IOException;

/**
 * Finds, checks and installs a newer Car Probe from the server. Android asks the user to confirm every install, and
 * the app starts one only when the user asked while parked, because installing closes the app and stops a recording.
 * Looking for a version and downloading it change nothing, so they need only a tap.
 */
final class Updater {
    static final String ACTION_STATUS = "net.lipkau.binnacle.probe.INSTALL_STATUS";

    static volatile String status = "";
    static volatile Checks.Update offered;
    /** The offered version, once it is downloaded and passed the checks. */
    static volatile Checks.Update downloaded;
    private static volatile boolean busy;

    private Updater() {}

    static boolean busy() {
        return busy;
    }

    /** Asks the server for its release. Sets {@link #offered} when it is newer than this app. */
    static void check(Context context) {
        if (busy) return;
        Context c = context.getApplicationContext();
        busy = true;
        offered = null;
        downloaded = null;
        status = "Asking the server…";
        String key = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
        new Thread(() -> {
            try {
                Checks.Update u = Server.update(Server.PROBE, key);
                Connection.accepted(c, key);
                if (!Checks.isUpdate(u, c.getPackageName(), Installer.installedVersion(c))) {
                    status = "Car Probe is up to date.";
                } else {
                    offered = u;
                    status = "Version " + u.versionName + " is available (" + u.size / 1024 + " KB). " + u.notes;
                }
                Report.event("UPDATE", "checked: " + status);
            } catch (Server.KeyRefused f) {
                status = Connection.refused(c, key, f);
            } catch (Server.Failure f) {
                status = f.getMessage();
            } catch (IOException | RuntimeException e) {
                status = "No connection to the server (" + e.getClass().getSimpleName() + "). Check the Wi-Fi.";
            } finally {
                busy = false;
            }
        }, "update").start();
    }

    private static File apk(Context c) {
        return new File(c.getCacheDir(), "update.apk");
    }

    /** Downloads the offered version and checks it. */
    static void download(Context context) {
        Checks.Update u = offered;
        if (busy || u == null) return;
        Context c = context.getApplicationContext();
        busy = true;
        status = "Downloading " + u.versionName + "…";
        String key = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
        new Thread(() -> {
            try {
                Server.download(Server.PROBE, u, apk(c), key);
                if (!passes(c, u)) return;
                downloaded = u;
                status = "Version " + u.versionName + " is downloaded and checked. Installing it closes Car Probe and stops the recording.";
            } catch (Server.KeyRefused f) {
                status = Connection.refused(c, key, f);
            } catch (Server.Failure f) {
                status = f.getMessage();
            } catch (IOException | RuntimeException e) {
                status = "The download failed: " + e.getMessage();
                Report.error("update", e);
            } finally {
                if (downloaded == null) apk(c).delete();
                busy = false;
            }
        }, "update").start();
    }

    private static boolean passes(Context c, Checks.Update u) throws IOException {
        String problem = Installer.problem(c, u, apk(c));
        if (problem == null) return true;
        status = problem;
        Report.event("UPDATE", "refused " + u.versionName + ": " + problem);
        return false;
    }

    /** Hands the downloaded version to Android's installer, which asks the user. Needs no connection. */
    static void install(Context context) {
        Checks.Update u = downloaded;
        if (busy || u == null) return;
        Context c = context.getApplicationContext();
        busy = true;
        status = "Checking " + u.versionName + "…";
        new Thread(() -> {
            try {
                // Again, because Android may have cleared the cache since the download.
                if (!passes(c, u)) {
                    downloaded = null;
                    return;
                }
                status = "Checked. Confirm the installation on the screen.";
                Report.event("UPDATE", "installing " + u.versionName + " (" + u.versionCode + ")");
                Installer.commit(c, apk(c), session -> answer(c, session));
            } catch (IOException | RuntimeException e) {
                downloaded = null;
                status = "The update failed: " + e.getMessage();
                Report.error("update", e);
            } finally {
                busy = false;
            }
        }, "update").start();
    }

    /** Brings the installer's answer back to MainActivity. */
    private static PendingIntent answer(Context c, int session) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getActivity(c, session, new Intent(c, MainActivity.class).setAction(ACTION_STATUS), flags);
    }

    /** Called with the installer's answer. Returns the confirmation screen to show, if Android wants the user's OK. */
    static Intent onStatus(Intent intent) {
        int code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) return intent.getParcelableExtra(Intent.EXTRA_INTENT);
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        status = code == PackageInstaller.STATUS_SUCCESS ? "Installed." : "Not installed: " + (message == null ? "cancelled" : message);
        Report.event("UPDATE", "installer status " + code + ": " + message);
        return null;
    }
}
