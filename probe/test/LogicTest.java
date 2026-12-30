package net.lipkau.binnacle.probe;

import net.lipkau.binnacle.shared.Checks;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** JVM checks for the logic that does not need a device. Usage: LogicTest path/to/classes.dex */
public final class LogicTest {
    private static final String PROBE = "net.lipkau.binnacle.probe";
    private static final String LAUNCHER = "net.lipkau.binnacle.launcher";
    private static int failures;

    public static void main(String[] args) throws Exception {
        check("mac masked", "XX:XX:XX:XX:EE:FF".equals(Redact.mac("AA:BB:CC:DD:EE:FF")));
        check("mac in text", Redact.text("dev 12-34-56-78-9a-bc ok").equals("dev XX:XX:XX:XX:9a:bc ok"));
        check("mac masked after an underscore", "__ROOT__XX:XX:XX:XX:EE:FF/1".equals(Redact.mac("__ROOT__AA:BB:CC:DD:EE:FF/1")));
        check("call without its number", "state=ACTIVE direction=incoming".equals(Redact.call(
                "BluetoothHeadsetClientCall{mDevice: AA:BB:CC:DD:EE:FF, mId: 1, mState: ACTIVE, mNumber: 01701234567, mMultiParty: false, mOutgoing: false}")));
        check("unknown call", "state=unknown direction=unknown".equals(Redact.call("null")));
        check("phone masked", Redact.text("call +49 170 1234567 now").equals("call <number> now"));
        check("frequency kept", Redact.text("freq 104.50 MHz").equals("freq 104.50 MHz"));
        check("bracketed number masked", Redact.text("from (069) 123-4567").equals("from <number>"));
        check("local number masked", Redact.text("from 0170/1234567").equals("from <number>"));
        check("address kept", Redact.text("ip 192.168.43.1").equals("ip 192.168.43.1"));
        check("caller key redacted", "<redacted>".equals(Redact.value("caller_name", "Anna")));
        check("caller in a setting only filled or empty", "<filled>".equals(Redact.setting("DPhone_call_name", "Anna"))
                && "<filled>".equals(Redact.setting("DPhone_call_number", "110")) && "<empty>".equals(Redact.setting("DPhone_call_number", ""))
                && "<empty>".equals(Redact.setting("DPhone_call_name", null)));
        check("call status kept", "2".equals(Redact.setting("DPhone_call_status", "2")) && "".equals(Redact.setting("DPhone_call_status", "")));
        check("other text about phones hidden", "<text>".equals(Redact.setting("DPhone_call_status", "Anna")));
        check("volume of the phone kept", "12".equals(Redact.setting("DSetting_SettingAudio_volume_max_phone", "12")));
        check("station setting kept", "hr3".equals(Redact.setting("DSetting_Menu_dab_title", "hr3")));
        check("bearing hidden", Redact.HIDDEN.equals(Redact.setting("DSetting_GPS_bearing", "12.5")));
        check("caller in a broadcast hidden", "<redacted>".equals(Redact.value("DPhone_call_name", "Anna")) && Redact.sensitiveKey("callNumber"));
        for (String key : new String[] {"DPhone_call_number", "DPhone_call_name"}) {
            String line = "5\tsetting/system\t" + key + "\t";
            for (String old : new String[] {"[0,73,23]", "110", "<text>1", "<110>"}) {
                check("caller taken out of an old drive: " + old, (line + "<filled>\n6\tgps\tlat\t1").equals(Redact.oldCaller(line + old + "\n6\tgps\tlat\t1")));
            }
            for (String marker : new String[] {"<text>", "<large>", "<empty>"}) check("marker kept", (line + marker).equals(Redact.oldCaller(line + marker)));
        }
        // What 2.8 made of the names "Alice=123" and "Alice=123456789".
        for (String value : new String[] {"123", "<large>"}) {
            String name = "5\tsetting/system\tDPhone_call_name\t<text>\n";
            String part = "5\tsetting/system\tDPhone_call_name.Alice\t" + value;
            check("no name in the key: " + value, name.equals(Redact.oldCaller(name + part))
                    && (name + "6\tgps\tlat\t1").equals(Redact.oldCaller(name + part + "\n6\tgps\tlat\t1")));
        }
        check("call status of an old drive kept", "5\tsetting/system\tDPhone_call_status\t2".equals(Redact.oldCaller("5\tsetting/system\tDPhone_call_status\t2")));
        // The Bluetooth AG_EVENT broadcast carries the phone's own number here.
        check("subscriber key redacted", "<redacted>".equals(Redact.value("android.bluetooth.headsetclient.extra.SUBSCRIBER_INFO", "anna")));
        check("message key redacted", "<redacted>".equals(Redact.value("msg_body", "hi")));
        check("message key redacted outside a drive", "<redacted>".equals(Redact.value("msg_VehicleSpeed", "62")));
        check("measurement key", Redact.measurementKey("odometer_m") && Redact.measurementKey("gps_lat") && Redact.measurementKey("eventTimestamp"));
        check("not a measurement key", !Redact.measurementKey("number") && !Redact.measurementKey("value") && !Redact.measurementKey("timeout"));
        check("station key kept", "hr3".equals(Redact.value("station_name", "hr3")));
        check("key redacted", "<redacted>".equals(Redact.value("bluetooth_address", "x")));
        check("ordinary key kept", "5".equals(Redact.value("volume_music", "5")));
        check("action accepted", DexStrings.actionCandidate("com.vendor.radio.FREQ_CHANGED"));
        check("action path accepted", DexStrings.actionCandidate("com.vendor.action.tune"));
        check("class rejected", !DexStrings.actionCandidate("com.vendor.radio.MainActivity"));
        check("platform rejected", !DexStrings.actionCandidate("android.intent.action.MAIN"));
        check("useful", DexStrings.useful("com.vendor.radio.Tuner"));
        check("not useful", !DexStrings.useful("hello world"));

        for (String k : new String[] {"lat", "gps_lat", "mLatitude", "GPSLon", "curLng", "LONGITUDE", "roadName", "next_road", "curroad",
                "streetName", "destCity", "city", "heading", "gpsBearing"}) check("place key " + k, Redact.locationKey(k));
        for (String k : new String[] {"velocity", "capacity", "platform", "broadcast", "latency", "speed", "fuel_consumption", "flat",
                "salon", "long_press", "station_name", "broad"}) check("ordinary key " + k, !Redact.locationKey(k));
        check("coordinates masked", Redact.text("at 50.110922,8.682127 now").equals("at <coordinates> now"));
        check("location text masked", !Redact.text("Location[gps 50.110922,8.682127 hAcc=5]").contains("50.11"));
        check("json position masked", !Redact.text("{\"lat\":50.110922,\"v\":3}").contains("50.11"));
        check("json road masked", !Redact.text("{\"roadName\":\"Hauptweg\"}").contains("Hauptweg"));
        check("nmea masked", !Redact.text("$GNRMC,1200,A,5006.6553,N,00840.9276,E").contains("5006"));
        check("geo uri masked", !Redact.text("geo:50.1,8.6?q=Hauptweg").contains("50.1"));
        check("two frequencies kept", Redact.text("104.50, 98.10").equals("104.50, 98.10"));

        drive("int speed", "speed", 87, "speed=87");
        drive("decimal kept as sent", "x", 50.110922, "x=50.110922");
        drive("float without binary noise", "speed", 13.9f, "speed=13.9");
        drive("small change kept", "fuel", 6.43, "fuel=6.43");
        drive("decimal text kept", "x", "8,682127", "x=8.682127");
        drive("large number without a measurement key dropped", "x", 501109220, "x=<large>");
        drive("scaled coordinate kept", "gpsLat", 501109220, "gpsLat=501109220");
        drive("odometer in metres kept", "odometer_m", 123456789L, "odometer_m=123456789");
        drive("timestamp kept", "eventTimestamp", 1733100000000L, "eventTimestamp=1733100000000");
        drive("odometer kept", "odo", 45210L, "odo=45210");
        drive("unit kept", "v", "6.4 l/100km", "v=6.4 l/100km");
        drive("km/h kept apart", "v", "62 km/h", "v=62 km/h");
        drive("mph kept apart", "v", "62 mph", "v=62 mph");
        drive("phone text dropped", "v", "01701234567", "v=<large>");
        drive("text dropped", "info", "links auf Hauptweg", "info=<text>");
        drive("place key keeps numbers", "roadName", 12, "roadName=12");
        drive("place key hides text", "roadName", "Hauptweg", "roadName=<text>");
        drive("message key keeps numbers", "msg_VehicleSpeed", 62, "msg_VehicleSpeed=62");
        drive("body key keeps units", "bodySpeed", "62 km/h", "bodySpeed=62 km/h");
        drive("message key hides text", "msg_body", "see you at 5", "msg_body=<text>");
        drive("caller private", "caller_name", 5, "caller_name=<private>");
        drive("number private", "phone_number", 1701234567L, "phone_number=<private>");
        for (String number : new String[] {"110", "00491701234567", "+491701234567", "Anna"}) {
            drive("caller only filled", "DPhone_call_number", number, "DPhone_call_number=<filled>");
        }
        drive("no caller", "DPhone_call_name", "", "DPhone_call_name=<empty>");
        drive("call status kept", "DPhone_call_status", "2", "DPhone_call_status=2");
        drive("caller inside text hidden", "data", "{\"callNumber\":110}", "data=<text> data.callNumber=<private>");
        drive("json numbers kept", "data", "{\"speed\":87,\"lat\":50.11,\"road\":\"Hauptweg\"}", "data=<text> data.speed=87 data.lat=50.11");
        drive("json caller hidden", "data", "{\"caller\":1701234567}", "data=<text> data.caller=<private>");
        drive("can frame kept", "data", new byte[] {46, 35, 4, -1, 0, 87}, "data=[46,35,4,-1,0,87]");
        drive("hex frame kept", "data", "2E 23 04 FF 00 57 10", "data=[46,35,4,255,0,87,16]");
        drive("hardware address dropped", "data", "AABBCCDDEEFF", "data=<text>");
        drive("text in bytes dropped", "data", "Am Hauptweg".getBytes(), "data=<text>");
        drive("wide text in bytes dropped", "data", "Hauptweg".getBytes(java.nio.charset.StandardCharsets.UTF_16LE), "data=<text>");
        drive("coordinate array kept", "data", new double[] {50.110922, 8.682127}, "data=[50.110922,8.682127]");
        drive("text list dropped", "data", new String[] {"Hauptweg"}, "data=<text>");
        drive("odd key hidden", "Am Hauptweg", 1, "<key>=1");
        drive("nothing", "x", null, "x=null");

        Checks.Update offered = update("abc", 100, PROBE, 4, "cert");
        check("good update accepted", Checks.updateProblem(offered, update("abc", 100, PROBE, 4, "cert"), PROBE, 3, "cert") == null);
        check("wrong checksum refused", Checks.updateProblem(offered, update("abd", 100, PROBE, 4, "cert"), PROBE, 3, "cert") != null);
        check("wrong size refused", Checks.updateProblem(offered, update("abc", 101, PROBE, 4, "cert"), PROBE, 3, "cert") != null);
        check("other app refused", Checks.updateProblem(offered, update("abc", 100, "com.evil", 4, "cert"), PROBE, 3, "cert") != null);
        check("unannounced version refused", Checks.updateProblem(offered, update("abc", 100, PROBE, 5, "cert"), PROBE, 3, "cert") != null);
        check("same version refused", Checks.updateProblem(offered, update("abc", 100, PROBE, 4, "cert"), PROBE, 4, "cert") != null);
        check("other key refused", Checks.updateProblem(offered, update("abc", 100, PROBE, 4, "other"), PROBE, 3, "cert") != null);
        check("newer release offered", Checks.isUpdate(update("abc", 100, PROBE, 4, "cert"), PROBE, 3));
        check("same version not offered", !Checks.isUpdate(update("abc", 100, PROBE, 4, "cert"), PROBE, 4));
        check("old package not offered", !Checks.isUpdate(update("abc", 100, "app.carprobe.dynavin", 9, "cert"), PROBE, 3));
        check("no release not offered", !Checks.isUpdate(null, PROBE, 3));
        check("unknown own key refused", Checks.updateProblem(offered, update("abc", 100, PROBE, 4, "cert"), PROBE, 3, null) != null);

        Checks.Update launcher = update("abc", 100, LAUNCHER, 1, "cert");
        check("first install of another app accepted", Checks.isUpdate(launcher, LAUNCHER, 0)
                && Checks.updateProblem(launcher, update("abc", 100, LAUNCHER, 1, "cert"), LAUNCHER, 0, "cert") == null);
        check("own build is not the other app", !Checks.isUpdate(update("abc", 100, PROBE, 9, "cert"), LAUNCHER, 0)
                && Checks.updateProblem(launcher, update("abc", 100, PROBE, 1, "cert"), LAUNCHER, 0, "cert") != null);
        check("first install with another key refused", Checks.updateProblem(launcher, update("abc", 100, LAUNCHER, 1, "other"), LAUNCHER, 0, "cert") != null);
        check("first install without a version refused", !Checks.isUpdate(update("abc", 100, LAUNCHER, 0, "cert"), LAUNCHER, 0));
        check("sha256", Checks.sha256("abc".getBytes()).equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));

