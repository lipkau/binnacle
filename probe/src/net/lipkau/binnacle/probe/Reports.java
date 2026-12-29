package net.lipkau.binnacle.probe;

import net.lipkau.binnacle.shared.Server;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;

/** Sends reports to the probe server. */
final class Reports {
    interface Progress {
        /** A {@link Server.Failure} ends the upload. */
        void bytes(long done, long total) throws IOException;
    }

    private static volatile HttpURLConnection sending;

    private Reports() {}

    /** Closes the connection of a running upload, so that it fails now instead of when the network gives up. */
    static void abort() {
        HttpURLConnection http = sending;
        if (http != null) http.disconnect();
    }

    /** Returns if the server accepts the credential. Asking for the update needs it and transfers almost nothing. */
    static void checkKey(String key) throws IOException {
        Server.update(Server.PROBE, key);
    }

    /** What the server already has of a report: all of it, or the first part of an interrupted upload. */
    static final class Held {
        final long bytes;
        final boolean complete;

        Held(long bytes, boolean complete) {
            this.bytes = bytes;
            this.complete = complete;
        }
    }

    /**
     * Asks how much of the report the server has. This also checks the credential: the server refuses a wrong one without
     * reading the report, which looks like a lost connection while a large one is still being sent.
     */
    static Held held(String sha256, String key) throws IOException {
        checkKey(key);
        HttpURLConnection http = Server.open("/v1/reports/" + sha256, key);
        try {
            int code = http.getResponseCode();
            String answer = Server.answer(http, code);
            // A server before 1.2 can't continue an upload and takes only whole reports.
            if (code == 404 || code == 405) return new Held(0, false);
            if (code != 200) throw Server.failure(code, answer);
            JSONObject j = Server.json(answer);
            return new Held(j.optLong("received"), j.optBoolean("complete"));
        } finally {
            http.disconnect();
        }
    }

    /** Uploads the report from {@code offset} on and returns once the server confirmed it holds exactly this file. */
    static void upload(File zip, String sha256, String key, long offset, Progress progress) throws IOException {
        try {
            put(zip, sha256, key, offset, progress);
        } catch (Server.Failure f) {
            throw f;
        } catch (IOException e) {
            // The server answered a moment ago. A proxy that refuses a large report without reading it looks like this too.
            throw new Server.Failure("The connection broke while the report was being sent (" + e.getClass().getSimpleName()
                    + "). If this happens again, save it to USB instead.", true, true);
        }
    }

    private static void put(File zip, String sha256, String key, long offset, Progress progress) throws IOException {
        HttpURLConnection http = Server.open("/v1/reports/" + sha256, key);
        sending = http;
        try {
            http.setRequestMethod("PUT");
            http.setDoOutput(true);
            long total = zip.length();
            http.setFixedLengthStreamingMode(total - offset);
            if (offset > 0) http.setRequestProperty("Content-Range", "bytes " + offset + "-" + (total - 1) + "/" + total);
            http.setRequestProperty("Content-Type", "application/zip");
            long done = offset;
            progress.bytes(done, total);
            byte[] buffer = new byte[65536];
            try (FileInputStream in = new FileInputStream(zip); OutputStream out = http.getOutputStream()) {
                in.getChannel().position(offset);
                int n;
                while ((n = in.read(buffer)) > 0) {
                    out.write(buffer, 0, n);
                    done += n;
                    progress.bytes(done, total);
                }
            }
            int code = http.getResponseCode();
            String answer = Server.answer(http, code);
            if (code != 200 && code != 201) throw Server.failure(code, answer);
            if (!sha256.equals(Server.json(answer).optString("sha256"))) {
                throw new Server.Failure("The server confirmed a different file. Try again.", true);
            }
        } finally {
            sending = null;
            http.disconnect();
        }
    }
}
