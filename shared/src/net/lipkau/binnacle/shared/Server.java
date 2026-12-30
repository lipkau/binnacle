package net.lipkau.binnacle.shared;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

import javax.net.ssl.HttpsURLConnection;

/**
 * The probe server. It can't send the unit anything on its own. Every request carries this car's credential, which
 * never goes into a report or the log.
 */
public final class Server {
    /** Where the releases of each app are. */
    public static final String PROBE = "/v1";
    public static final String LAUNCHER = "/v1/launcher";

    private static final String BASE = "https://probe.services.lipkau.net";
    private static final int CONNECT_MS = 15_000;
    private static final int READ_MS = 60_000;
    private static final int MAX_ANSWER = 64 * 1024;

    /**
     * A request that failed. {@code retry} says whether trying again later can help, and {@code onlyThisReport} whether
     * the server may still take another report.
     */
    public static class Failure extends IOException {
        public final boolean retry;
        public final boolean onlyThisReport;

        public Failure(String message, boolean retry) {
            this(message, retry, false);
        }

        public Failure(String message, boolean retry, boolean onlyThisReport) {
            super(message);
            this.retry = retry;
            this.onlyThisReport = onlyThisReport;
        }
    }

    /** The server doesn't know this car's credential, or doesn't accept it at the moment. */
    public static final class KeyRefused extends Failure {
        KeyRefused(String why) {
            super((why.isEmpty() || why.equals("unauthorized") ? "The server doesn't know this car." : why)
                    + " Connect again in step 1 of Car Probe.", false);
        }
    }

    private Server() {}

    /** The released version of the app at {@link #PROBE} or {@link #LAUNCHER}, or null if the server offers none. */
    public static Checks.Update update(String app, String key) throws IOException {
        HttpURLConnection http = open(app + "/update", key);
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
    public static void download(String app, Checks.Update u, File target, String key) throws IOException {
        HttpURLConnection http = open(app + "/apk/" + u.versionCode, key);
        try {
            int code = http.getResponseCode();
            if (code == 404) throw new Failure("The server doesn't offer this version any more. Check again.", false);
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

    public static HttpURLConnection open(String path, String key) throws IOException {
        if (key == null || key.isEmpty()) throw new Failure("Connect this car in step 1 of Car Probe first.", false);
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

    public static String answer(HttpURLConnection http, int code) throws IOException {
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

    public static JSONObject json(String answer) throws Failure {
        try {
            return new JSONObject(answer);
        } catch (JSONException e) {
            throw new Failure("The server's answer was not readable.", true);
        }
    }

    /** What the server says went wrong, or an empty text. */
    public static String detail(String answer) {
        try {
            return new JSONObject(answer).optString("error");
        } catch (JSONException e) {
            return "";
        }
    }

    public static Failure failure(int code, String answer) {
        String detail = detail(answer);
        switch (code) {
            case 401: return new KeyRefused(detail);
            case 400: return new Failure("The server refused the report" + (detail.isEmpty() ? "" : ": " + detail) + ".", false, true);
            case 409: return new Failure("The server has less of the report than expected.", true);
            case 413: return new Failure("The report is larger than the server accepts. Save it to USB instead.", false, true);
            case 429: return new Failure("The server is limiting requests (" + detail + "). Try again later.", false);
            case 503: return new Failure("The server is busy. Try again in a minute.", true);
            case 507: return new Failure("The server's report storage is full. Save to USB instead.", false);
            default:
                if (code >= 300 && code < 400) return new Failure("The server answered with a redirect, which this app doesn't follow.", false);
                return new Failure("The server answered " + code + (detail.isEmpty() ? "" : ": " + detail) + ".", code >= 500);
        }
    }
}
