package net.lipkau.binnacle.probe;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * The unit's hardware as the kernel shows it, and the summary of what an ordinary app could use directly.
 *
 * <p>Nothing here opens a device node. The MCU and CAN-box serial port is shared with Dynavin's own service: reading
 * it would take bytes meant for that service, and could stop the unit from working. File.canRead and canWrite ask the
 * kernel through access(2), which opens nothing. Under /sys only small, named attribute files are read, and only when
 * they are regular files; nothing is ever written. Free of Android classes so it can be tested on a JVM.
 */
final class Hardware {
    private static final Pattern VIDEO = Pattern.compile("video\\d+|v4l-subdev\\d+|media\\d+");
    private static final Pattern SERIAL = Pattern.compile("tty(S|MT|HS|HSL|AMA|SAC|USB|ACM|GS|mxc|SC|BT|WCH)\\d+");
    private static final Pattern HID = Pattern.compile("hidraw\\d+");
    private static final Pattern I2C = Pattern.compile("i2c-\\d+");
    private static final Pattern SPI = Pattern.compile("spidev\\d+(\\.\\d+)?");
    private static final Pattern CAN = Pattern.compile("v?can\\d*");
    private static final Pattern GPIO = Pattern.compile("gpiochip\\d+");
    private static final Pattern IIO = Pattern.compile("iio:device\\d+");
    private static final Pattern INPUT = Pattern.compile("event\\d+");
    /** Names head-unit vendors give their own drivers: the MCU link, the CAN box, the tuner, the video decoder, GPS. */
    private static final Pattern VENDOR = Pattern.compile(
            "(?i).*(mcu|canbox|canbus|carinfo|vehicle|radio|tuner|dvr|avm|cvbs|tvd|camera|backcar|reverse|gps|gnss|uart|serial).*");
    /** Checked by name when /dev can't be listed. */
    private static final String[] CANDIDATES = {
            "video0", "video1", "video2", "video3", "ttyS0", "ttyS1", "ttyS2", "ttyS3", "ttyS4", "ttyMT0", "ttyMT1", "ttyMT2",
            "ttyMT3", "ttyHS0", "ttyHS1", "ttyUSB0", "ttyACM0", "hidraw0", "hidraw1", "i2c-0", "i2c-1", "i2c-2", "spidev0.0",
            "can0", "gpiochip0", "stpgps", "gps"};
    /** Per class: attributes whose short text is kept, then attributes whose access alone is checked. */
    private static final String[][] CLASSES = {
            {"video4linux", "name index", ""},
            {"tty", "", ""},
            // Names of Bluetooth keyboards and the like can be personal; system.txt lists the inputs Android sees.
            {"input", "", ""},
            {"power_supply", "type", "online capacity"},
            {"thermal", "type", "temp"},
            {"backlight", "max_brightness", "brightness"},
            {"leds", "", "brightness"},
            {"iio", "name", ""},
            {"gpio", "label ngpio", ""},
            {"i2c-dev", "name", ""},
            {"net", "type", ""},
            {"extcon", "name", "state"},
            {"switch", "name", "state"},
            {"misc", "", ""},
            {"hidraw", "", ""},
            {"spidev", "", ""},
    };
    private static final int MAX_ENTRIES = 64;
    private static final int MAX_VALUE_BYTES = 128;
    /** ARPHRD_CAN in /sys/class/net/<name>/type. */
    static final String NET_TYPE_CAN = "280";

    private Hardware() {}

    /** What kind of device a /dev name is, or null for the ones that don't say anything about the car. */
    static String kind(String name) {
        if (VIDEO.matcher(name).matches()) return "video";
        if (SERIAL.matcher(name).matches()) return "serial";
        if (HID.matcher(name).matches()) return "hid";
        if (I2C.matcher(name).matches()) return "i2c";
        if (SPI.matcher(name).matches()) return "spi";
        if (CAN.matcher(name).matches()) return "can";
        if (GPIO.matcher(name).matches()) return "gpio";
        if (IIO.matcher(name).matches()) return "iio";
        if (VENDOR.matcher(name).matches()) return "vendor";
        return null;
    }

