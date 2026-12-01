package app.carprobe.dynavin;

import java.nio.file.Files;
import java.nio.file.Paths;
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
        check("message key redacted", "<redacted>".equals(Redact.value("msg_body", "hi")));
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
        drive("decimal rounded", "x", 50.110922, "x=50.1");
        drive("decimal text rounded", "x", "8,682127", "x=8.7");
        drive("scaled coordinate dropped", "x", 501109220, "x=<large>");
        drive("odometer kept", "odo", 45210L, "odo=45210");
        drive("unit kept as number", "v", "6.4 l/100km", "v=6.4");
        drive("phone text dropped", "v", "01701234567", "v=<large>");
        drive("text dropped", "info", "links auf Hauptweg", "info=<text>");
        drive("place key private", "roadName", 12, "roadName=<private>");
        drive("json numbers kept", "data", "{\"speed\":87,\"lat\":50.11,\"road\":\"Hauptweg\"}", "data=<text> data.speed=87 data.lat=<private>");
        drive("can frame kept", "data", new byte[] {46, 35, 4, -1, 0, 87}, "data=[46,35,4,-1,0,87]");
        drive("hex frame kept", "data", "2E 23 04 FF 00 57 10", "data=[46,35,4,255,0,87,16]");
        drive("hardware address dropped", "data", "AABBCCDDEEFF", "data=<text>");
        drive("text in bytes dropped", "data", "Am Hauptweg".getBytes(), "data=<text>");
        drive("wide text in bytes dropped", "data", "Hauptweg".getBytes(java.nio.charset.StandardCharsets.UTF_16LE), "data=<text>");
        drive("coordinate array rounded", "data", new double[] {50.110922, 8.682127}, "data=[50.1,8.7]");
        drive("text list dropped", "data", new String[] {"Hauptweg"}, "data=<text>");
        drive("odd key hidden", "Am Hauptweg", 1, "<key>=1");
        drive("nothing", "x", null, "x=null");

        Set<String> garbage = new TreeSet<>();
        DexStrings.read(new byte[200], garbage);
        DexStrings.read(new byte[] {'d', 'e', 'x'}, garbage);
        check("malformed dex ignored", garbage.isEmpty());

        Set<String> strings = new TreeSet<>();
        DexStrings.read(Files.readAllBytes(Paths.get(args[0])), strings);
        check("real dex strings found", strings.contains("android.media.VOLUME_CHANGED_ACTION"));
        check("real dex file name found", strings.contains("candidate-actions.txt"));

        System.out.println(failures == 0 ? "All checks passed (" + strings.size() + " dex strings read)" : failures + " checks failed");
        System.exit(failures == 0 ? 0 : 1);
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
