package net.lipkau.binnacle.probe;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * Finds, checks and installs a newer Car Probe from the server. Android asks the user to confirm every install, and
 * the app starts one only when the user asked while parked. Nothing installs by itself.
 */
final class Updater {
    static final String ACTION_STATUS = "net.lipkau.binnacle.probe.INSTALL_STATUS";

    static volatile String status = "";
    static volatile Checks.Update offered;
    private static volatile boolean busy;

    private Updater() {}

    static boolean busy() {
        return busy;
    }

    static long installedVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return Long.MAX_VALUE;
        }
    }

    /** Asks the server for its release. Sets {@link #offered} when it is newer than this app. */
    static void check(Context context) {
        if (busy) return;
        Context c = context.getApplicationContext();
        busy = true;
        offered = null;
        status = "Asking the server…";
        new Thread(() -> {
            try {
                Checks.Update u = Server.update(Prefs.get(c).getString(Prefs.DEVICE_KEY, null));
                if (u == null || u.versionCode <= installedVersion(c)) {
                    status = "Car Probe is up to date.";
                } else {
                    offered = u;
                    status = "Version " + u.versionName + " is available (" + u.size / 1024 + " KB). " + u.notes;
                }
                Report.event("UPDATE", "checked: " + status);
            } catch (Server.Failure f) {
                status = f.getMessage();
            } catch (IOException | RuntimeException e) {
                status = "No connection to the server (" + e.getClass().getSimpleName() + "). Check the Wi-Fi.";
            } finally {
                busy = false;
            }
        }, "update").start();
    }

    /** Downloads the offered version, checks it and hands it to Android's installer, which asks the user. */
    static void install(Activity activity) {
        Checks.Update u = offered;
        if (busy || u == null) return;
        Context c = activity.getApplicationContext();
        busy = true;
        status = "Downloading " + u.versionName + "…";
        new Thread(() -> {
            File apk = new File(c.getCacheDir(), "update.apk");
            try {
                Server.download(u, apk, Prefs.get(c).getString(Prefs.DEVICE_KEY, null));
                String problem = Checks.updateProblem(u, describe(c, apk), installedVersion(c), ownCertificate(c));
                if (problem != null) {
                    status = problem;
                    Report.event("UPDATE", "refused " + u.versionName + ": " + problem);
                    return;
                }
                status = "Checked. Confirm the installation on the screen.";
                Report.event("UPDATE", "installing " + u.versionName + " (" + u.versionCode + ")");
                commit(c, apk);
            } catch (Server.Failure f) {
                status = f.getMessage();
            } catch (IOException | RuntimeException e) {
                status = "The update failed: " + e.getMessage();
                Report.error("update", e);
            } finally {
                apk.delete();
                busy = false;
            }
        }, "update").start();
    }

    private static Checks.Update describe(Context c, File apk) throws IOException {
        Checks.Update d = new Checks.Update();
        d.sha256 = Checks.sha256(apk);
        d.size = apk.length();
        PackageInfo info = c.getPackageManager().getPackageArchiveInfo(apk.getPath(), PackageManager.GET_SIGNING_CERTIFICATES);
        if (info != null) {
            d.packageName = info.packageName;
            d.versionCode = info.getLongVersionCode();
            d.certSha256 = certificate(info);
        }
        return d;
    }

    static String ownCertificate(Context c) {
        try {
            return certificate(c.getPackageManager().getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES));
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private static String certificate(PackageInfo info) {
        if (info.signingInfo == null) return null;
        Signature[] signers = info.signingInfo.getApkContentsSigners();
        // Exactly one signer, like every Car Probe; anything else is not ours.
        return signers == null || signers.length != 1 ? null : Checks.sha256(signers[0].toByteArray());
    }

    private static void commit(Context c, File apk) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(Checks.PACKAGE);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("car-probe.apk", 0, apk.length())) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                session.fsync(out);
            }
            // The installer fills in the result, so the intent must stay mutable. It comes back to MainActivity.
            int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
            Intent result = new Intent(c, MainActivity.class).setAction(ACTION_STATUS);
            session.commit(PendingIntent.getActivity(c, id, result, flags).getIntentSender());
        } catch (IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        }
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
