package net.lipkau.binnacle.shared;

import android.app.PendingIntent;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.IntFunction;

/** Checks a downloaded build of the running app, or of another one with the same key, and hands it to Android's installer, which asks the user. */
public final class Installer {
    private Installer() {}

    public static long installedVersion(Context c) {
        try {
            return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return Long.MAX_VALUE;
        }
    }

    /** The installed version of the app {@code pkg}, or 0 if it isn't installed. */
    public static long installedVersion(Context c, String pkg) {
        if (pkg.equals(c.getPackageName())) return installedVersion(c);
        try {
            return c.getPackageManager().getPackageInfo(pkg, 0).getLongVersionCode();
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    /** Why the downloaded APK must not be installed as the app {@code pkg}, or null if it may. */
    public static String problem(Context c, String pkg, Checks.Update offered, File apk) throws IOException {
        return Checks.updateProblem(offered, describe(c, apk), pkg, installedVersion(c, pkg), ownCertificate(c));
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

    private static String ownCertificate(Context c) {
        try {
            return certificate(c.getPackageManager().getPackageInfo(c.getPackageName(), PackageManager.GET_SIGNING_CERTIFICATES));
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private static String certificate(PackageInfo info) {
        if (info.signingInfo == null) return null;
        Signature[] signers = info.signingInfo.getApkContentsSigners();
        // Exactly one signer, like every build of both apps; anything else is not ours.
        return signers == null || signers.length != 1 ? null : Checks.sha256(signers[0].toByteArray());
    }

    /**
     * Hands a checked APK of the app {@code pkg} to Android's installer, which asks the user. {@code result} gets the
     * session's number and returns where the installer's answer goes; the installer fills it in, so its intent must be
     * mutable.
     */
    public static void commit(Context c, String pkg, File apk, IntFunction<PendingIntent> result) throws IOException {
        PackageInstaller installer = c.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params = new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(pkg);
        int id = installer.createSession(params);
        try (PackageInstaller.Session session = installer.openSession(id)) {
            try (InputStream in = new FileInputStream(apk); OutputStream out = session.openWrite("update.apk", 0, apk.length())) {
                byte[] buffer = new byte[65536];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                session.fsync(out);
            }
            session.commit(result.apply(id).getIntentSender());
        } catch (IOException | RuntimeException e) {
            installer.abandonSession(id);
            throw e;
        }
    }
}