        Set<String> garbage = new TreeSet<>();
        DexStrings.read(new byte[200], garbage);
        DexStrings.read(new byte[] {'d', 'e', 'x'}, garbage);
        check("malformed dex ignored", garbage.isEmpty());

        Set<String> strings = new TreeSet<>();
        DexStrings.read(Files.readAllBytes(Paths.get(args[0])), strings);
        check("real dex strings found", strings.contains("android.media.VOLUME_CHANGED_ACTION"));
        check("real dex file name found", strings.contains("candidate-actions.txt"));
        Set<String> limited = new TreeSet<>();
        DexStrings.read(Files.readAllBytes(Paths.get(args[0])), limited, DexStrings::useful, 10);
        check("dex strings limited and filtered", limited.size() == 10 && limited.stream().allMatch(DexStrings::useful));

        Levels silence = levels(16000, 0, 0);
        check("levels: silence is the floor", silence.medianDb() == -120 && silence.summary().contains("clipped_pct 0.00"));
        Levels speech = levels(16000, 2000, 0.5);
        check("levels: half-scale sine is about -9 dBFS", Math.abs(speech.medianDb() + 9.03) < 0.2);
        check("levels: 2 kHz lands in the speech band -> " + speech.summary(), band(speech, "1000_3400") > 90);
        Levels hum = levels(48000, 100, 0.1);
        check("levels: 100 Hz hum lands in the lowest band -> " + hum.summary(), band(hum, "0_300") > 90);
        Levels loud = levels(16000, 1000, 1.2);
        check("levels: overdriven input counts as clipped", loud.peakDb() > -0.01 && !loud.summary().contains("clipped_pct 0.00"));
        check("levels: nothing received", new Levels(16000).summary().equals("no sound received"));