    static final class Node {
        final String path;
        final String kind;
        final boolean read;
        final boolean write;

        Node(String path, String kind, boolean read, boolean write) {
            this.path = path;
            this.kind = kind;
            this.read = read;
            this.write = write;
        }

        String access() {
            return (read ? "r" : "-") + (write ? "w" : "-");
        }
    }

    /** The device files under dev that matter to a car app, and whether this app may read or write each one. */
    static List<Node> nodes(File dev) {
        List<Node> out = new ArrayList<>();
        File[] top = dev.listFiles();
        if (top == null) {
            for (String name : CANDIDATES) {
                File f = new File(dev, name);
                if (f.exists()) out.add(node(f, kind(name)));
            }
        } else {
            for (File f : top) {
                String kind = kind(f.getName());
                if (kind != null && !f.isDirectory()) out.add(node(f, kind));
            }
        }
        File[] input = new File(dev, "input").listFiles();
        if (input != null) for (File f : input) if (INPUT.matcher(f.getName()).matches()) out.add(node(f, "input"));
        File[] buses = new File(dev, "bus/usb").listFiles();
        if (buses != null) {
            for (File bus : buses) {
                File[] devices = bus.listFiles();
                if (devices != null) for (File f : devices) out.add(node(f, "usb"));
            }
        }
        Collections.sort(out, (a, b) -> a.path.compareTo(b.path));
        return out;
    }

    private static Node node(File f, String kind) {
        // access(2) only: see the class comment for why nothing here may open a device file.
        return new Node(f.getPath(), kind, f.canRead(), f.canWrite());
    }

    static final class Entry {
        final String cls;
        final String name;
        /** The kernel driver behind it, from the device/driver link, or null. */
        final String driver;
        final Map<String, String> values = new LinkedHashMap<>();
        /** Attribute name to its access, as in {@link Node#access()}, for attributes whose value isn't read. */
        final Map<String, String> access = new LinkedHashMap<>();

        Entry(String cls, String name, String driver) {
            this.cls = cls;
            this.name = name;
            this.driver = driver;
        }

        String value(String attribute) {
            return values.get(attribute);
        }
    }

    static final class Classes {
        final Map<String, List<Entry>> entries = new LinkedHashMap<>();
        /** Classes that exist but couldn't be listed, and how many entries were left out of long ones. */
        final List<String> notes = new ArrayList<>();

        List<Entry> of(String cls) {
            List<Entry> list = entries.get(cls);
            return list == null ? Collections.<Entry>emptyList() : list;
        }
    }

    /** Reads the classes in {@link #CLASSES} under root, normally /sys/class. */
    static Classes classes(File root) {
        Classes out = new Classes();
        for (String[] spec : CLASSES) {
            String cls = spec[0];
            File dir = new File(root, cls);
            File[] children = dir.listFiles();
            if (children == null) {
                if (dir.exists()) out.notes.add(cls + ": not listable");
                continue;
            }
            Arrays.sort(children);
            List<Entry> list = new ArrayList<>();
            int skipped = 0;
            for (File child : children) {
                // tty also lists every virtual console and pseudo terminal; only real serial ports matter.
                if (cls.equals("tty") && !SERIAL.matcher(child.getName()).matches()) continue;
                if (list.size() >= MAX_ENTRIES) {
                    skipped++;
                    continue;
                }
                // A Bluetooth device's battery, for example, is named after its hardware address.
                Entry e = new Entry(cls, Redact.text(child.getName()), driver(child));
                for (String attribute : words(spec[1])) {
                    String v = readSmall(new File(child, attribute));
                    if (v != null) e.values.put(attribute, v);
                }
                for (String attribute : words(spec[2])) {
                    File f = new File(child, attribute);
                    if (f.exists()) e.access.put(attribute, (f.canRead() ? "r" : "-") + (f.canWrite() ? "w" : "-"));
                }
                list.add(e);
            }
            if (skipped > 0) out.notes.add(cls + ": " + skipped + " more not listed");
            out.entries.put(cls, list);
        }
        return out;
    }

