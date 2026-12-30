package net.lipkau.binnacle.probe;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps personal identifiers out of the report, and positions and places out of everything but the drive recording.
 * Free of Android classes so it can be tested on a JVM.
 */
final class Redact {
    /** Without word boundaries: Android's Bluetooth player puts the address right after "__ROOT__". */
    private static final Pattern MAC = Pattern.compile("(?i)(?:[0-9a-f]{2}[:-]){4}([0-9a-f]{2})[:-]([0-9a-f]{2})");
    private static final Pattern CALL_STATE = Pattern.compile("mState: (\\w+)");
    private static final Pattern CALL_OUTGOING = Pattern.compile("mOutgoing: (true|false)");
    private static final Pattern PHONE = Pattern.compile("(?<![\\w.])\\+?\\(?\\d[\\d ()/-]{6,}\\d(?![\\w.])");
    /** Keys whose values identify people, accounts or devices, whatever their type. */
    private static final Pattern PRIVATE_KEY = Pattern.compile(
            "(?i)(serial|imei|imsi|subscriber|meid|iccid|android_?id|passw|psk|token|secret|ssid|mac_?addr|bt_?addr|"
                    + "address|contact|account|e?mail|sms|mms|phone_?number|msisdn|caller|callee|incoming_?number|dial|peer|display_?name)");
    /**
     * Keys whose text may be a message, but whose numbers are often vehicle data, as in msg_VehicleSpeed or bodySpeed.
     * Outside a drive their values are hidden; during a drive their numbers are kept and their text is not.
     */
    private static final Pattern MESSAGE_KEY = Pattern.compile("(?i)(body|message|msg)");

