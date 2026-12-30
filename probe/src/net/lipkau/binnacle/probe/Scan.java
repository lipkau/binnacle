package net.lipkau.binnacle.probe;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothClass;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ProviderInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.content.res.XmlResourceParser;
import android.database.Cursor;
import android.hardware.display.DisplayManager;
import android.hardware.input.InputManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelUuid;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.service.media.MediaBrowserService;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.InputDevice;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/** One-off, read-only inventory of the head unit. Each section fails independently. */
final class Scan {
    static final String ACTIONS_FILE = "candidate-actions.txt";
    static final String SETTINGS_FILE = "settings.txt";
    /** The first line of every settings.txt since 2.9. An earlier one can name a caller. */
    static final String WITHOUT_CALLER = "Callers are left out: <filled> or <empty> is all there is about them.\n";

    private static final int MAX_DEEP_PACKAGES = 80;
    private static final int MAX_STRINGS_PER_PACKAGE = 30000;
    private static final int MAX_ACTIONS = 1600;
    private static final Pattern KEYWORDS = Pattern.compile(
            "radio|tuner|\\bdab|fmradio|\\.fm\\b|zlink|z-link|qlink|carlink|carplay|androidauto|autokit|zjinnova|dynavin|"
                    + "canbus|canbox|\\bmcu|launcher|menu|phone|dialer|\\bcall|contacts|\\bhud\\b|obd|vehicle|cluster|meter|instrument|dashboard|kombi|\\bipc|\\bmfd|bluetooth|btphone|carservice|vehicle|steering|\\bswc|gearhead|canlog|\\bcan\\b|\\bair\\b|climate|hvac|testframe|\\bsat\\b|speed|fuel|trip");
    /** Broadcast names kept first when there are more than the limit. */
    private static final Pattern CAR_ACTION = Pattern.compile(
            "(?i)can(bus|box|_)|obd|vehicle|speed|rpm|fuel|consum|mileage|odometer|trip|range|car_?info|mcu|radio|tuner|zlink");
    private static final Pattern PLATFORM_PACKAGE = Pattern.compile(
            "^(android(\\..*)?|com\\.android\\..*|com\\.google\\..*|androidx\\..*|org\\.chromium\\..*)$");
    private static final Pattern SENSITIVE_PROP = Pattern.compile("(?i)(serial|imei|meid|mac|addr|ssid|passw|token|secret|\\.key)");

    static boolean sensitiveProperty(String key) {
        return SENSITIVE_PROP.matcher(key).find();
    }

    interface Progress {
        void update(String text);
    }

    interface Section {
        void run() throws Exception;
    }

    private Scan() {}

    /** Runs every part even if one fails. Returns the parts that failed; scan-status.txt in the report lists them too. */
    static List<String> run(Context c, Progress progress) {
        List<String> failed = new ArrayList<>();
        StringBuilder status = new StringBuilder();
        section(progress, failed, status, "System details", () -> Report.write("system.txt", system(c)));
        section(progress, failed, status, "System properties", () -> Report.write("props.txt", props()));
        section(progress, failed, status, "System services and folders", () -> Report.write("shell.txt", shell()));
        section(progress, failed, status, "System settings", () -> Report.write(SETTINGS_FILE, settings(c)));
        section(progress, failed, status, "Bluetooth and USB", () -> Report.write("connections.txt", connections(c)));
        section(progress, failed, status, "Microphones and audio setup", () -> {
            Report.write("audio/inputs.txt", Audio.inputs(c));
            Audio.configFiles();
        });
        section(progress, failed, status, "Cameras, devices and car data", () -> Peripherals.scan(c));
        section(progress, failed, status, "Installed apps", () -> packages(c, progress));
        Report.write("scan-status.txt", status.toString());
        progress.update(failed.isEmpty() ? "Finished" : "Finished, but these parts failed: " + String.join(", ", failed));
        return failed;
    }

