package net.lipkau.binnacle.probe;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.location.GnssCapabilities;
import android.location.GnssStatus;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;

import java.io.File;
import java.util.Arrays;
import java.util.TreeSet;

/**
 * Which cameras, kernel devices, car data paths, GNSS and USB devices the unit has, and which of them an ordinary app
 * could use directly. Writes hardware/*.txt and, from all of them, hardware/summary.txt.
 */
final class Peripherals {
    static final String SUMMARY = "hardware/summary.txt";
    static final String CAMERAS = "hardware/cameras.txt";
    static final String DEVICES = "hardware/devices.txt";
    static final String CAR_DATA = "hardware/car-data.txt";
    static final int GNSS_SECONDS = 10;
    /** PackageManager.FEATURE_BROADCAST_RADIO, which the SDK hides as a system API. */
    private static final String BROADCAST_RADIO = "android.hardware.broadcastradio";
    private static final String[] CAR_PACKAGES = {"com.android.car", "com.android.car.updatable", "com.android.car.carlauncher"};

    private Peripherals() {}

    static void scan(Context c) {
        Hardware.Found found = new Hardware.Found();
        StringBuilder cameras = new StringBuilder();
        Scan.part(cameras, "Camera API", () -> found.cameras.addAll(Cameras.describe(c, cameras)));
        Report.write(CAMERAS, cameras.toString());

        StringBuilder devices = new StringBuilder();
        Scan.part(devices, "Kernel", () -> {
            found.nodes = Hardware.nodes(new File("/dev"));
            found.classes = Hardware.classes(new File("/sys/class"));
            devices.append(Hardware.describe(found.nodes, found.classes));
        });
        Report.write(DEVICES, devices.toString());

        StringBuilder car = new StringBuilder();
        Scan.part(car, "Android Automotive", () -> automotive(c, found, car));
        Scan.part(car, "Services for car data, radio and cameras", () -> {
            found.serviceList = Scan.exec(10, "service", "list");
            for (java.util.regex.Pattern p : new java.util.regex.Pattern[] {Hardware.CAR_SERVICE, Hardware.VEHICLE_HAL, Hardware.RADIO_HAL,
                    Hardware.EVS, Hardware.CAMERA_SERVICE}) {
                for (String name : Hardware.services(found.serviceList, p)) car.append(name).append('\n');
            }
            car.append(BROADCAST_RADIO).append(": ").append(c.getPackageManager().hasSystemFeature(BROADCAST_RADIO)).append('\n');
        });
        Scan.part(car, "GNSS", () -> gnss(c, found, car));
        Scan.part(car, "USB devices and their interfaces", () -> usb(c, found, car));
        Scan.part(car, "Sensors", () -> {
            SensorManager sensors = c.getSystemService(SensorManager.class);
            TreeSet<String> types = new TreeSet<>();
            int n = 0;
            for (Sensor s : sensors.getSensorList(Sensor.TYPE_ALL)) {
                n++;
                types.add(s.getStringType().replace("android.sensor.", ""));
            }
            found.sensors = n;
            found.sensorTypes = String.join(", ", types);
            car.append("count: ").append(n).append(" (names are in system.txt)\n");
            car.append("dynamic sensor discovery: ").append(sensors.isDynamicSensorDiscoverySupported()).append('\n');
        });
        Report.write(CAR_DATA, car.toString());
        Report.write(SUMMARY, Hardware.summary(found));
    }