        hardware();
        pace();

        System.out.println(failures == 0 ? "All checks passed (" + strings.size() + " dex strings read)" : failures + " checks failed");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** One hour of a speed that changes every 0.6 s, as on the unit, and then stands still. */
    private static void pace() {
        Pace speed = new Pace();
        int entries = 0, leftOut = 0, changes = 0;
        long last = 0, longest = 0;
        for (long now = 1_000_000; now < 1_000_000 + 3_600_000; now += 600) {
            changes++;
            int before = speed.next(now, true);
            if (before < 0) continue;
            entries++;
            leftOut += before;
            longest = Math.max(longest, last == 0 ? 0 : now - last);
            last = now;
        }
        check("the whole hour is covered: " + entries + " entries, longest pause " + longest, longest <= 6_000 && last > 1_000_000 + 3_590_000);
        check("a constant change doesn't fill the timeline: " + entries, entries < 750);
        while (speed.waiting()) {
            int before = speed.next(last += 1_000, false);
            if (before < 0) continue;
            entries++;
            leftOut += before;
        }
        check("every change is written or counted", entries + leftOut == changes);

        Pace call = new Pace();
        boolean all = true;
        for (int i = 0; i < Pace.BURST; i++) all &= call.next(1_000_000 + i * 100, true) == 0;
        check("a call's quick changes all go through", all && !call.waiting());
    }

