package net.lipkau.binnacle.launcher;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads how the Dynavin writes down what it plays and the saved stations. What it can't read, it leaves out. */
final class Tuner {
    enum Band { FM, AM, DAB }

    /** What the unit writes instead of a station when there is none. */
    private static final List<String> NO_STATION = Arrays.asList("Radio", "Dab+", "NULL");
    private static final Pattern FREQUENCY = Pattern.compile("(\\d+(?:\\.\\d+)?)(M|K)HZ");
    private static final double FM_LOWEST = 87.5;
    private static final double FM_HIGHEST = 108;
    /**
     * Each saved station is a list of numbers (n) and texts itself, and its name is the first text. FM: kind of band,
     * steps of 0.1 MHz above 87.5, station code, name, level. DAB: six numbers, short name, long name, ensemble, its name.
     */
    private static final String FM_FIELDS = "nnntn";
    private static final String DAB_FIELDS = "nnnnnnttnt";

    /** Null when something else than the radio plays. */
    final Band band;
    /** The name, or else the frequency. Null when the unit names neither. */
    final String station;

    private Tuner(Band band, String station) {
        this.band = band;
        this.station = station;
    }

    /** From lines such as "Type: FM" and "Title: SRF 3". Null when the unit doesn't say what plays. */
    static Tuner parse(String mediaData) {
        String type = line(mediaData, "Type: ");
        if (type == null || type.equals("null")) return null;
        for (Band band : Band.values()) {
            // The title of anything else stays unread: during a call it is the caller.
            if (band.name().equalsIgnoreCase(type)) return new Tuner(band, station(line(mediaData, "Title: ")));
        }
        return new Tuner(null, null);
    }

    /** The names of the saved stations in their order, or nothing if any part of the list isn't as expected. */
    static List<String> favourites(Band band, String saved) {
        List<String> names = new ArrayList<>();
        String format = band == Band.FM ? FM_FIELDS : DAB_FIELDS;
        try {
            for (String entry : texts(saved)) {
                List<String> fields = texts(entry);
                if (fields.size() != format.length()) return Collections.emptyList();
                for (int i = 0; i < format.length(); i++) if (format.charAt(i) == 'n') Integer.parseInt(fields.get(i));
                String name = fields.get(format.indexOf('t')).trim();
                if (name.isEmpty() && band == Band.FM) name = megahertz(FM_LOWEST + Integer.parseInt(fields.get(1)) / 10.0);
                if (name != null && !name.isEmpty()) names.add(name);
            }
        } catch (IllegalArgumentException e) {
            return Collections.emptyList();
        }
        return names;
    }

    /** Splits texts that each follow their own length, written as eight hexadecimal digits. */
    private static List<String> texts(String joined) {
        List<String> texts = new ArrayList<>();
        int at = 0;
        while (joined != null && at < joined.length()) {
            int start = at + 8;
            if (start > joined.length()) throw new IllegalArgumentException("cut off");
            int length = Integer.parseInt(joined.substring(at, start), 16);
            if (length < 0 || length > joined.length() - start) throw new IllegalArgumentException("wrong length");
            at = start + length;
            texts.add(joined.substring(start, at));
        }
        return texts;
    }

    private static String line(String text, String key) {
        if (text == null) return null;
        for (String line : text.split("\n")) if (line.startsWith(key)) return line.substring(key.length()).trim();
        return null;
    }

    /** The band that the radio app has selected, or null. It counts AM in Europe and in America apart. */
    static Band selected(String uiType) {
        if (uiType == null) return null;
        switch (uiType) {
            case "1": return Band.FM;
            case "2":
            case "3": return Band.AM;
            case "4": return Band.DAB;
            default: return null;
        }
    }

    /** A name or frequency as the dashboard shows it, or null if it is neither. */
    static String station(String title) {
        if (title == null || title.isEmpty() || NO_STATION.contains(title)) return null;
        Matcher frequency = FREQUENCY.matcher(title);
        if (!frequency.matches()) return title;
        double value = Double.parseDouble(frequency.group(1));
        return frequency.group(2).equals("M") ? megahertz(value) : String.format(Locale.ROOT, "%.0f kHz", value);
    }

    /** Null outside the FM band: the unit writes 87.4 MHz while it is tuned to nothing. */
    private static String megahertz(double value) {
        String text = String.format(Locale.ROOT, "%.1f", value);
        double shown = Double.parseDouble(text);
        return shown < FM_LOWEST || shown > FM_HIGHEST ? null : text + " MHz";
    }
}