    private static List<String> words(String s) {
        return s.isEmpty() ? Collections.<String>emptyList() : Arrays.asList(s.split(" "));
    }

    private static String driver(File entry) {
        File link = new File(entry, "device/driver");
        try {
            return link.exists() ? link.getCanonicalFile().getName() : null;
        } catch (IOException | SecurityException e) {
            return null;
        }
    }

    /** The first line of a small sysfs attribute, or null. Anything but a regular file stays unopened. */
    static String readSmall(File f) {
        if (!f.isFile()) return null;
        byte[] buffer = new byte[MAX_VALUE_BYTES];
        int n = 0;
        try (InputStream in = new FileInputStream(f)) {
            int r;
            while (n < buffer.length && (r = in.read(buffer, n, buffer.length - n)) > 0) n += r;
        } catch (IOException | SecurityException e) {
            return null;
        }
        String text = new String(buffer, 0, n, StandardCharsets.UTF_8).trim();
        int newline = text.indexOf('\n');
        return Redact.text(newline < 0 ? text : text.substring(0, newline));
    }

    static String describe(List<Node> nodes, Classes classes) {
        StringBuilder s = new StringBuilder("== Device files ==\n");
        s.append("access: r = this app may read it, w = may write it (access(2) only; none of them was opened)\n");
        if (nodes.isEmpty()) s.append("none found\n");
        for (Node n : nodes) s.append(n.access()).append('\t').append(n.kind).append('\t').append(n.path).append('\n');
        for (Map.Entry<String, List<Entry>> c : classes.entries.entrySet()) {
            s.append("\n== /sys/class/").append(c.getKey()).append(" ==\n");
            if (c.getValue().isEmpty()) s.append("empty\n");
            for (Entry e : c.getValue()) {
                s.append(e.name);
                if (e.driver != null) s.append(" driver=").append(e.driver);
                for (Map.Entry<String, String> v : e.values.entrySet()) s.append(' ').append(v.getKey()).append("='").append(v.getValue()).append('\'');
                for (Map.Entry<String, String> a : e.access.entrySet()) s.append(' ').append(a.getKey()).append(':').append(a.getValue());
                s.append('\n');
            }
        }
        if (!classes.notes.isEmpty()) s.append("\n== Notes ==\n").append(String.join("\n", classes.notes)).append('\n');
        return s.toString();
    }

    static String usbClass(int code) {
        switch (code) {
            case 0x00: return "per-interface";
            case 0x01: return "audio";
            case 0x02: return "cdc-comm";
            case 0x03: return "hid";
            case 0x05: return "physical";
            case 0x06: return "image";
            case 0x07: return "printer";
            case 0x08: return "mass-storage";
            case 0x09: return "hub";
            case 0x0a: return "cdc-data";
            case 0x0b: return "smart-card";
            case 0x0d: return "content-security";
            case 0x0e: return "video";
            case 0x0f: return "healthcare";
            case 0x10: return "audio-video";
            case 0xdc: return "diagnostic";
            case 0xe0: return "wireless";
            case 0xef: return "misc";
            case 0xfe: return "application";
            case 0xff: return "vendor";
            default: return "class" + code;
        }
    }

    /** GnssStatus constellation types. */
    static String constellation(int type) {
        switch (type) {
            case 1: return "GPS";
            case 2: return "SBAS";
            case 3: return "GLONASS";
            case 4: return "QZSS";
            case 5: return "BeiDou";
            case 6: return "Galileo";
            case 7: return "NavIC";
            default: return "type" + type;
        }
    }

    private static final double[][] BANDS = {
            {1575.42, 2}, {1561.098, 2}, {1602.0, 9}, {1227.60, 2}, {1246.0, 9}, {1176.45, 2}, {1207.14, 2}, {1278.75, 2}, {1268.52, 2}};
    private static final String[] BAND_NAMES = {"L1/E1/B1C", "B1I", "G1", "L2", "G2", "L5/E5a/B2a", "E5b/B2I", "L6/E6", "B3I"};

