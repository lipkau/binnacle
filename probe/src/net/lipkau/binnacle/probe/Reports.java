package net.lipkau.binnacle.probe;

import net.lipkau.binnacle.shared.Server;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;

/** Sends reports to the probe server. */
final class Reports {
    interface Progress {
        void bytes(long done, long total);
    }

    private Reports() {}

    /** Returns if the server accepts the device key. Asking for the update needs the key and transfers almost nothing. */
    static void checkKey(String key) throws IOException {
        Server.update(Server.PROBE, key);
    }

    /** Uploads one report and returns once the server confirmed it holds exactly this file. */
    static void upload(File zip, String sha256, String key, Progress progress) throws IOException {
        // The server refuses a wrong key without reading the report. While a large one is still being sent, that looks
        // like a lost connection.
        checkKey(key);
        try {
            put(zip, sha256, key, progress);
        } catch (Server.Failure f) {
            throw f;
        } catch (IOException e) {
            // The server answered a moment ago. A proxy that refuses a large report without reading it looks like this too.
            throw new Server.Failure("The connection broke while the report was being sent (" + e.getClass().getSimpleName()
                    + "). If this happens again, save it to USB instead.", true, true);
        }
    }

    private static void put(File zip, String sha256, String key, Progress progress) throws IOException {
        HttpURLConnection http = Server.open("/v1/reports/" + sha256, key);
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
            String answer = Server.answer(http, code);
            if (code != 200 && code != 201) throw Server.failure(code, answer);
            if (!sha256.equals(Server.json(answer).optString("sha256"))) {
                throw new Server.Failure("The server confirmed a different file. Try again.", true);
            }
        } finally {
            http.disconnect();
        }
    }
}
