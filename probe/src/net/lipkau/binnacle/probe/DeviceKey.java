package net.lipkau.binnacle.probe;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.regex.Pattern;

/** Reads the device key from a file on the USB stick. Free of Android classes so it can be tested on a JVM. */
final class DeviceKey {
    /** A key file holds one short line; anything bigger is some other file picked by mistake. */
    static final int MAX_FILE_BYTES = 512;
    static final int MIN_LENGTH = 16;
    static final int MAX_LENGTH = 128;
    private static final Pattern SHA256_HEX = Pattern.compile("[0-9a-fA-F]{64}");

    private DeviceKey() {}

    /** The file's first bytes: up to one more than {@link #MAX_FILE_BYTES}, so {@link #fromFile} can tell it is too big. */
    static byte[] head(InputStream in) throws IOException {
        byte[] buffer = new byte[MAX_FILE_BYTES + 1];
        int length = 0;
        int n;
        while (length < buffer.length && (n = in.read(buffer, length, buffer.length - length)) > 0) length += n;
        return Arrays.copyOf(buffer, length);
    }

    /** Why a file is not a key file, for the user. The message never repeats the file's content. */
    static final class NotAKey extends Exception {
        NotAKey(String message) {
            super(message);
        }
    }

    /** The key in a file's first bytes, trimmed, without a byte order mark or line ending. */
    static String fromFile(byte[] head) throws NotAKey {
        if (head.length > MAX_FILE_BYTES) {
            throw new NotAKey("The file is too large to be a key file. Pick device-key.txt.");
        }
        String text = new String(head, StandardCharsets.UTF_8);
        if (text.startsWith("\uFEFF")) text = text.substring(1);
        text = text.trim();
        if (text.isEmpty()) throw new NotAKey("The file is empty.");
        if (text.indexOf('\n') >= 0 || text.indexOf('\r') >= 0) {
            throw new NotAKey("The file has more than one line. Put only the key in it.");
        }
        if (SHA256_HEX.matcher(text).matches()) {
            throw new NotAKey("The file holds the key's SHA-256 hash. The hash belongs on the probe "
                    + "server, not in the car: put the key itself in the file.");
        }
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                throw new NotAKey("The key has a space in it. Put only the key in the file, without "
                        + "\"key:\" or other text.");
            }
            if (c < 0x21 || c > 0x7e) {
                throw new NotAKey("The file has characters a key doesn't have. Save it as plain text "
                        + "with only the key.");
            }
        }
        if (text.length() < MIN_LENGTH || text.length() > MAX_LENGTH) {
            throw new NotAKey("The file holds " + text.length() + " characters, which is not a device key ("
                    + MIN_LENGTH + " to " + MAX_LENGTH + ").");
        }
        return text;
    }
}
