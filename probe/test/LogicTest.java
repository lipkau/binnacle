package net.lipkau.binnacle.probe;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Set;
import java.util.TreeSet;

/** JVM checks for the logic that does not need a device. Usage: LogicTest path/to/classes.dex */
public final class LogicTest {
    private static int failures;

    public static void main(String[] args) throws Exception {
        check("mac masked", "XX:XX:XX:XX:EE:FF".equals(Redact.mac("AA:BB:CC:DD:EE:FF")));
        check("mac in text", Redact.text("dev 12-34-56-78-9a-bc ok").equals("dev XX:XX:XX:XX:9a:bc ok"));
        check("phone masked", Redact.text("call +49 170 1234567 now").equals("call <number> now"));
        check("frequency kept", Redact.text("freq 104.50 MHz").equals("freq 104.50 MHz"));
        check("bracketed number masked", Redact.text("from (069) 123-4567").equals("from <number>"));
        check("local number masked", Redact.text("from 0170/1234567").equals("from <number>"));
        check("address kept", Redact.text("ip 192.168.43.1").equals("ip 192.168.43.1"));
        check("caller key redacted", "<redacted>".equals(Redact.value("caller_name", "Anna")));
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

        Checks.Update offered = update("abc", 100, Checks.PACKAGE, 4, "cert");
        check("good update accepted", Checks.updateProblem(offered, update("abc", 100, Checks.PACKAGE, 4, "cert"), 3, "cert") == null);
        check("wrong checksum refused", Checks.updateProblem(offered, update("abd", 100, Checks.PACKAGE, 4, "cert"), 3, "cert") != null);
        check("wrong size refused", Checks.updateProblem(offered, update("abc", 101, Checks.PACKAGE, 4, "cert"), 3, "cert") != null);
        check("other app refused", Checks.updateProblem(offered, update("abc", 100, "com.evil", 4, "cert"), 3, "cert") != null);
        check("unannounced version refused", Checks.updateProblem(offered, update("abc", 100, Checks.PACKAGE, 5, "cert"), 3, "cert") != null);
        check("same version refused", Checks.updateProblem(offered, update("abc", 100, Checks.PACKAGE, 4, "cert"), 4, "cert") != null);
        check("other key refused", Checks.updateProblem(offered, update("abc", 100, Checks.PACKAGE, 4, "other"), 3, "cert") != null);
        check("newer release offered", Checks.isUpdate(update("abc", 100, Checks.PACKAGE, 4, "cert"), 3));
        check("same version not offered", !Checks.isUpdate(update("abc", 100, Checks.PACKAGE, 4, "cert"), 4));
        check("old package not offered", !Checks.isUpdate(update("abc", 100, "app.carprobe.dynavin", 9, "cert"), 3));
        check("no release not offered", !Checks.isUpdate(null, 3));
        check("unknown own key refused", Checks.updateProblem(offered, update("abc", 100, Checks.PACKAGE, 4, "cert"), 3, null) != null);
        check("sha256", Checks.sha256("abc".getBytes()).equals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"));

        String madeUp = "Q7wErT9yUi0pAs1dFg2hJk3L";
        check("key file read", madeUp.equals(DeviceKey.fromFile(madeUp.getBytes())));
        check("key file with newline", madeUp.equals(DeviceKey.fromFile((madeUp + "\n").getBytes())));
        check("key file with CRLF", madeUp.equals(DeviceKey.fromFile((madeUp + "\r\n").getBytes())));
        check("key file with BOM", madeUp.equals(DeviceKey.fromFile(("\uFEFF" + madeUp + "\r\n").getBytes(StandardCharsets.UTF_8))));
        keyRefused("empty key file", "", "empty");
        keyRefused("blank key file", "\uFEFF \r\n", "empty");
        keyRefused("multi-line key file", madeUp + "\n" + madeUp + "\n", "more than one line");
        keyRefused("hash in key file", Checks.sha256(madeUp.getBytes()) + "\n", "belongs on the probe server");
        keyRefused("labelled key file", "key: " + madeUp, "space");
        keyRefused("short key file", "abc123", "not a device key");
        keyRefused("non-ASCII key file", madeUp + "\u00e4", "characters");
        byte[] big = new byte[DeviceKey.MAX_FILE_BYTES + 1];
        Arrays.fill(big, (byte) 'a');
        keyRefused("large key file", new String(big, StandardCharsets.US_ASCII), "too large");
        check("key file head limited", DeviceKey.head(new ByteArrayInputStream(new byte[4096])).length == DeviceKey.MAX_FILE_BYTES + 1);
        check("short key file read whole", DeviceKey.head(new ByteArrayInputStream(madeUp.getBytes())).length == madeUp.length());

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

        System.out.println(failures == 0 ? "All checks passed (" + strings.size() + " dex strings read)" : failures + " checks failed");
        System.exit(failures == 0 ? 0 : 1);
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

    private static void keyRefused(String name, String file, String reason) {
        try {
            DeviceKey.fromFile(file.getBytes(StandardCharsets.UTF_8));
            check(name + " refused", false);
        } catch (DeviceKey.NotAKey e) {
            check(name + " refused for its reason -> " + e.getMessage(), e.getMessage().contains(reason));
            check(name + " not repeated in the message", file.trim().isEmpty() || !e.getMessage().contains(file.trim()));
        }
    }

    private static void check(String name, boolean ok) {
        if (ok) return;
        failures++;
        System.out.println("FAILED: " + name);
    }
}