    /** The signal band of a carrier frequency. A second band, such as L5, means the receiver is dual-frequency. */
    static String band(double hz) {
        double mhz = hz / 1e6;
        for (int i = 0; i < BANDS.length; i++) if (Math.abs(mhz - BANDS[i][0]) <= BANDS[i][1]) return BAND_NAMES[i];
        return String.format(Locale.ROOT, "%.2fMHz", mhz);
    }

    /** Satellites per constellation over a short sample. Positions and directions are never kept. */
    static final class Sky {
        private final Map<String, int[]> counts = new TreeMap<>();
        private final Map<String, TreeSet<String>> bands = new TreeMap<>();
        private final Map<String, int[]> current = new TreeMap<>();
        int updates;
        int firstFixMillis = -1;

        /** Starts one GnssStatus update. */
        synchronized void begin() {
            current.clear();
            updates++;
        }

        synchronized void add(int constellationType, boolean usedInFix, float cn0DbHz, double carrierHz) {
            String name = constellation(constellationType);
            int[] now = current.get(name);
            if (now == null) current.put(name, now = new int[2]);
            now[0]++;
            if (usedInFix) now[1]++;
            int[] best = counts.get(name);
            if (best == null) counts.put(name, best = new int[3]);
            best[0] = Math.max(best[0], now[0]);
            best[1] = Math.max(best[1], now[1]);
            best[2] = Math.max(best[2], Math.round(cn0DbHz));
            if (carrierHz > 0) {
                TreeSet<String> b = bands.get(name);
                if (b == null) bands.put(name, b = new TreeSet<>());
                b.add(band(carrierHz));
            }
        }

        synchronized String summary() {
            if (updates == 0) return "no satellite status received";
            if (counts.isEmpty()) return "no satellites seen in " + updates + " updates";
            List<String> parts = new ArrayList<>();
            for (Map.Entry<String, int[]> e : counts.entrySet()) {
                int[] c = e.getValue();
                TreeSet<String> b = bands.get(e.getKey());
                parts.add(e.getKey() + " seen " + c[0] + " used " + c[1] + " best_cn0 " + c[2]
                        + (b == null ? "" : " bands " + String.join("+", b)));
            }
            return String.join("; ", parts) + (firstFixMillis >= 0 ? "; first fix after " + firstFixMillis + " ms" : "");
        }
    }

    /** Pictures that arrived from one camera. Only their count, size and timing are kept, never their content. */
    static final class Frames {
        private int count;
        private int width;
        private int height;
        private long firstNanos;
        private long lastNanos;
        private long firstAfterMillis = -1;
        private final long startMillis;

        Frames(long startMillis) {
            this.startMillis = startMillis;
        }

        synchronized void add(int width, int height, long timestampNanos, long arrivedMillis) {
            if (count == 0) {
                this.width = width;
                this.height = height;
                firstNanos = timestampNanos;
                firstAfterMillis = arrivedMillis - startMillis;
            }
            lastNanos = timestampNanos;
            count++;
        }

        synchronized int count() {
            return count;
        }

        synchronized String summary(int seconds) {
            if (count == 0) return "no pictures in " + seconds + " s";
            String rate = count > 1 && lastNanos > firstNanos
                    ? String.format(Locale.ROOT, "%.1f per second", (count - 1) * 1e9 / (lastNanos - firstNanos)) : "rate unknown";
            return count + " pictures of " + width + "x" + height + " in " + seconds + " s, " + rate + ", first after "
                    + firstAfterMillis + " ms";
        }
    }

    /** One camera as Android describes it to apps. */
    static final class Camera {
        final String id;
        final String facing;
        final String level;
        /** False for an id Android answers for without listing it. */
        final boolean listed;

        Camera(String id, String facing, String level, boolean listed) {
            this.id = id;
            this.facing = facing;
            this.level = level;
            this.listed = listed;
        }

        @Override public String toString() {
            return id + " " + facing + " " + level;
        }
    }

