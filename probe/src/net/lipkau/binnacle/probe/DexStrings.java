package net.lipkau.binnacle.probe;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.Enumeration;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** Reads the string table of an APK's DEX files. Free of Android classes so it can be tested on a JVM. */
final class DexStrings {
    private static final long MAX_DEX_BYTES = 32L * 1024 * 1024;
    /** Strings kept per APK. A large app has millions; only the interesting ones are kept, and only this many. */
    static final int MAX_KEPT = 50_000;
    private static final Pattern DEX_ENTRY = Pattern.compile("classes\\d*\\.dex");
    private static final Pattern DOTTED = Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+){2,}");
    private static final Pattern PLATFORM = Pattern.compile("(android|androidx|java|javax|kotlin|kotlinx|dalvik|org\\.w3c|org\\.xml|com\\.google)\\..*");
    private static final Pattern CONSTANT = Pattern.compile("[A-Z][A-Z0-9_]{2,}");
    private static final Pattern USEFUL = Pattern.compile(
            "(?i)(speed|\\brpm|fuel|consum|mileage|odometer|\\btrip|vehicle|\\bobd|canlog|action|intent|broadcast|radio|tuner|\\bdab|\\brds|freq|preset|station|\\bmcu|canbus|canbox|zlink|"
                    + "carplay|androidauto|bluetooth|cluster|meter|instrument|kombi|navi|maneuver|guidance|\\bipc|uart|ttys|serial|\\bhfp|a2dp|avrcp|steering|\\bswc|keycode|aidl|binder|/dev/|\\bmic|\\baec|echo|noise|\\bwbs|msbc|\\bsco\\b|gain|"
                    + "content://|persist\\.|\\bsys\\.|\\bro\\.)");

    private DexStrings() {}

    /** The strings of an APK that pass {@code keep}, at most {@link #MAX_KEPT}. One DEX file is in memory at a time. */
    static Set<String> fromApk(String path, java.util.function.Predicate<String> keep) throws IOException {
        Set<String> out = new TreeSet<>();
        try (ZipFile zip = new ZipFile(path)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (!DEX_ENTRY.matcher(entry.getName()).matches() || entry.getSize() > MAX_DEX_BYTES) continue;
                try (InputStream in = zip.getInputStream(entry)) {
                    read(readAll(in, entry.getSize()), out, keep, MAX_KEPT);
                }
                if (out.size() >= MAX_KEPT) break;
            }
        }
        return out;
    }

    /** Adds every printable ASCII string in a DEX file to {@code out}; malformed input adds nothing further. */
    static void read(byte[] dex, Set<String> out) {
        read(dex, out, s -> true, Integer.MAX_VALUE);
    }

    /** Adds the printable ASCII strings that pass {@code keep}, until {@code out} holds {@code limit}. */
    static void read(byte[] dex, Set<String> out, java.util.function.Predicate<String> keep, int limit) {
        if (dex.length < 0x70 || dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x') return;
        long count = u32(dex, 0x38);
        long offset = u32(dex, 0x3C);
        if (offset + count * 4 > dex.length) return;
        for (int i = 0; i < count && out.size() < limit; i++) {
            long pos = u32(dex, (int) offset + i * 4);
            if (pos >= dex.length) continue;
            int p = (int) pos;
            while (p < dex.length && (dex[p] & 0x80) != 0) p++; // skip the uleb128 length
            p++;
            int start = p;
            boolean ascii = true;
            while (p < dex.length && dex[p] != 0) {
                if (dex[p] < 0x20) ascii = false;
                p++;
            }
            int len = p - start;
            if (!ascii || len < 4 || len > 200) continue;
            String s = new String(dex, start, len, java.nio.charset.StandardCharsets.US_ASCII);
            if (keep.test(s)) out.add(s);
        }
    }

    static boolean useful(String s) {
        return USEFUL.matcher(s).find();
    }

    /** True for strings shaped like a vendor broadcast action, such as com.vendor.radio.FREQ_CHANGED. */
    static boolean actionCandidate(String s) {
        if (s.length() > 120 || !DOTTED.matcher(s).matches() || PLATFORM.matcher(s).matches()) return false;
        String last = s.substring(s.lastIndexOf('.') + 1);
        return CONSTANT.matcher(last).matches() || s.contains(".action.") || s.contains(".intent.");
    }

    private static long u32(byte[] b, int o) {
        return (b[o] & 0xFFL) | (b[o + 1] & 0xFFL) << 8 | (b[o + 2] & 0xFFL) << 16 | (b[o + 3] & 0xFFL) << 24;
    }

    private static byte[] readAll(InputStream in, long size) throws IOException {
        // Sized up front where the zip says how big the entry is, so the buffer is not copied while it grows.
        ByteArrayOutputStream out = new ByteArrayOutputStream(size > 0 && size <= MAX_DEX_BYTES ? (int) size : 65536);
        byte[] buf = new byte[65536];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }
}