    private static final Pattern COORDINATES = Pattern.compile(
            "(?<![\\d.])[+-]?\\d{1,3}\\.\\d{3,}\\s*[,;/ ]\\s*[+-]?\\d{1,3}\\.\\d{3,}");
    private static final Pattern NMEA = Pattern.compile("\\$[A-Z]{5},[^\\s\"]*");
    private static final Pattern GEO_URI = Pattern.compile("(?i)\\b(?:geo|google\\.navigation):[^\\s\"]*");
    private static final Pattern INLINE_POSITION = Pattern.compile(
            "(?i)(?<![a-z])(\"?(?:lat|lng|lon|latitude|longitude)\"?\\s*[:=]\\s*)\"?[+-]?\\d+(?:\\.\\d+)?\"?");
    private static final Pattern INLINE_PLACE = Pattern.compile(
            "(?i)(\"\\w*(?:road|street|destination|city)\\w*\"\\s*:\\s*)\"[^\"]*\"");
    private static final Pattern WORD_BREAK = Pattern.compile("[^A-Za-z]+|(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    /** Whole words, so that velocity, capacity, platform and broadcast are not mistaken for a place. */
    private static final Set<String> LOCATION_WORDS = new HashSet<>(Arrays.asList(
            "lat", "lng", "lon", "latlng", "latlon", "gpslat", "gpslon", "gpslng", "geopoint", "nmea", "dest", "poi", "city", "cityname",
            "town", "village", "district", "place", "placename", "heading", "bearing", "altitude", "azimuth", "compass"));
    private static final Pattern LOCATION_PART = Pattern.compile("latitude|longitude|coordinate|street|destination|^road|(?<!b)road$");
    /** Whole words naming measurements that are legitimately large: odometers, positions, times. */
    private static final Set<String> MEASUREMENT_WORDS = new HashSet<>(Arrays.asList(
            "odo", "odometer", "mileage", "milage", "distance", "dist", "trip", "total", "alt", "pos", "position", "time",
            "timestamp", "stamp", "epoch", "utc", "date", "millis", "ms"));

    /** Keys that hold who is calling, such as Dynavin's DPhone_call_name and DPhone_call_number. */
    private static final Pattern CALLER_KEY = Pattern.compile("(?i)(phone|call).*(name|num)");
    /** What the unit stores about phones and calls can name a contact. */
    private static final Pattern PHONE_KEY = Pattern.compile("(?i)phone|call");
    private static final Pattern PLAIN = Pattern.compile("true|false|-?\\d{0,6}");
    /**
     * The caller as Car Probe 2.8 and earlier could write it in a drive: digits, or one of {@link DriveFilter}'s markers.
     */
    private static final Pattern OLD_CALLER = Pattern.compile(
            "(?m)^(\\d+\\tsetting/\\w+\\tDPhone_call_(?:name|number)\\t)(?!<(?:text|large|private|filled|empty)>$).+$");
    /** A number inside the caller's text, which had a line of its own. The word before it became part of the key. */
    private static final Pattern OLD_CALLER_PART = Pattern.compile("(?m)^\\d+\\tsetting/\\w+\\tDPhone_call_(?:name|number)\\..*\\n?");

    static final String HIDDEN = "<redacted>";
    static final String FILLED = "<filled>";
    static final String EMPTY = "<empty>";

    private Redact() {}

    static String mac(String s) {
        if (s == null) return null;
        Matcher m = MAC.matcher(s);
        return m.replaceAll("XX:XX:XX:XX:$1:$2");
    }

    static String text(String s) {
        if (s == null) return null;
        String t = NMEA.matcher(mac(s)).replaceAll("<nmea>");
        t = GEO_URI.matcher(t).replaceAll("<position>");
        t = INLINE_POSITION.matcher(t).replaceAll("$1<redacted>");
        t = INLINE_PLACE.matcher(t).replaceAll("$1<redacted>");
        t = COORDINATES.matcher(t).replaceAll("<coordinates>");
        return PHONE.matcher(t).replaceAll("<number>");
    }

    /** Only the state and direction of a Bluetooth call, because Android's own description of it includes the number. */
    static String call(String description) {
        Matcher state = CALL_STATE.matcher(description);
        Matcher outgoing = CALL_OUTGOING.matcher(description);
        return "state=" + (state.find() ? state.group(1) : "unknown")
                + " direction=" + (!outgoing.find() ? "unknown" : outgoing.group(1).equals("true") ? "outgoing" : "incoming");
    }

    /** True for keys whose values must stay out of every part of the report. */
    static boolean privateKey(String key) {
        return key != null && PRIVATE_KEY.matcher(key).find();
    }

    /** True for keys whose values name a caller, however short: "110" is a number too. */
    static boolean callerKey(String key) {
        return key != null && CALLER_KEY.matcher(key).find();
    }

    /** All that a report may say about the value of a {@link #callerKey}. */
    static String filled(Object value) {
        return value == null || value.toString().trim().isEmpty() ? EMPTY : FILLED;
    }

    /** One of the unit's settings, as the scan and the timeline may show it. */
    static String setting(String key, String value) {
        if (callerKey(key)) return filled(value);
        if (value != null && PHONE_KEY.matcher(key).find() && !PLAIN.matcher(value).matches()) return "<text>";
        return value(key, value);
    }

    /** Takes the caller out of a drive that an earlier version recorded. */
    static String oldCaller(String drive) {
        return OLD_CALLER.matcher(OLD_CALLER_PART.matcher(drive).replaceAll("")).replaceAll("$1" + FILLED);
    }

    /** True for keys whose text may be a message; see {@link #MESSAGE_KEY}. */
    static boolean messageKey(String key) {
        return key != null && MESSAGE_KEY.matcher(key).find();
    }

    static boolean sensitiveKey(String key) {
        return privateKey(key) || callerKey(key) || messageKey(key);
    }

    /** True for keys such as odometer, gpsLat or eventTimestamp, whose values may be large numbers but no phone number. */
    static boolean measurementKey(String key) {
        if (key == null) return false;
        if (locationKey(key)) return true;
        for (String part : WORD_BREAK.split(key)) {
            if (MEASUREMENT_WORDS.contains(part.toLowerCase(Locale.ROOT))) return true;
        }
        return false;
    }

    /** True for names such as gps_lat, curLongitude, roadName or destCity. */
    static boolean locationKey(String key) {
        if (key == null) return false;
        for (String part : WORD_BREAK.split(key)) {
            String word = part.toLowerCase(Locale.ROOT);
            if (LOCATION_WORDS.contains(word) || LOCATION_PART.matcher(word).find()) return true;
        }
        return false;
    }

    static String value(String key, String value) {
        return sensitiveKey(key) || locationKey(key) ? HIDDEN : text(value);
    }
}