    private static void hardware() throws Exception {
        check("video node", "video".equals(Hardware.kind("video0")) && "video".equals(Hardware.kind("v4l-subdev2")));
        check("serial nodes", "serial".equals(Hardware.kind("ttyS1")) && "serial".equals(Hardware.kind("ttyMT3")) && "serial".equals(Hardware.kind("ttyHS0")));
        check("other nodes", "hid".equals(Hardware.kind("hidraw0")) && "i2c".equals(Hardware.kind("i2c-4")) && "spi".equals(Hardware.kind("spidev1.0"))
                && "can".equals(Hardware.kind("can0")) && "vendor".equals(Hardware.kind("mcu_uart")) && "vendor".equals(Hardware.kind("stpgps")));
        for (String n : new String[] {"null", "random", "tty", "tty5", "ptmx", "binder", "ashmem"}) check("ignored node " + n, Hardware.kind(n) == null);
        check("usb video class", "video".equals(Hardware.usbClass(14)) && "hid".equals(Hardware.usbClass(3)));
        check("gnss bands", "L1/E1/B1C".equals(Hardware.band(1575.42e6)) && "L5/E5a/B2a".equals(Hardware.band(1176.45e6))
                && "G1".equals(Hardware.band(1602.5625e6)));
        List<String> services = Hardware.services("Found 3 services:\n0\tcar_service: [android.car.ICar]\n"
                + "1\tandroid.hardware.automotive.vehicle.IVehicle/default: [android.hardware.automotive.vehicle.IVehicle]\n"
                + "2\tmedia.camera: [android.hardware.ICameraService]\n", Hardware.VEHICLE_HAL);
        check("vehicle hal found: " + services, services.equals(java.util.Collections.singletonList("android.hardware.automotive.vehicle.IVehicle/default")));

        Hardware.Sky sky = new Hardware.Sky();
        check("no gnss status", sky.summary().equals("no satellite status received"));
        sky.begin();
        sky.add(1, true, 41.4f, 1575.42e6);
        sky.add(1, false, 20f, 0);
        sky.add(6, false, 30f, 1176.45e6);
        check("gnss sample -> " + sky.summary(), sky.summary().equals(
                "GPS seen 2 used 1 best_cn0 41 bands L1/E1/B1C; Galileo seen 1 used 0 best_cn0 30 bands L5/E5a/B2a"));

        Hardware.Frames none = new Hardware.Frames(1000);
        check("no pictures", none.summary(4).equals("no pictures in 4 s"));
        Hardware.Frames frames = new Hardware.Frames(1000);
        for (int i = 0; i < 3; i++) frames.add(640, 480, 5_000_000_000L + i * 40_000_000L, 1120 + i * 40);
        check("pictures counted -> " + frames.summary(4), frames.summary(4).equals("3 pictures of 640x480 in 4 s, 25.0 per second, first after 120 ms"));

        java.nio.file.Path root = Files.createTempDirectory("hardware");
        try {
            fakeTree(root);
            // The scan must never open a device file. These FIFOs would block anything that opens them, so the
            // check runs on its own thread and fails if that thread doesn't finish.
            Object[] result = new Object[2];
            Thread scan = new Thread(() -> {
                result[0] = Hardware.nodes(root.resolve("dev").toFile());
                result[1] = Hardware.classes(root.resolve("sys/class").toFile());
            });
            scan.setDaemon(true);
            scan.start();
            scan.join(10000);
            check("device files are not opened", !scan.isAlive());
            if (scan.isAlive()) return;
            @SuppressWarnings("unchecked") List<Hardware.Node> nodes = (List<Hardware.Node>) result[0];
            Hardware.Classes classes = (Hardware.Classes) result[1];
            String dev = root.resolve("dev").toString();
            List<String> paths = new java.util.ArrayList<>();
            for (Hardware.Node n : nodes) paths.add(n.path.substring(dev.length()) + " " + n.kind + " " + n.access());
            check("nodes found: " + paths, paths.equals(java.util.Arrays.asList("/bus/usb/001/002 usb rw", "/hidraw0 hid rw",
                    "/input/event3 input rw", "/ttyS1 serial rw", "/video0 video rw")));
            String text = Hardware.describe(nodes, classes);
            check("decoder name read: " + text, text.contains("video0 driver=tvd name='mtk tvd' index='0'"));
            check("only serial ttys: " + text, text.contains("ttyS1 driver=mtk-uart") && !text.contains("tty5"));
            check("hardware address never read: " + text, !text.contains("aa:bb"));
            check("temperature access only", text.contains("thermal_zone0 type='cpu' temp:r") && !text.contains("41000"));
            Hardware.Found found = new Hardware.Found();
            found.nodes = nodes;
            found.classes = classes;
            String summary = Hardware.summary(found);
            check("summary: video inputs without camera -> " + summary, summary.contains("Android lists no camera for them")
                    && summary.contains("video0 'mtk tvd' rw") && summary.contains("Open to apps outside the camera API"));
            check("summary: serial warning", summary.contains("serial ports: 1 found. Never open one"));
            check("summary: CAN interface", summary.contains("CAN network interfaces: can0"));
            found.cameras.add(new Hardware.Camera("0", "external", "EXTERNAL", true));
            check("summary: listed camera", Hardware.summary(found).contains("camera API: 0 external EXTERNAL"));
        } finally {
            delete(root.toFile());
        }
    }