    private static void automotive(Context c, Hardware.Found found, StringBuilder s) {
        PackageManager pm = c.getPackageManager();
        found.automotive = pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE);
        s.append(PackageManager.FEATURE_AUTOMOTIVE).append(": ").append(found.automotive).append('\n');
        String[] libraries = pm.getSystemSharedLibraryNames();
        found.carLibrary = libraries != null && Arrays.asList(libraries).contains("android.car");
        s.append("android.car library: ").append(found.carLibrary).append('\n');
        for (String pkg : CAR_PACKAGES) {
            boolean installed;
            try {
                pm.getPackageInfo(pkg, 0);
                installed = true;
            } catch (PackageManager.NameNotFoundException e) {
                installed = false;
            }
            s.append(pkg).append(" installed: ").append(installed).append('\n');
        }
    }

    /**
     * What the receiver can do and which satellites it sees in a short sample. The positions the sample produces are
     * dropped unread, and satellite directions are not kept either.
     */
    private static void gnss(Context c, Hardware.Found found, StringBuilder s) throws InterruptedException {
        LocationManager lm = c.getSystemService(LocationManager.class);
        String model = Redact.text(String.valueOf(lm.getGnssHardwareModelName()));
        s.append("hardware model: ").append(model).append('\n');
        s.append("hardware year: ").append(lm.getGnssYearOfHardware()).append('\n');
        String capabilities = "unknown";
        if (Build.VERSION.SDK_INT >= 31) {
            GnssCapabilities g = lm.getGnssCapabilities();
            capabilities = "measurements=" + g.hasMeasurements() + " navigation_messages=" + g.hasNavigationMessages()
                    + " antenna_info=" + g.hasAntennaInfo() + " corrections=" + g.hasMeasurementCorrections()
                    + " low_power=" + g.hasLowPowerMode() + " satellite_blocklist=" + g.hasSatelliteBlocklist()
                    + " geofencing=" + g.hasGeofencing() + " msa=" + g.hasMsa() + " msb=" + g.hasMsb();
            if (Build.VERSION.SDK_INT >= 33) capabilities += " satellite_pvt=" + g.hasSatellitePvt();
            if (Build.VERSION.SDK_INT >= 34) capabilities += " signal_types=" + g.getGnssSignalTypes();
        }
        s.append("capabilities: ").append(capabilities).append('\n');
        if (!Perms.location(c)) {
            found.gnss = "model " + model + "; satellites not sampled: no location permission (the drive test in step 12 asks for it)";
            s.append("sample: skipped, no location permission\n");
            return;
        }
        if (!lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            found.gnss = "model " + model + "; satellites not sampled: GPS is off";
            s.append("sample: skipped, GPS is off\n");
            return;
        }
        Hardware.Sky sky = new Hardware.Sky();
        HandlerThread thread = new HandlerThread("gnss");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        GnssStatus.Callback callback = new GnssStatus.Callback() {
            @Override public void onSatelliteStatusChanged(GnssStatus status) {
                sky.begin();
                for (int i = 0; i < status.getSatelliteCount(); i++) {
                    sky.add(status.getConstellationType(i), status.usedInFix(i), status.getCn0DbHz(i),
                            status.hasCarrierFrequencyHz(i) ? status.getCarrierFrequencyHz(i) : 0);
                }
            }

            @Override public void onFirstFix(int ttffMillis) {
                sky.firstFixMillis = ttffMillis;
            }
        };
        // GnssStatus only arrives while the receiver runs, so the sample asks for positions and drops each one unread.
        LocationListener ignore = new LocationListener() {
            @Override public void onLocationChanged(Location location) { }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) { }
            @SuppressWarnings("deprecation")
            @Override public void onStatusChanged(String provider, int status, Bundle extras) { }
        };
        try {
            lm.registerGnssStatusCallback(callback, handler);
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000, 0, ignore, thread.getLooper());
            Thread.sleep(GNSS_SECONDS * 1000L);
        } finally {
            lm.removeUpdates(ignore);
            lm.unregisterGnssStatusCallback(callback);
            thread.quitSafely();
        }
        String sample = sky.summary();
        s.append("sample (").append(GNSS_SECONDS).append(" s): ").append(sample).append('\n');
        found.gnss = "model " + model + "; " + sample;
    }

    private static void usb(Context c, Hardware.Found found, StringBuilder s) {
        found.usbHost = c.getPackageManager().hasSystemFeature(PackageManager.FEATURE_USB_HOST);
        s.append(PackageManager.FEATURE_USB_HOST).append(": ").append(found.usbHost).append('\n');
        UsbManager usb = c.getSystemService(UsbManager.class);
        for (UsbDevice d : usb.getDeviceList().values()) {
            File node = new File(d.getDeviceName());
            // The serial number is never read: it needs permission and identifies the device.
            StringBuilder line = new StringBuilder(Redact.text(Scan.usb(d))).append(" node=").append(d.getDeviceName())
                    .append(' ').append(node.canRead() ? "r" : "-").append(node.canWrite() ? "w" : "-")
                    .append(" permission=").append(usb.hasPermission(d));
            TreeSet<String> classes = new TreeSet<>();
            StringBuilder interfaces = new StringBuilder();
            for (int i = 0; i < d.getInterfaceCount(); i++) {
                UsbInterface in = d.getInterface(i);
                classes.add(Hardware.usbClass(in.getInterfaceClass()));
                interfaces.append("  interface ").append(i).append(" class=").append(Hardware.usbClass(in.getInterfaceClass()))
                        .append(" subclass=").append(in.getInterfaceSubclass()).append(" protocol=").append(in.getInterfaceProtocol())
                        .append(" endpoints=").append(in.getEndpointCount()).append(" name=").append(Redact.text(String.valueOf(in.getName())))
                        .append('\n');
            }
            line.append(" interfaces=").append(classes);
            s.append(line).append('\n').append(interfaces);
            found.usb.add(line.toString());
        }
    }
}