    /** The service names in `service list` output that match. */
    static List<String> services(String serviceList, Pattern pattern) {
        List<String> out = new ArrayList<>();
        for (String line : serviceList.split("\n")) {
            int tab = line.indexOf('\t');
            int colon = line.indexOf(':', tab + 1);
            if (tab < 0 || colon < 0) continue;
            String name = line.substring(tab + 1, colon).trim();
            if (pattern.matcher(name).find()) out.add(name);
        }
        return out;
    }

    static final Pattern VEHICLE_HAL = Pattern.compile("(?i)automotive\\.vehicle|IVehicle");
    static final Pattern CAR_SERVICE = Pattern.compile("^car_service$");
    static final Pattern RADIO_HAL = Pattern.compile("(?i)broadcastradio");
    static final Pattern EVS = Pattern.compile("(?i)automotive\\.evs|IEvsEnumerator");
    static final Pattern CAMERA_SERVICE = Pattern.compile("(?i)^media\\.camera$|camera\\.provider");

    /** Everything the summary is made of. */
    static final class Found {
        final List<Camera> cameras = new ArrayList<>();
        List<Node> nodes = new ArrayList<>();
        Classes classes = new Classes();
        String serviceList = "";
        boolean automotive;
        boolean carLibrary;
        boolean usbHost;
        /** One line per USB device, with its interface classes and whether this app has permission. */
        final List<String> usb = new ArrayList<>();
        String gnss = "not checked";
        int sensors = -1;
        String sensorTypes = "";
    }

