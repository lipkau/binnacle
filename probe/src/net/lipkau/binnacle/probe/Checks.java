package net.lipkau.binnacle.probe;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Checksums and the rules for installing an update. Free of Android classes so it can be tested on a JVM. */
final class Checks {
    static final String PACKAGE = "net.lipkau.binnacle.probe";

    private Checks() {}

    static String sha256(File file) throws IOException {
        MessageDigest digest = sha256();
        byte[] buffer = new byte[65536];
        try (InputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buffer)) > 0) digest.update(buffer, 0, n);
        }
        return hex(digest.digest());
    }

    static String sha256(byte[] bytes) {
        return hex(sha256().digest(bytes));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder s = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) s.append(String.format("%02x", b));
        return s.toString();
    }

    /** What the server says it offers, and what the downloaded file turned out to be. */
    static final class Update {
        String packageName;
        long versionCode;
        String versionName;
        String sha256;
        long size;
        String certSha256;
        String notes;
    }

    /**
     * Whether the server's release updates this app: Car Probe itself, newer than the installed version. A release of
     * another package, such as the app.carprobe.dynavin that 2.0 replaced, is never offered.
     */
    static boolean isUpdate(Update u, long installedVersion) {
        return u != null && PACKAGE.equals(u.packageName) && u.versionCode > installedVersion;
    }

    /**
     * Why a downloaded APK must not be installed, or null if it may. It must be exactly the file the server described,
     * Car Probe itself, newer than the installed one, and signed with the installed app's certificate; Android would
     * refuse anything else anyway, but only after the user had been asked.
     */
    static String updateProblem(Update offered, Update downloaded, long installedVersion, String installedCert) {
        if (offered.sha256 == null || !offered.sha256.equals(downloaded.sha256) || offered.size != downloaded.size) {
            return "The download doesn't match its checksum. Try again.";
        }
        if (!PACKAGE.equals(offered.packageName) || !PACKAGE.equals(downloaded.packageName)) {
            return "The download isn't Car Probe.";
        }
        if (downloaded.versionCode != offered.versionCode) return "The download isn't the version the server described.";
        if (downloaded.versionCode <= installedVersion) return "The download isn't newer than the installed version.";
        if (installedCert == null || !installedCert.equals(downloaded.certSha256) || !installedCert.equals(offered.certSha256)) {
            return "The download is signed with a different key, so Android would refuse it.";
        }
        return null;
    }
}