    private static void section(Progress progress, List<String> failed, StringBuilder status, String name, Section section) {
        progress.update(name);
        try {
            section.run();
            status.append("ok\t").append(name).append('\n');
        } catch (Throwable t) {
            failed.add(name);
            status.append("failed\t").append(name).append("\t").append(t).append('\n');
            Report.error("scan: " + name, t);
        }
    }

    /** Which networks the unit is on. Network names are left out; the band matters, because Z-Link uses Wi-Fi too. */
    @SuppressWarnings("deprecation")
    static String network(Context c) {
        StringBuilder s = new StringBuilder();
        android.net.ConnectivityManager cm = c.getSystemService(android.net.ConnectivityManager.class);
        android.net.Network active = cm.getActiveNetwork();
        for (android.net.Network n : cm.getAllNetworks()) {
            android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null) continue;
            s.append(n.equals(active) ? "active " : "other ")
                    .append("wifi=").append(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI))
                    .append(" cellular=").append(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR))
                    .append(" ethernet=").append(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET))
                    .append(" bluetooth=").append(caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_BLUETOOTH))
                    .append(" internet=").append(caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET))
                    .append(" validated=").append(caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED))
                    .append(" metered=").append(!caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED))
                    .append(" down_kbps=").append(caps.getLinkDownstreamBandwidthKbps()).append('\n');
        }
        if (s.length() == 0) s.append("no network\n");
        android.net.wifi.WifiManager wifi = c.getSystemService(android.net.wifi.WifiManager.class);
        if (wifi != null) {
            s.append("wifi enabled=").append(wifi.isWifiEnabled());
            android.net.wifi.WifiInfo info = wifi.getConnectionInfo();
            if (info != null && info.getNetworkId() != -1) {
                s.append(" frequency_mhz=").append(info.getFrequency()).append(" link_mbps=").append(info.getLinkSpeed())
                        .append(" rssi=").append(info.getRssi());
            }
            s.append('\n');
        }
        return s.toString();
    }

    /**
     * Where the unit's own signal bars and battery could come from: a SIM in the unit, or the unit's battery. If neither
     * exists, the Dynavin top bar shows the phone's values over Bluetooth, which the recorder logs as AG_EVENT.
     */
    static String statusBar(Context c) {
        StringBuilder s = new StringBuilder();
        Intent battery = c.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        line(s, "unit battery", battery == null ? "none" : Dump.intent(battery));
        android.telephony.TelephonyManager t = c.getSystemService(android.telephony.TelephonyManager.class);
        if (t == null) {
            line(s, "telephony", "none");
            return s.toString();
        }
        line(s, "phone type", String.valueOf(t.getPhoneType()));
        line(s, "sim state", String.valueOf(t.getSimState()));
        line(s, "network operator", t.getNetworkOperatorName());
        android.telephony.SignalStrength signal = t.getSignalStrength();
        line(s, "signal level (0-4)", signal == null ? "none" : String.valueOf(signal.getLevel()));
        return s.toString();
    }

    private static String system(Context c) {
        StringBuilder s = new StringBuilder();
        PackageManager pm = c.getPackageManager();
        part(s, "Build", () -> {
            line(s, "manufacturer", Build.MANUFACTURER);
            line(s, "brand", Build.BRAND);
            line(s, "model", Build.MODEL);
            line(s, "product", Build.PRODUCT);
            line(s, "device", Build.DEVICE);
            line(s, "board", Build.BOARD);
            line(s, "hardware", Build.HARDWARE);
            line(s, "soc", Build.SOC_MANUFACTURER + " " + Build.SOC_MODEL);
            line(s, "display", Build.DISPLAY);
            line(s, "fingerprint", Build.FINGERPRINT);
            line(s, "type/tags", Build.TYPE + " / " + Build.TAGS);
            line(s, "android", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
            line(s, "security patch", Build.VERSION.SECURITY_PATCH);
            line(s, "abis", Arrays.toString(Build.SUPPORTED_ABIS));
        });
        part(s, "Displays", () -> {
            for (Display d : c.getSystemService(DisplayManager.class).getDisplays()) {
                DisplayMetrics m = new DisplayMetrics();
                d.getRealMetrics(m);
                s.append(d.getDisplayId()).append(" '").append(d.getName()).append("' ").append(m.widthPixels).append('x')
                        .append(m.heightPixels).append(" dpi=").append(m.densityDpi).append(" hz=").append(d.getRefreshRate()).append('\n');
            }
            Configuration cfg = c.getResources().getConfiguration();
            line(s, "dp", cfg.screenWidthDp + "x" + cfg.screenHeightDp + " sw=" + cfg.smallestScreenWidthDp);
            line(s, "night mode", (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES ? "yes" : "no");
            line(s, "ui mode type", String.valueOf(cfg.uiMode & Configuration.UI_MODE_TYPE_MASK));
            line(s, "locale", cfg.getLocales().toLanguageTags());
        });
        part(s, "Permissions granted to this probe", () -> {
            line(s, "bluetooth", String.valueOf(Perms.bluetooth(c)));
            line(s, "notification access", String.valueOf(Perms.notificationAccess(c)));
            line(s, "usage access", String.valueOf(Perms.usageAccess(c)));
            line(s, "location", String.valueOf(Perms.location(c)));
            line(s, "all files", String.valueOf(Perms.allFiles()));
        });
        part(s, "Home apps", () -> {
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            ResolveInfo current = pm.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
            line(s, "current", current == null ? "none" : name(current));
            appendResolved(s, pm.queryIntentActivities(home, PackageManager.MATCH_ALL));
        });
        part(s, "Launchable apps", () -> appendResolved(s, pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL)));
        part(s, "Media browser services", () -> appendResolved(s, pm.queryIntentServices(
                new Intent(MediaBrowserService.SERVICE_INTERFACE), PackageManager.MATCH_ALL)));
        part(s, "Calls", () -> s.append(calls(c)));
        part(s, "Status bar sources", () -> s.append(statusBar(c)));
        part(s, "Media button receivers", () -> appendResolved(s, pm.queryBroadcastReceivers(
                new Intent(Intent.ACTION_MEDIA_BUTTON), PackageManager.MATCH_ALL)));
        part(s, "Music apps", () -> appendResolved(s, pm.queryIntentActivities(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC), PackageManager.MATCH_ALL)));
        part(s, "Input devices", () -> {
            InputManager input = c.getSystemService(InputManager.class);
            for (int id : input.getInputDeviceIds()) {
                InputDevice d = input.getInputDevice(id);
                if (d == null) continue;
                s.append(id).append(" '").append(d.getName()).append("' vendor=").append(d.getVendorId()).append(" product=")
                        .append(d.getProductId()).append(" sources=0x").append(Integer.toHexString(d.getSources()))
                        .append(" external=").append(d.isExternal()).append('\n');
            }
        });
        part(s, "Sensors", () -> {
            for (android.hardware.Sensor sensor : c.getSystemService(android.hardware.SensorManager.class)
                    .getSensorList(android.hardware.Sensor.TYPE_ALL)) {
                s.append(sensor.getStringType()).append(" '").append(sensor.getName()).append("' ").append(sensor.getVendor()).append('\n');
            }
        });
        part(s, "Location sources", () -> {
            for (String provider : c.getSystemService(android.location.LocationManager.class).getAllProviders()) s.append(provider).append('\n');
        });
        part(s, "Storage", () -> {
            for (StorageVolume v : c.getSystemService(StorageManager.class).getStorageVolumes()) {
                s.append(v.getDescription(c)).append(" removable=").append(v.isRemovable()).append(" primary=").append(v.isPrimary())
                        .append(" state=").append(v.getState()).append(" dir=").append(v.getDirectory()).append('\n');
            }
        });
        part(s, "Root indicators (file presence only)", () -> {
            for (String path : new String[] {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su"}) {
                line(s, path, String.valueOf(new File(path).exists()));
            }
        });
        part(s, "Features", () -> {
            List<String> features = new ArrayList<>();
            for (FeatureInfo f : pm.getSystemAvailableFeatures()) if (f.name != null) features.add(f.name);
            Collections.sort(features);
            for (String f : features) s.append(f).append('\n');
        });
        part(s, "Shared libraries", () -> {
            String[] libraries = pm.getSystemSharedLibraryNames();
            if (libraries == null) return;
            Arrays.sort(libraries);
            for (String l : libraries) s.append(l).append('\n');
        });
        return s.toString();
    }

    /** Adds one titled block; a failure is noted in place so the rest of the report survives. */
    static void part(StringBuilder s, String title, Section body) {
        s.append("\n== ").append(title).append(" ==\n");
        try {
            body.run();
        } catch (Throwable t) {
            s.append("unavailable: ").append(t).append('\n');
            Report.error("scan: " + title, t);
        }
    }

    private static void appendResolved(StringBuilder s, List<ResolveInfo> list) {
        for (ResolveInfo r : list) s.append(name(r)).append('\n');
    }

    private static String name(ResolveInfo r) {
        if (r.activityInfo != null) return r.activityInfo.packageName + "/" + r.activityInfo.name;
        if (r.serviceInfo != null) return r.serviceInfo.packageName + "/" + r.serviceInfo.name;
        return r.toString();
    }

    private static void line(StringBuilder s, String key, String value) {
        s.append(key).append(": ").append(value).append('\n');
    }

    private static String props() {
        StringBuilder s = new StringBuilder();
        part(s, "System properties", () -> {
            for (String line : exec(10, "getprop").split("\n")) {
                int split = line.indexOf("]: [");
                String key = split > 1 ? line.substring(1, split) : line;
                s.append(sensitiveProperty(key) ? "[" + key + "]: <redacted>" : Redact.text(line)).append('\n');
            }
        });
        return s.toString();
    }

    private static String shell() {
        String[][] commands = {
                {"id"}, {"getenforce"}, {"service", "list"},
                {"ls", "-l", "/system/app", "/system/priv-app", "/product/app", "/product/priv-app",
                        "/system_ext/app", "/system_ext/priv-app", "/vendor/app", "/system/framework"},
                {"ls", "-l", "/system/etc/permissions", "/vendor/etc/permissions", "/product/etc/permissions"},
                {"ls", "-l", "/dev"},
        };
        StringBuilder s = new StringBuilder();
        for (String[] command : commands) {
            s.append("$ ").append(String.join(" ", command)).append('\n');
            try {
                s.append(Redact.mac(exec(10, command))).append('\n');
            } catch (Throwable t) {
                s.append("failed: ").append(t).append('\n');
            }
        }
        return s.toString();
    }

    /** Runs a command with a time limit and returns at most 2 MB of its output. */
    static String exec(int timeoutSeconds, String... command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Thread reader = new Thread(() -> {
            byte[] buffer = new byte[16384];
            try (InputStream in = process.getInputStream()) {
                int n;
                while ((n = in.read(buffer)) > 0) {
                    synchronized (out) {
                        if (out.size() < 2 * 1024 * 1024) out.write(buffer, 0, n);
                    }
                }
            } catch (Exception ignored) {
                // The process was stopped at the time limit.
            }
        });
        reader.start();
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) process.destroyForcibly();
        reader.join(2000);
        synchronized (out) {
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String settings(Context c) {
        StringBuilder s = new StringBuilder(WITHOUT_CALLER);
        for (String table : new String[] {"system", "global", "secure"}) {
            s.append("== ").append(table).append(" ==\n");
            try (Cursor cursor = c.getContentResolver().query(Uri.parse("content://settings/" + table),
                    new String[] {"name", "value"}, null, null, null)) {
                while (cursor != null && cursor.moveToNext()) {
                    String key = cursor.getString(0);
                    s.append(key).append('=').append(Redact.setting(key, cursor.getString(1))).append('\n');
                }
            } catch (Throwable t) {
                s.append("unreadable: ").append(t).append('\n');
            }
        }
        return s.toString();
    }

    static final String IN_CALL_SERVICE = "android.telecom.InCallService";
    static final String CONNECTION_SERVICE = "android.telecom.ConnectionService";

    /** How calls are handled: through Android's own call system (Telecom), which a new phone app can join, or around it. */
    static String calls(Context c) {
        StringBuilder s = new StringBuilder();
        PackageManager pm = c.getPackageManager();
        for (String f : new String[] {PackageManager.FEATURE_TELECOM, PackageManager.FEATURE_CONNECTION_SERVICE, PackageManager.FEATURE_TELEPHONY}) {
            line(s, f, String.valueOf(pm.hasSystemFeature(f)));
        }
        try {
            android.telecom.TelecomManager telecom = c.getSystemService(android.telecom.TelecomManager.class);
            line(s, "default dialer", telecom == null ? "no telecom" : telecom.getDefaultDialerPackage());
            line(s, "system dialer", telecom == null ? "no telecom" : telecom.getSystemDialerPackage());
            if (telecom != null && Perms.phoneState(c)) {
                for (android.telecom.PhoneAccountHandle h : telecom.getCallCapablePhoneAccounts()) {
                    android.telecom.PhoneAccount a = telecom.getPhoneAccount(h);
                    s.append("call account ").append(h.getComponentName().flattenToShortString()).append(" id=")
                            .append(Redact.text(h.getId())).append(" label=").append(a == null ? "?" : a.getLabel())
                            .append(" enabled=").append(a != null && a.isEnabled()).append('\n');
                }
                line(s, "in call now", String.valueOf(telecom.isInCall()));
            } else {
                line(s, "call accounts", "phone permission missing");
            }
        } catch (Throwable t) {
            s.append("telecom failed: ").append(t).append('\n');
        }
        try {
            android.app.role.RoleManager roles = c.getSystemService(android.app.role.RoleManager.class);
            line(s, "dialer role available", String.valueOf(roles != null && roles.isRoleAvailable(android.app.role.RoleManager.ROLE_DIALER)));
        } catch (Throwable t) {
            s.append("roles failed: ").append(t).append('\n');
        }
        s.append("-- call screens (InCallService) --\n");
        appendResolved(s, pm.queryIntentServices(new Intent(IN_CALL_SERVICE), PackageManager.MATCH_ALL));
        s.append("-- call providers (ConnectionService) --\n");
        appendResolved(s, pm.queryIntentServices(new Intent(CONNECTION_SERVICE), PackageManager.MATCH_ALL));
        s.append("-- dialers --\n");
        appendResolved(s, pm.queryIntentActivities(new Intent(Intent.ACTION_DIAL), PackageManager.MATCH_ALL));
        return s.toString();
    }

    /** Which home app is the default and which processes are visible; used for the info display test. */
    static String homeState(Context c) {
        StringBuilder s = new StringBuilder("== Home ==\n");
        try {
            PackageManager pm = c.getPackageManager();
            ResolveInfo current = pm.resolveActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                    PackageManager.MATCH_DEFAULT_ONLY);
            line(s, "default home", current == null ? "none" : name(current));
        } catch (Throwable t) {
            s.append("failed: ").append(t).append('\n');
        }
        s.append("== Processes ==\n");
        try {
            String ps = exec(8, "ps", "-A", "-o", "USER,PID,PPID,NAME");
            if (ps.trim().split("\n").length < 3) ps = exec(8, "ps", "-A");
            s.append(ps);
        } catch (Throwable t) {
            s.append("ps failed: ").append(t).append('\n');
        }
        return s.toString();
    }

    /** Current Bluetooth, USB and network state; also used for before/after snapshots during phone tests. */
    static String connections(Context c) {
        StringBuilder s = new StringBuilder("== Bluetooth ==\n");
        try {
            if (!Perms.bluetooth(c)) {
                s.append("no Bluetooth permission\n");
            } else {
                BluetoothAdapter adapter = c.getSystemService(BluetoothManager.class).getAdapter();
                if (adapter == null) {
                    s.append("Android reports no Bluetooth adapter\n");
                } else {
                    line(s, "enabled", String.valueOf(adapter.isEnabled()));
                    line(s, "name", adapter.getName());
                    for (BluetoothDevice d : adapter.getBondedDevices()) {
                        s.append("paired ").append(Dump.device(d)).append(" type=").append(d.getType())
                                .append(" connected=").append(isConnected(d));
                        BluetoothClass cls = d.getBluetoothClass();
                        if (cls != null) s.append(" class=0x").append(Integer.toHexString(cls.getDeviceClass()));
                        ParcelUuid[] uuids = d.getUuids();
                        if (uuids != null) s.append(" uuids=").append(Arrays.toString(uuids));
                        s.append('\n');
                    }
                }
            }
        } catch (Throwable t) {
            s.append("failed: ").append(t).append('\n');
        }
        s.append("\n== USB devices ==\n");
        try {
            for (UsbDevice d : c.getSystemService(UsbManager.class).getDeviceList().values()) s.append(usb(d)).append('\n');
        } catch (Throwable t) {
            s.append("failed: ").append(t).append('\n');
        }
        s.append("\n== Network interfaces ==\n").append(interfaces()).append('\n');
        return s.toString();
    }

    private static String isConnected(BluetoothDevice d) {
        try {
            return String.valueOf(BluetoothDevice.class.getMethod("isConnected").invoke(d));
        } catch (Throwable t) {
            return "unknown";
        }
    }

    static String usb(UsbDevice d) {
        return String.format("%04x:%04x class=%d '%s' '%s'", d.getVendorId(), d.getProductId(), d.getDeviceClass(),
                d.getManufacturerName(), d.getProductName());
    }

    static String interfaces() {
        try {
            List<String> names = new ArrayList<>();
            for (NetworkInterface n : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (n.isUp()) names.add(n.getName());
            }
            Collections.sort(names);
            return "up: " + names;
        } catch (Throwable t) {
            return "unreadable: " + t.getClass().getSimpleName();
        }
    }

    private static void packages(Context c, Progress progress) throws Exception {
        PackageManager pm = c.getPackageManager();
        List<PackageInfo> all = pm.getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS);
        Set<String> selected = new TreeSet<>();
        selected.add(Prefs.get(c).getString(Prefs.RADIO_APP, ""));
        selected.add(Prefs.get(c).getString(Prefs.PHONE_APP, ""));
        selected.add(Prefs.get(c).getString(Prefs.HOME_APP, ""));
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_ALL)) {
            selected.add(r.activityInfo.packageName);
        }
        for (ResolveInfo r : pm.queryIntentActivities(new Intent(Intent.ACTION_DIAL), PackageManager.MATCH_ALL)) {
            selected.add(r.activityInfo.packageName);
        }
        for (String action : new String[] {IN_CALL_SERVICE, CONNECTION_SERVICE}) {
            for (ResolveInfo r : pm.queryIntentServices(new Intent(action), PackageManager.MATCH_ALL)) selected.add(r.serviceInfo.packageName);
        }

        StringBuilder table = new StringBuilder("package\tlabel\tversion\tsystem\tupdated\ttarget\tinstaller\tenabled\tapk\tdeep\n");
        List<ApplicationInfo> deep = new ArrayList<>();
        // Chosen apps first, then apps whose name suggests car functions, so the deep-scan limit drops only unrelated apps.
        all = new ArrayList<>(all);
        java.util.Map<String, Integer> rank = new java.util.HashMap<>();
        for (PackageInfo p : all) {
            ApplicationInfo ai = p.applicationInfo;
            if (ai == null) continue;
            String haystack = (ai.packageName + " " + ai.loadLabel(pm)).toLowerCase();
            rank.put(p.packageName, selected.contains(ai.packageName) ? 0 : KEYWORDS.matcher(haystack).find() ? 1 : 2);
        }
        Collections.sort(all, (a, b) -> Integer.compare(rank.getOrDefault(a.packageName, 3), rank.getOrDefault(b.packageName, 3)));
        for (PackageInfo p : all) {
            ApplicationInfo ai = p.applicationInfo;
            if (ai == null) continue;
            String label = String.valueOf(ai.loadLabel(pm));
            boolean isDeep = selected.contains(ai.packageName) || (deep.size() < MAX_DEEP_PACKAGES && deepScan(ai, label, selected));
            if (isDeep) deep.add(ai);
            table.append(p.packageName).append('\t').append(label).append('\t').append(p.versionName).append('\t')
                    .append((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0).append('\t')
                    .append((ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0).append('\t')
                    .append(ai.targetSdkVersion).append('\t').append(installer(pm, p.packageName)).append('\t')
                    .append(ai.enabled).append('\t').append(ai.sourceDir).append('\t').append(isDeep).append('\n');
        }
        Report.write("packages.tsv", table.toString());

        Set<String> actions = new TreeSet<>();
        String platformCert = certificate(pm, "android");
        int done = 0;
        for (ApplicationInfo ai : deep) {
            progress.update("Reading apps: " + (++done) + " of " + deep.size());
            String pkg = ai.packageName;
            try {
                Report.write("components/" + pkg + ".txt", components(pm, pkg, platformCert));
            } catch (Throwable t) {
                Report.error("components " + pkg, t);
            }
            try {
                saveManifest(c, ai, actions);
            } catch (Throwable t) {
                Report.error("manifest " + pkg, t);
            }
            try {
                saveStrings(ai, actions);
            } catch (Throwable t) {
                Report.error("strings " + pkg, t);
            }
        }
        List<String> limited = new ArrayList<>(actions);
        Collections.sort(limited, (a, b) -> Boolean.compare(CAR_ACTION.matcher(b).find(), CAR_ACTION.matcher(a).find()));
        if (limited.size() > MAX_ACTIONS) limited = limited.subList(0, MAX_ACTIONS);
        Report.write(ACTIONS_FILE, String.join("\n", limited) + "\n");
    }

    private static boolean deepScan(ApplicationInfo ai, String label, Set<String> selected) {
        if (selected.contains(ai.packageName)) return true;
        if (KEYWORDS.matcher((ai.packageName + " " + label).toLowerCase()).find()) return true;
        return (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 && !PLATFORM_PACKAGE.matcher(ai.packageName).matches();
    }

    private static String installer(PackageManager pm, String pkg) {
        try {
            return String.valueOf(pm.getInstallSourceInfo(pkg).getInstallingPackageName());
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static String certificate(PackageManager pm, String pkg) {
        try {
            PackageInfo p = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES);
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(p.signingInfo.getApkContentsSigners()[0].toByteArray());
            StringBuilder s = new StringBuilder();
            for (byte b : hash) s.append(String.format("%02x", b));
            return s.toString();
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private static String components(PackageManager pm, String pkg, String platformCert) throws Exception {
        int flags = PackageManager.GET_ACTIVITIES | PackageManager.GET_SERVICES | PackageManager.GET_RECEIVERS
                | PackageManager.GET_PROVIDERS | PackageManager.GET_PERMISSIONS | PackageManager.GET_META_DATA
                | PackageManager.MATCH_DISABLED_COMPONENTS;
        PackageInfo p = pm.getPackageInfo(pkg, flags);
        StringBuilder s = new StringBuilder();
        line(s, "package", pkg);
        line(s, "version", p.versionName + " (" + p.getLongVersionCode() + ")");
        line(s, "sharedUserId", p.sharedUserId);
        line(s, "uid", String.valueOf(p.applicationInfo.uid));
        String cert = certificate(pm, pkg);
        line(s, "signing certificate", cert);
        line(s, "signed with platform key", String.valueOf(cert.equals(platformCert)));
        line(s, "meta-data", Dump.bundle(p.applicationInfo.metaData, 0));
        s.append("\n== Activities ==\n");
        if (p.activities != null) for (ActivityInfo a : p.activities) component(s, a.name, a.exported, a.permission, a.enabled);
        s.append("\n== Services ==\n");
        if (p.services != null) for (ServiceInfo a : p.services) component(s, a.name, a.exported, a.permission, a.enabled);
        s.append("\n== Receivers ==\n");
        if (p.receivers != null) for (ActivityInfo a : p.receivers) component(s, a.name, a.exported, a.permission, a.enabled);
        s.append("\n== Providers ==\n");
        if (p.providers != null) {
            for (ProviderInfo a : p.providers) {
                s.append(a.name).append(" authority=").append(a.authority).append(" exported=").append(a.exported)
                        .append(" read=").append(a.readPermission).append(" write=").append(a.writePermission).append('\n');
            }
        }
        s.append("\n== Permissions declared ==\n");
        if (p.permissions != null) {
            for (PermissionInfo i : p.permissions) s.append(i.name).append(" protection=").append(i.getProtection()).append('\n');
        }
        s.append("\n== Permissions requested ==\n");
        if (p.requestedPermissions != null) for (String r : p.requestedPermissions) s.append(r).append('\n');
        return s.toString();
    }

    private static void component(StringBuilder s, String name, boolean exported, String permission, boolean enabled) {
        s.append(name).append(" exported=").append(exported).append(" permission=").append(permission)
                .append(" enabled=").append(enabled).append('\n');
    }

    private static void saveManifest(Context c, ApplicationInfo ai, Set<String> actions) throws Exception {
        try (ZipFile zip = new ZipFile(ai.sourceDir)) {
            ZipEntry entry = zip.getEntry("AndroidManifest.xml");
            if (entry != null) {
                try (InputStream in = zip.getInputStream(entry)) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buffer = new byte[16384];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                    Report.writeBytes("manifests/" + ai.packageName + ".axml", out.toByteArray());
                }
            }
        }
        Context other = c.createPackageContext(ai.packageName, 0);
        StringBuilder s = new StringBuilder();
        try (XmlResourceParser x = other.getAssets().openXmlResourceParser("AndroidManifest.xml")) {
            int depth = 0;
            for (int type = x.next(); type != XmlPullParser.END_DOCUMENT; type = x.next()) {
                if (type == XmlPullParser.END_TAG) depth--;
                if (type != XmlPullParser.START_TAG) continue;
                for (int i = 0; i < depth; i++) s.append("  ");
                s.append('<').append(x.getName());
                for (int i = 0; i < x.getAttributeCount(); i++) {
                    String value = x.getAttributeValue(i);
                    s.append(' ').append(x.getAttributeName(i)).append("=\"").append(value).append('"');
                    if ("action".equals(x.getName()) && "name".equals(x.getAttributeName(i)) && value != null
                            && !value.startsWith("android.")) {
                        actions.add(value);
                    }
                }
                s.append(">\n");
                depth++;
            }
        }
        Report.write("manifests/" + ai.packageName + ".xml", s.toString());
    }

    private static void saveStrings(ApplicationInfo ai, Set<String> actions) throws Exception {
        Set<String> all = DexStrings.fromApk(ai.sourceDir, v -> DexStrings.actionCandidate(v) || DexStrings.useful(v));
        StringBuilder s = new StringBuilder();
        int kept = 0;
        for (String value : all) {
            if (DexStrings.actionCandidate(value)) actions.add(value);
            if (kept < MAX_STRINGS_PER_PACKAGE && DexStrings.useful(value)) {
                s.append(Redact.mac(value)).append('\n');
                kept++;
            }
        }
        Report.write("strings/" + ai.packageName + ".txt", s.toString());
    }

    static ComponentName listenerComponent(Context c) {
        return new ComponentName(c, ProbeNotificationListener.class);
    }
}
