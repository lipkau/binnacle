package app.carprobe.dynavin;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Keeps personal identifiers and positions out of the report. Free of Android classes so it can be tested on a JVM. */
final class Redact {
    private static final Pattern MAC = Pattern.compile("(?i)\\b(?:[0-9a-f]{2}[:-]){4}([0-9a-f]{2})[:-]([0-9a-f]{2})\\b");
    private static final Pattern PHONE = Pattern.compile("(?<![\\w.])\\+?\\(?\\d[\\d ()/-]{6,}\\d(?![\\w.])");
    private static final Pattern SENSITIVE_KEY = Pattern.compile(
            "(?i)(serial|imei|imsi|meid|iccid|android_?id|passw|psk|token|secret|ssid|mac_?addr|bt_?addr|"
                    + "address|contact|account|e?mail|sms|mms|phone_?number|msisdn|caller|callee|incoming_?number|dial|body|message|msg|peer|display_?name)");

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

    static boolean sensitiveKey(String key) {
        return key != null && SENSITIVE_KEY.matcher(key).find();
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
        return sensitiveKey(key) || locationKey(key) ? "<redacted>" : text(value);
    }
}
