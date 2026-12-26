package net.lipkau.binnacle.probe;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

/**
 * The probe server: uploads reports and fetches updates, nothing else. The server can't send the unit anything on its
 * own. Every request carries the device key, which never goes into a report or the log.
 */
final class Server {
    static final String BASE = "https://probe.services.lipkau.net";
    private static final int CONNECT_MS = 15_000;
    private static final int READ_MS = 60_000;
    private static final int MAX_ANSWER = 64 * 1024;

    /**
     * A request that failed. {@code retry} says whether trying again later can help, and {@code onlyThisReport} whether
     * the server may still take another report.
     */
    static final class Failure extends IOException {
        final boolean retry;
        final boolean onlyThisReport;

        Failure(String message, boolean retry) {
            this(message, retry, false);
        }

        Failure(String message, boolean retry, boolean onlyThisReport) {
            super(message);
            this.retry = retry;
            this.onlyThisReport = onlyThisReport;
        }
    }

    interface Progress {
        void bytes(long done, long total);
    }

    private Server() {}

    /** Returns if the server accepts the device key. Asking for the update needs the key and transfers almost nothing. */
    static void checkKey(String key) throws IOException {
        update(key);
    }

    /** Uploads one report and returns once the server confirmed it holds exactly this file. */
    static void upload(File zip, String sha256, String key, Progress progress) throws IOException {
        // The server refuses a wrong key without reading the report. While a large one is still being sent, that looks
        // like a lost connection.
        checkKey(key);
        try {
            put(zip, sha256, key, progress);
        } catch (Failure f) {
            throw f;
        } catch (IOException e) {
            // The server answered a moment ago. A proxy that refuses a large report without reading it looks like this too.
            throw new Failure("The connection broke while the report was being sent (" + e.getClass().getSimpleName()
                    + "). If this happens again, save it to USB instead.", true, true);
        }
    }

    private static void put(File zip, String sha256, String key, Progress progress) throws IOException {
        HttpURLConnection http = open("/v1/reports/" + sha256, key);
        try {
            http.setRequestMethod("PUT");
            http.setDoOutput(true);
            http.setFixedLengthStreamingMode(zip.length());
            http.setRequestProperty("Content-Type", "application/zip");
            long done = 0;
            byte[] buffer = new byte[65536];
            try (InputStream in = new FileInputStream(zip); OutputStream out = http.getOutputStream()) {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    done += n;
                    progress.bytes(done, zip.length());
                }
            }
            int code = http.getResponseCode();
            String answer = answer(http, code);
            if (code != 200 && code != 201) throw failure(code, answer);
            if (!sha256.equals(json(answer).optString("sha256"))) {
                throw new Failure("The server confirmed a different file. Try again.", true);
            }
        } finally {
            http.disconnect();
        }
    }

    /** The released version, or null if the server offers none. */
    static Checks.Update update(String key) throws IOException {
        HttpURLConnection http = open("/v1/update", key);
        try {
            int code = http.getResponseCode();
            String answer = answer(http, code);
            if (code == 404) return null;
            if (code != 200) throw failure(code, answer);
            JSONObject j = json(answer);
            Checks.Update u = new Checks.Update();
            u.packageName = j.optString("package");
            u.versionCode = j.optLong("versionCode");
            u.versionName = j.optString("versionName");
            u.sha256 = j.optString("sha256");
            u.size = j.optLong("size");
            u.certSha256 = j.optString("certSha256");
            u.notes = j.optString("notes");
            return u;
        } finally {
            http.disconnect();
        }
    }

    /** Downloads the released APK to {@code target}, refusing anything larger than announced. */
    static void download(Checks.Update u, File target, String key) throws IOException {
        HttpURLConnection http = open("/v1/apk/" + u.versionCode, key);
        try {
            int code = http.getResponseCode();
            if (code != 200) throw failure(code, answer(http, code));
            long total = 0;
            byte[] buffer = new byte[65536];
            try (InputStream in = http.getInputStream(); OutputStream out = new FileOutputStream(target)) {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    total += n;
                    if (total > u.size) throw new Failure("The download is larger than announced.", false);
                    out.write(buffer, 0, n);
                }
            }
        } finally {
            http.disconnect();
        }
    }

    private static HttpURLConnection open(String path, String key) throws IOException {
        if (key == null || key.isEmpty()) throw new Failure("Enter the device key first.", false);
        HttpURLConnection http = (HttpURLConnection) new URL(BASE + path).openConnection();
        if (!(http instanceof HttpsURLConnection)) throw new Failure("Refusing a connection without HTTPS.", false);
        // A redirect could lead anywhere, with the key attached.
        http.setInstanceFollowRedirects(false);
        http.setConnectTimeout(CONNECT_MS);
        http.setReadTimeout(READ_MS);
        http.setUseCaches(false);
        http.setRequestProperty("Authorization", "Bearer " + key);
        return http;
    }

    private static String answer(HttpURLConnection http, int code) throws IOException {
        InputStream in = code >= 400 ? http.getErrorStream() : http.getInputStream();
        if (in == null) return "";
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream body = in) {
            byte[] buffer = new byte[4096];
            int n;
            while ((n = body.read(buffer)) > 0 && out.size() < MAX_ANSWER) out.write(buffer, 0, n);
        }
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }

    private static JSONObject json(String answer) throws Failure {
        try {
            return new JSONObject(answer);
        } catch (JSONException e) {
            throw new Failure("The server's answer was not readable.", true);
        }
    }

    private static Failure failure(int code, String answer) {
        String detail;
        try {
            detail = new JSONObject(answer).optString("error");
        } catch (JSONException e) {
            detail = "";
        }
        switch (code) {
            case 401: return new Failure("The server doesn't accept this device key. Check it in step 13.", false);
            case 400: return new Failure("The server refused the report" + (detail.isEmpty() ? "" : ": " + detail) + ".", false, true);
            case 413: return new Failure("The report is larger than the server accepts. Save it to USB instead.", false, true);
            case 429: return new Failure("The server is limiting requests (" + detail + "). Try again later.", false);
            case 503: return new Failure("The server is busy. Try again in a minute.", true);
            case 507: return new Failure("The server's report storage is full. Save to USB instead.", false);
            default:
                if (code >= 300 && code < 400) return new Failure("The server answered with a redirect, which Car Probe doesn't follow.", false);
                return new Failure("The server answered " + code + (detail.isEmpty() ? "" : ": " + detail) + ".", code >= 500);
        }
    }
}
