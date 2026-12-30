package net.lipkau.binnacle.probe;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reduces values seen during a drive to numbers with their units, as raw as the unit sends them. Positions are kept:
 * the owner agreed to that. Text is not, because it can carry contacts, messages or place names.
 * Free of Android classes so it can be tested on a JVM.
 */
final class DriveFilter {
    static final String TEXT = "<text>";
    static final String PRIVATE = "<private>";
    static final String LARGE = "<large>";

    private static final int MAX_ARRAY = 64;
    private static final int TEXT_RUN = 5;
    /** Phone numbers have at least seven digits. Larger whole numbers are kept only under a measurement key. */
    private static final long MAX_NUMBER = 1_000_000;
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.\\-]{1,80}");
    private static final Pattern NUMBER = Pattern.compile(
            "(?i)\\s*([+-]?\\d{1,12}(?:[.,]\\d{1,12})?)\\s*(km/?h|kmh|mph|m/s|rpm|km|mi|m|l|l/h|l/100\\s?km|mpg|%|v|a|kw|hp|ps|bar|kpa|°?[cf])?\\s*");
    private static final Pattern PAIR = Pattern.compile(
            "(?:\"([A-Za-z_][A-Za-z0-9_]{0,39})\"\\s*:|(?<![\\w\"])([A-Za-z_][A-Za-z0-9_]{0,39})=)\\s*\"?([+-]?\\d{1,12}(?:\\.\\d{1,12})?)(?![\\w.])");
    private static final Pattern HEX = Pattern.compile("(?:[0-9A-Fa-f]{2}[ ,]?){3,64}");

    interface Sink {
        void put(String key, String value);
    }

    private DriveFilter() {}

    /** Passes one value on as numbers. Text is reported only as "there was text here". */
    static void collect(String key, Object value, Sink sink) {
        String name = KEY.matcher(key).matches() ? key : "<key>";
        if (Redact.privateKey(key)) {
            sink.put(name, PRIVATE);
        } else if (Redact.callerKey(key)) {
            sink.put(name, Redact.filled(value));
        } else if (value instanceof Boolean) {
            sink.put(name, value.toString());
        } else if (value instanceof Float) {
            sink.put(name, decimal(Float.toString((Float) value)));
        } else if (value instanceof Double) {
            sink.put(name, decimal(Double.toString((Double) value)));
        } else if (value instanceof Number) {
            sink.put(name, integer(((Number) value).longValue(), key));
        } else if (value instanceof CharSequence) {
            string(name, key, value.toString(), sink);
        } else if (value != null && value.getClass().isArray()) {
            sink.put(name, array(value, key));
        } else {
            sink.put(name, value == null ? "null" : "<object>");
        }
    }

    /** The decimal as the unit sent it, without rounding or an exponent. */
    private static String decimal(String javaText) {
        if (javaText.equals("NaN") || javaText.contains("Infinity")) return "none";
        return new BigDecimal(javaText).toPlainString();
    }

    private static String integer(long n, String key) {
        return (n >= MAX_NUMBER || n <= -MAX_NUMBER) && !Redact.measurementKey(key) ? LARGE : Long.toString(n);
    }

    private static String number(String s, String key) {
        String n = s.replace(',', '.');
        return n.indexOf('.') >= 0 ? n : integer(Long.parseLong(n), key);
    }

    private static void string(String name, String key, String s, Sink sink) {
        if (s.length() > 4000) {
            sink.put(name, TEXT);
            return;
        }
        Matcher plain = NUMBER.matcher(s);
        if (plain.matches()) {
            String number = number(plain.group(1), key);
            String unit = plain.group(2);
            // "62 mph" and "62 km/h" must not both become 62.
            sink.put(name, unit == null || number.equals(LARGE) ? number : number + " " + unit.replaceAll("\\s+", ""));
            return;
        }
        if (HEX.matcher(s).matches()) {
            String digits = s.replaceAll("[ ,]", "");
            int[] bytes = new int[digits.length() / 2];
            // Six bytes could be a Bluetooth or Wi-Fi address.
            if (digits.length() % 2 == 0 && bytes.length != 6) {
                for (int i = 0; i < bytes.length; i++) bytes[i] = Integer.parseInt(digits.substring(i * 2, i * 2 + 2), 16);
                sink.put(name, array(bytes, key));
                return;
            }
        }
        sink.put(name, TEXT);
        Matcher pairs = PAIR.matcher(s);
        while (pairs.find()) {
            String inner = pairs.group(1) != null ? pairs.group(1) : pairs.group(2);
            sink.put(name + "." + inner, Redact.privateKey(inner) || Redact.callerKey(inner) ? PRIVATE : number(pairs.group(3), inner));
        }
    }

    private static String array(Object array, String key) {
        int length = Array.getLength(array);
        StringBuilder s = new StringBuilder("[");
        int letters = 0;
        for (int i = 0; i < length; i++) {
            Object item = Array.get(array, i);
            if (!(item instanceof Number)) return item instanceof Boolean ? "<flags>" : TEXT;
            boolean isDecimal = item instanceof Float || item instanceof Double;
            long n = ((Number) item).longValue();
            // Raw data can carry text too: look for a run of letters, also when every second byte is zero.
            if (!isDecimal && (n >= 'A' && n <= 'Z' || n >= 'a' && n <= 'z')) letters++;
            else if (isDecimal || n != 0 && n != ' ' && n != '-' && n != '.') letters = 0;
            if (letters >= TEXT_RUN) return TEXT;
            if (i < MAX_ARRAY) s.append(i == 0 ? "" : ",").append(isDecimal ? decimal(item.toString()) : integer(n, key));
        }
        if (length > MAX_ARRAY) s.append(",...");
        return s.append(']').toString();
    }
}