    static String summary(Found f) {
        StringBuilder s = new StringBuilder("What an app could use directly\n");
        s.append("\"App\" means an ordinary app such as Car Probe or the launcher: no root, not signed by Dynavin.\n");
        s.append("The other files in hardware/ have the details.\n");

        s.append("\n== Cameras ==\n");
        List<String> listed = new ArrayList<>();
        List<String> hidden = new ArrayList<>();
        for (Camera c : f.cameras) (c.listed ? listed : hidden).add(c.toString());
        s.append("camera API: ").append(listed.isEmpty() ? "no camera listed to apps" : String.join("; ", listed)).append('\n');
        if (!hidden.isEmpty()) s.append("answered without being listed (system cameras?): ").append(String.join("; ", hidden)).append('\n');
        List<String> v4l = new ArrayList<>();
        for (Entry e : f.classes.of("video4linux")) {
            Node n = node(f.nodes, e.name);
            v4l.add(e.name + (e.value("name") == null ? "" : " '" + e.value("name") + "'") + (n == null ? "" : " " + n.access()));
        }
        List<String> openVideo = new ArrayList<>();
        for (Node n : f.nodes) if (n.kind.equals("video") && (n.read || n.write)) openVideo.add(n.path + " " + n.access());
        s.append("kernel video devices: ").append(v4l.isEmpty() ? "none visible" : String.join("; ", v4l)).append('\n');
        if (!listed.isEmpty()) {
            s.append("=> An app can open the listed cameras with the camera permission. The optional camera test in step 3 shows whether pictures arrive.\n");
        } else if (!v4l.isEmpty()) {
            s.append("=> The kernel has video inputs, but Android lists no camera for them: an app can't use them through the camera API.\n");
        }
        if (!openVideo.isEmpty()) {
            s.append("=> Open to apps outside the camera API (V4L2): ").append(String.join(", ", openVideo)).append('\n');
        } else if (!v4l.isEmpty()) {
            s.append("=> The video device files are closed to apps.\n");
        }

        s.append("\n== Device files open to this app ==\n");
        int serial = 0;
        List<String> open = new ArrayList<>();
        for (Node n : f.nodes) {
            if (n.kind.equals("serial")) serial++;
            if ((n.read || n.write) && !n.kind.equals("usb")) open.add(n.access() + " " + n.kind + " " + n.path);
        }
        s.append(open.isEmpty() ? "none of the " + f.nodes.size() + " device files checked\n" : String.join("\n", open) + "\n");
        s.append("serial ports: ").append(serial).append(" found");
        if (serial > 0) s.append(". Never open one: the MCU and the CAN box talk to Dynavin's service over one of them");
        s.append('\n');

        s.append("\n== Car data ==\n");
        boolean carService = !services(f.serviceList, CAR_SERVICE).isEmpty();
        s.append("Android Automotive car service: ").append(f.automotive || f.carLibrary || carService ? "yes" : "no")
                .append(" (automotive feature ").append(yesNo(f.automotive)).append(", android.car library ").append(yesNo(f.carLibrary))
                .append(", car_service ").append(yesNo(carService)).append(")\n");
        s.append("vehicle HAL: ").append(listOrNo(services(f.serviceList, VEHICLE_HAL))).append('\n');
        s.append("broadcast radio HAL: ").append(listOrNo(services(f.serviceList, RADIO_HAL))).append('\n');
        s.append("automotive camera service (EVS): ").append(listOrNo(services(f.serviceList, EVS))).append('\n');
        s.append("(only AIDL services show here; older HIDL ones don't, so \"no\" is not final)\n");
        List<String> can = new ArrayList<>();
        for (Entry e : f.classes.of("net")) if (NET_TYPE_CAN.equals(e.value("type")) || CAN.matcher(e.name).matches()) can.add(e.name);
        s.append("CAN network interfaces: ").append(can.isEmpty() ? "none" : String.join(", ", can)
                + " (reading them needs a CAN socket, which Android normally refuses apps)").append('\n');
        List<String> switches = new ArrayList<>();
        for (String cls : new String[] {"extcon", "switch"}) {
            for (Entry e : f.classes.of(cls)) {
                String name = e.value("name") == null ? e.name : e.name + " '" + e.value("name") + "'";
                String state = e.access.get("state");
                switches.add(name + (state == null ? "" : " state:" + state));
            }
        }
        s.append("switches (may include reverse gear or ignition): ").append(switches.isEmpty() ? "none" : String.join("; ", switches)).append('\n');

        s.append("\n== Location ==\n").append("GNSS: ").append(f.gnss).append('\n');

        s.append("\n== USB ==\n").append("USB host: ").append(yesNo(f.usbHost)).append('\n');
        if (f.usb.isEmpty()) s.append("no USB device connected\n");
        for (String u : f.usb) s.append(u).append('\n');
        if (!f.usb.isEmpty()) s.append("=> An app can ask for a device with UsbManager.requestPermission; Android then asks the user.\n");

        s.append("\n== Sensors ==\n");
        s.append("Android sensors: ").append(f.sensors < 0 ? "unknown" : f.sensors + (f.sensorTypes.isEmpty() ? "" : " (" + f.sensorTypes + ")")).append('\n');
        int zones = 0;
        int readable = 0;
        for (Entry e : f.classes.of("thermal")) {
            if (!e.name.startsWith("thermal_zone")) continue;
            zones++;
            String a = e.access.get("temp");
            if (a != null && a.startsWith("r")) readable++;
        }
        s.append("temperatures: ").append(zones).append(" thermal zones, ").append(readable).append(" readable by apps\n");
        List<String> supplies = new ArrayList<>();
        for (Entry e : f.classes.of("power_supply")) supplies.add(e.name + (e.value("type") == null ? "" : " (" + e.value("type") + ")"));
        s.append("power supplies: ").append(supplies.isEmpty() ? "none visible" : String.join(", ", supplies)).append('\n');
        List<String> light = new ArrayList<>();
        for (Entry e : f.classes.of("backlight")) light.add(e.name + " brightness:" + e.access.getOrDefault("brightness", "?"));
        s.append("backlight: ").append(light.isEmpty() ? "none visible" : String.join(", ", light)).append('\n');
        return s.toString();
    }

    /** The device file in /dev itself with this name. */
    private static Node node(List<Node> nodes, String name) {
        for (Node n : nodes) if (n.path.endsWith("/" + name) && !n.path.endsWith("/input/" + name)) return n;
        return null;
    }

    private static String yesNo(boolean b) {
        return b ? "yes" : "no";
    }

    private static String listOrNo(List<String> names) {
        return names.isEmpty() ? "no" : "yes: " + String.join(", ", names);
    }
}