    /** A small /dev and /sys/class. ttyS1 and one video name are FIFOs, so opening them would hang. */
    private static void fakeTree(java.nio.file.Path root) throws Exception {
        java.nio.file.Path dev = Files.createDirectories(root.resolve("dev"));
        fifo(dev.resolve("ttyS1"));
        Files.createDirectories(dev.resolve("bus/usb/001"));
        Files.createDirectories(dev.resolve("input"));
        for (String f : new String[] {"video0", "hidraw0", "null", "random", "bus/usb/001/002", "input/event3", "input/mice"}) {
            Files.write(dev.resolve(f), new byte[0]);
        }
        java.nio.file.Path sys = Files.createDirectories(root.resolve("sys/class"));
        write(sys.resolve("video4linux/video0/name"), "mtk tvd\n");
        write(sys.resolve("video4linux/video0/index"), "0\n");
        Files.createDirectories(sys.resolve("drivers/tvd"));
        Files.createSymbolicLink(sys.resolve("video4linux/video0/device"), sys.resolve("drivers"));
        Files.createSymbolicLink(sys.resolve("drivers/driver"), sys.resolve("drivers/tvd"));
        Files.createDirectories(sys.resolve("video4linux/video1"));
        fifo(sys.resolve("video4linux/video1/name"));
        Files.createDirectories(sys.resolve("serial/mtk-uart"));
        Files.createDirectories(sys.resolve("serial/port"));
        Files.createSymbolicLink(sys.resolve("serial/port/driver"), sys.resolve("serial/mtk-uart"));
        Files.createDirectories(sys.resolve("tty/ttyS1"));
        Files.createSymbolicLink(sys.resolve("tty/ttyS1/device"), sys.resolve("serial/port"));
        Files.createDirectories(sys.resolve("tty/tty5"));
        write(sys.resolve("net/can0/type"), "280\n");
        write(sys.resolve("net/wlan0/type"), "1\n");
        write(sys.resolve("net/wlan0/address"), "aa:bb:cc:dd:ee:ff\n");
        write(sys.resolve("thermal/thermal_zone0/type"), "cpu\n");
        write(sys.resolve("thermal/thermal_zone0/temp"), "41000\n");
        write(sys.resolve("power_supply/hid-aa:bb:cc:dd:ee:ff-battery/type"), "Battery\n");
    }

