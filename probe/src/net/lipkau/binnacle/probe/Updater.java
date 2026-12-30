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
 * Finds, checks and installs a newer Car Probe or the launcher from the server. Android asks the user to confirm every
 * install, and the app starts one only when the user asked while parked, because it needs a confirmation on the screen,
 * and installing Car Probe closes the app and interrupts a recording. Looking for a version and downloading it change
 * nothing, so they need only a tap. The two apps share no state, file or installer answer, so neither can be taken for
 * the other.
 */
final class Updater {
    static final Updater PROBE = new Updater("Car Probe", "net.lipkau.binnacle.probe", Server.PROBE, "update.apk",
            "net.lipkau.binnacle.probe.INSTALL_STATUS", "Car Probe is up to date.", "Car Probe is up to date.",
            "Installing it closes Car Probe. The recording goes on afterwards if notification access is still allowed.");
    /** The launcher updates itself once it is installed; this is how it gets onto the unit. */
    static final Updater LAUNCHER = new Updater("Launcher", "net.lipkau.binnacle.launcher", Server.LAUNCHER, "launcher.apk",
            "net.lipkau.binnacle.probe.LAUNCHER_INSTALL_STATUS", "The launcher is up to date.",
            "The server has no launcher to offer. Its software may be too old for that, or no launcher was released yet.",
            "Install it when you are parked.");

    final String pkg;
    volatile String status = "";
    volatile Checks.Update offered;
    /** The offered version, once it is downloaded and passed the checks. */
    volatile Checks.Update downloaded;
    private volatile boolean busy;

    private final String name;
    private final String server;
    private final String file;
    private final String action;
    private final String upToDate;
    private final String noRelease;
    private final String beforeInstall;

    private Updater(String name, String pkg, String server, String file, String action, String upToDate, String noRelease, String beforeInstall) {
        this.name = name;
        this.pkg = pkg;
        this.server = server;
        this.file = file;
        this.action = action;
        this.upToDate = upToDate;
        this.noRelease = noRelease;
        this.beforeInstall = beforeInstall;
    }

    boolean busy() {
        return busy;
    }

    /** Asks the server for its release. Sets {@link #offered} when it is newer than the installed version. */
    void check(Context context) {
        if (busy) return;
        Context c = context.getApplicationContext();
        busy = true;
        offered = null;
        downloaded = null;
        status = "Asking the server…";
        String key = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
        new Thread(() -> {
            try {
                Checks.Update u = Server.update(server, key);
                // A server from before the launcher answers 404 for it without looking at the credential.
                if (u != null || this == PROBE) Connection.accepted(c, key);
                if (Checks.isUpdate(u, pkg, Installer.installedVersion(c, pkg))) {
                    offered = u;
                    status = "Version " + u.versionName + " is available (" + u.size / 1024 + " KB). " + u.notes;
                } else {
                    status = u == null ? noRelease : !pkg.equals(u.packageName) ? "The server offers a different app." : upToDate;
                }
                Report.event("UPDATE", name + " checked: " + status);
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

    private File apk(Context c) {
        return new File(c.getCacheDir(), file);
    }

    /** Downloads the offered version and checks it. */
    void download(Context context) {
        Checks.Update u = offered;
        if (busy || u == null) return;
        Context c = context.getApplicationContext();
        busy = true;
        status = "Downloading " + u.versionName + "…";
        String key = Prefs.get(c).getString(Prefs.DEVICE_KEY, null);
        new Thread(() -> {
            try {
                Server.download(server, u, apk(c), key);
                if (!passes(c, u)) return;
                downloaded = u;
                status = "Version " + u.versionName + " is downloaded and checked. " + beforeInstall;
            } catch (Server.KeyRefused f) {
                status = Connection.refused(c, key, f);
            } catch (Server.Failure f) {
                status = f.getMessage();
            } catch (IOException e) {
                status = "The download was cut off (" + e.getMessage() + "). Check the Wi-Fi and download it again.";
                Report.error("update", e);
            } catch (RuntimeException e) {
                status = "The download failed: " + e.getMessage();
                Report.error("update", e);
            } finally {
                if (downloaded == null) apk(c).delete();
                busy = false;
            }
        }, "update").start();
    }

    private boolean passes(Context c, Checks.Update u) throws IOException {
        String problem = Installer.problem(c, pkg, u, apk(c));
        if (problem == null) return true;
        status = problem;
        Report.event("UPDATE", name + " refused " + u.versionName + ": " + problem);
        return false;
    }

    /** Hands the downloaded version to Android's installer, which asks the user. Needs no connection. */
    void install(Context context) {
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
                Report.event("UPDATE", name + " installing " + u.versionName + " (" + u.versionCode + ")");
                Installer.commit(c, pkg, apk(c), session -> answer(c, session));
            } catch (IOException | RuntimeException e) {
                downloaded = null;
                status = "The installation failed: " + e.getMessage();
                Report.error("update", e);
            } finally {
                busy = false;
            }
        }, "update").start();
    }

    /** Brings the installer's answer to {@link InstallReceiver}, which only this app and Android can reach. */
    private PendingIntent answer(Context c, int session) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(c, session, new Intent(c, InstallReceiver.class).setAction(action), flags);
    }

    /** Whose installation the intent has the installer's answer to, or null if it is another intent. */
    static Updater answered(Intent intent) {
        return PROBE.action.equals(intent.getAction()) ? PROBE : LAUNCHER.action.equals(intent.getAction()) ? LAUNCHER : null;
    }

    /** Shows Android's question, but only over Car Probe: whoever left it for another app may be driving by now. */
    void onAnswer(Context context, Intent intent) {
        int code = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            MainActivity screen = MainActivity.onScreen;
            if (screen != null) {
                screen.open(intent.getParcelableExtra(Intent.EXTRA_INTENT));
            } else {
                context.getPackageManager().getPackageInstaller()
                        .abandonSession(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0));
                status = "Not installed, because you left Car Probe. Tap install again.";
            }
            return;
        }
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        status = code == PackageInstaller.STATUS_SUCCESS ? "Installed."
                : code == PackageInstaller.STATUS_FAILURE_ABORTED || message == null ? "Not installed: cancelled."
                : "Not installed: " + message;
        Report.event("UPDATE", name + " installer status " + code + ": " + message);
    }

    /**
     * Drops an offer that is installed by now. The installer's answer may not arrive when Car Probe isn't on the
     * screen, and the launcher can update itself.
     */
    void forgetInstalled(Context c) {
        Checks.Update u = offered;
        if (busy || u == null || Checks.isUpdate(u, pkg, Installer.installedVersion(c, pkg))) return;
        offered = null;
        downloaded = null;
        status = "";
        apk(c).delete();
    }
}
