package net.lipkau.binnacle.probe;

import android.util.Base64;

import net.lipkau.binnacle.shared.Server;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

/**
 * The requests that connect this car to the probe server. The unit makes its own credential and sends it with each of
 * them; the server accepts it for anything else only after the owner approved it or sent the passphrase. So the server
 * never has to send one, and an answer that gets lost loses nothing.
 */
final class Pairing {
    /** What the owner needs to approve this car on a phone. */
    static final class Offer {
        final String code;
        /** Where to type the code. */
        final String page;
        /** The same page with the code filled in, for the QR code. */
        final String link;
        final long expiresInMs;
        final long intervalMs;

        Offer(String code, String page, String link, long expiresInMs, long intervalMs) {
            this.code = code;
            this.page = page;
            this.link = link;
            this.expiresInMs = expiresInMs;
            this.intervalMs = intervalMs;
        }
    }

    static final class State {
        static final String PENDING = "pending";
        static final String CONNECTED = "connected";

        final String name;
        final String message;

        State(String name, String message) {
            this.name = name;
            this.message = message;
        }
    }

    private Pairing() {}

    static String newCredential() {
        byte[] random = new byte[32];
        new SecureRandom().nextBytes(random);
        return Base64.encodeToString(random, Base64.URL_SAFE | Base64.NO_PADDING | Base64.NO_WRAP);
    }

    static Offer start(String credential) throws IOException {
        JSONObject j = Server.json(send("POST", "/v1/pairing", credential, null));
        Offer offer = new Offer(j.optString("code"), j.optString("page"), j.optString("link"), j.optLong("expiresIn") * 1000, j.optLong("interval") * 1000);
        if (offer.code.isEmpty() || !offer.link.startsWith("https://")) throw new Server.Failure("The server's answer was not readable.", true);
        return offer;
    }

    static State state(String credential) throws IOException {
        JSONObject j = Server.json(send("GET", "/v1/pairing", credential, null));
        return new State(j.optString("state"), j.optString("message"));
    }

    /** Returns if the passphrase is right; the credential is valid from then on. */
    static void passphrase(String credential, String passphrase) throws IOException {
        try {
            send("POST", "/v1/passphrase", credential, new JSONObject().put("passphrase", passphrase));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static void disconnect(String credential) throws IOException {
        send("DELETE", "/v1/credential", credential, null);
    }

    private static String send(String method, String path, String credential, JSONObject body) throws IOException {
        HttpURLConnection http = Server.open(path, credential);
        try {
            http.setRequestMethod(method);
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                http.setRequestProperty("Content-Type", "application/json");
                http.setDoOutput(true);
                http.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = http.getOutputStream()) {
                    out.write(bytes);
                }
            }
            int code = http.getResponseCode();
            String answer = Server.answer(http, code);
            if (code >= 200 && code < 300) return answer;
            String detail = Server.detail(answer);
            if (!detail.isEmpty()) throw new Server.Failure(detail, code >= 500);
            if (code == 404 || code == 405) throw new Server.Failure("The server is too old for this. Update it first.", false);
            throw Server.failure(code, answer);
        } finally {
            http.disconnect();
        }
    }
}