    private static void write(java.nio.file.Path p, String text) throws Exception {
        Files.createDirectories(p.getParent());
        Files.write(p, text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private static void fifo(java.nio.file.Path p) throws Exception {
        if (new ProcessBuilder("mkfifo", p.toString()).inheritIO().start().waitFor() != 0) throw new IllegalStateException("mkfifo failed");
    }

    private static void delete(java.io.File f) {
        java.io.File[] children = Files.isSymbolicLink(f.toPath()) ? null : f.listFiles();
        if (children != null) for (java.io.File c : children) delete(c);
        f.delete();
    }

    /** One second of a sine wave, cut off at full scale like a microphone input. */
    private static Levels levels(int rate, double hz, double amplitude) {
        Levels l = new Levels(rate);
        short[] buffer = new short[rate];
        for (int i = 0; i < rate; i++) {
            double v = amplitude * Math.sin(2 * Math.PI * hz * i / rate) * 32767;
            buffer[i] = (short) Math.max(-32768, Math.min(32767, Math.round(v)));
        }
        l.add(buffer, rate);
        return l;
    }

    private static double band(Levels l, String name) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("band_" + name + "_pct ([0-9.]+)").matcher(l.summary());
        return m.find() ? Double.parseDouble(m.group(1)) : -1;
    }

    private static Checks.Update update(String sha, long size, String pkg, long version, String cert) {
        Checks.Update u = new Checks.Update();
        u.sha256 = sha;
        u.size = size;
        u.packageName = pkg;
        u.versionCode = version;
        u.certSha256 = cert;
        return u;
    }

    private static void drive(String name, String key, Object value, String expected) {
        StringBuilder got = new StringBuilder();
        DriveFilter.collect(key, value, (k, v) -> got.append(got.length() == 0 ? "" : " ").append(k).append('=').append(v));
        check("drive: " + name + " -> " + got, expected.contentEquals(got));
    }

    private static void check(String name, boolean ok) {
        if (ok) return;
        failures++;
        System.out.println("FAILED: " + name);
    }
}
