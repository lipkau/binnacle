package net.lipkau.binnacle.shared;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Checksums and the rules for installing an update. Free of Android classes so it can be tested on a JVM. */
public final class Checks {
    private Checks() {}

    public static String sha256(File file) throws IOException {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[65536];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
        }
        return hex(digest.digest());
    }

    public static String sha256(byte[] bytes) {
        return hex(sha256().digest(bytes));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(String.format("%02x", b));
        return s.toString();
    }

    /** What the server says it offers, and what the downloaded file turned out to be. */
    public static final class Update {
        public String packageName;
        public long versionCode;
        public String versionName;
        public String sha256;
        public long size;
        public String certSha256;
        public String notes;
    }

    /**
     * Whether the server's release installs or updates the app {@code pkg}: this very app, newer than the installed
     * version, which is 0 if it isn't installed. A release of another package, such as the app.carprobe.dynavin that
     * Car Probe 2.0 replaced, is never offered.
     */
    public static boolean isUpdate(Update u, String pkg, long installedVersion) {
        return u != null && pkg.equals(u.packageName) && u.versionCode > installedVersion;
    }

    /**
     * Why a downloaded APK must not be installed as the app {@code pkg}, or null if it may. It must be exactly the file
     * the server described, this very app, newer than the installed one, and signed with the certificate of the running
     * app, {@code ownCert}. Android would refuse a wrong update anyway, but only after the user had been asked, and it
     * checks no certificate when the app isn't installed yet.
     */
    public static String updateProblem(Update offered, Update downloaded, String pkg, long installedVersion, String ownCert) {
        if (offered.sha256 == null || !offered.sha256.equals(downloaded.sha256) || offered.size != downloaded.size) {
            return "The download doesn't match its checksum. Try again.";
        }
        if (!pkg.equals(offered.packageName) || !pkg.equals(downloaded.packageName)) {
            return "The download is a different app.";
        }
        if (downloaded.versionCode != offered.versionCode) return "The download isn't the version the server described.";
        if (downloaded.versionCode <= installedVersion) return "The download isn't newer than the installed version.";
        if (ownCert == null || !ownCert.equals(downloaded.certSha256) || !ownCert.equals(offered.certSha256)) {
            return "The download is signed with a different key than this app.";
        }
        return null;
    }
}
