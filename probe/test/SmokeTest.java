package net.lipkau.binnacle.probe;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlertDialog;
import android.app.Application;
import android.app.NotificationManager;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.location.Location;
import android.media.MediaMetadata;
import android.location.LocationManager;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;

import com.google.zxing.BinaryBitmap;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.Crash;
import net.lipkau.binnacle.shared.DeviceKey;

import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowCameraCharacteristics;
import org.robolectric.shadows.ShadowCameraManager;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowNetworkCapabilities;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.SequenceInputStream;
import java.net.ConnectException;
import java.net.ProtocolException;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.cert.Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import javax.net.ssl.HttpsURLConnection;

/** Walks the whole app on a simulated Android 14 and taps every button on every step. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = ProbeApp.class, qualifiers = "w853dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class SmokeTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        RecorderService.instance = null;
        installLaunchable("com.vendor.dabradio", "DAB Radio");
        installLaunchable("com.zjinnova.zlink", "ZLink");
        installHome("com.vendor.launcher", "Car Home");
        installLaunchable("com.vendor.hud", "HUD");
        for (Updater u : new Updater[] {Updater.PROBE, Updater.LAUNCHER}) {
            u.offered = null;
            u.downloaded = null;
            u.status = "";
        }
    }

    /** A system home app with one open and one protected service. */
    private void installHome(String pkg, String label) {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = pkg;
        ai.nonLocalizedLabel = label;
        ai.flags = ApplicationInfo.FLAG_SYSTEM;
        ai.sourceDir = "/nonexistent/" + pkg + ".apk";
        ServiceInfo open = new ServiceInfo();
        open.packageName = pkg;
        open.name = pkg + ".CanService";
        open.exported = true;
        open.applicationInfo = ai;
        ServiceInfo locked = new ServiceInfo();
        locked.packageName = pkg;
        locked.name = pkg + ".Locked";
        locked.exported = true;
        locked.permission = "com.vendor.PRIVATE";
        locked.applicationInfo = ai;
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        pi.applicationInfo = ai;
        pi.services = new ServiceInfo[] {open, locked};
        shadowOf(app.getPackageManager()).installPackage(pi);
        ActivityInfo activity = new ActivityInfo();
        activity.packageName = pkg;
        activity.name = pkg + ".Home";
        activity.applicationInfo = ai;
        activity.nonLocalizedLabel = label;
        ResolveInfo resolve = new ResolveInfo();
        resolve.activityInfo = activity;
        resolve.nonLocalizedLabel = label;
        shadowOf(app.getPackageManager()).addResolveInfoForIntent(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), resolve);
    }

    private void installLaunchable(String pkg, String label) {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = pkg;
        ai.name = label;
        ai.nonLocalizedLabel = label;
        ai.flags = ApplicationInfo.FLAG_SYSTEM;
        ai.sourceDir = "/nonexistent/" + pkg + ".apk";
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        pi.applicationInfo = ai;
        shadowOf(app.getPackageManager()).installPackage(pi);
        ActivityInfo activity = new ActivityInfo();
        activity.packageName = pkg;
        activity.name = pkg + ".Main";
        activity.applicationInfo = ai;
        activity.nonLocalizedLabel = label;
        ResolveInfo resolve = new ResolveInfo();
        resolve.activityInfo = activity;
        resolve.nonLocalizedLabel = label;
        shadowOf(app.getPackageManager()).addResolveInfoForIntent(
                new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), resolve);
        Intent launch = new Intent(Intent.ACTION_MAIN).setPackage(pkg).addCategory(Intent.CATEGORY_LAUNCHER);
        shadowOf(app.getPackageManager()).addResolveInfoForIntent(launch, resolve);
    }

    private void grantEverything() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.POST_NOTIFICATIONS);
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationListenerAccessGranted(
                new ComponentName(app, ProbeNotificationListener.class), true);
    }

    @Test
    public void everyStepWorksWithoutAnyPermission() throws Exception {
        walkAllSteps();
    }

    @Test
    public void everyStepWorksWithPermissions() throws Exception {
        grantEverything();
        walkAllSteps();
    }

    private void walkAllSteps() throws Exception {
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 0).apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        MainActivity activity = controller.get();
        Set<String> titlesSeen = new HashSet<>();
        for (int step = 0; step < 13; step++) {
            idle();
            for (Button b : buttons(activity.getWindow().getDecorView())) {
                String label = b.getText().toString();
                if (label.equals("Next") || label.equals("Back") || label.startsWith("Go to step")) continue;
                b.performClick();
                idle();
            }
            controller.pause().resume();
            idle();
            titlesSeen.add(Prefs.get(app).getInt(Prefs.STEP, -1) + "");
            if (step < 12) find(activity.getWindow().getDecorView(), "Next").performClick();
        }
        waitForBackgroundWork();
        controller.pause().stop().destroy();
        assertEquals("all thirteen steps visited", 13, titlesSeen.size());
        assertNoCrash();
    }

    @Test
    public void radioCheckShowsTheCurrentPictureAndNeverReusesIt() {
        Bitmap art = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888);
        RadioSample sample = RadioSample.read(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Station")
                .putString("vendor.dab.text", "Now: One. Next: Two")
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 1000).build());
        assertEquals(art, sample.picture);
        assertTrue(sample.summary, sample.summary.contains("Station"));
        assertTrue(sample.summary, sample.summary.contains("Now: One. Next: Two"));
        assertTrue(sample.summary, sample.summary.contains("64 × 48"));

        RadioSample link = RadioSample.read(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_ART_URI, "content://private/art").build());
        assertNull(link.picture);
        assertTrue(link.summary, link.summary.contains("link only"));
        assertFalse(link.summary, link.summary.contains("private"));
        assertNull(RadioSample.read(null).picture);
        assertTrue(RadioSample.read(new MediaMetadata.Builder().build()).summary.contains("No picture"));
    }

    @Test
    public void appsAreDetected() {
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 1).apply();
        Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        assertEquals("com.vendor.dabradio", Prefs.get(app).getString(Prefs.RADIO_APP, null));
        assertEquals("com.zjinnova.zlink", Prefs.get(app).getString(Prefs.PHONE_APP, null));
        assertEquals("com.vendor.launcher", Prefs.get(app).getString(Prefs.HOME_APP, null));
    }

    @Test
    public void infoDisplayAsksAboutNewInformationAndTouchesNoService() throws Exception {
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 10).putString(Prefs.STEP_NAME, "Test the info display")
                .putString(Prefs.HOME_APP, "com.vendor.launcher").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        List<String> texts = new ArrayList<>();
        texts(root, texts);
        int callers = 0;
        for (String t : texts) if (t.startsWith("Call the Pixel from the iPhone. Does it show the caller?")) callers++;
        assertEquals("caller asked with each home app: " + texts, 2, callers);
        for (Button b : buttons(root)) {
            String label = b.getText().toString();
            assertFalse("no service tests: " + label, label.contains("service") || label.contains("HUD"));
        }
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void driveKeepsPositionButNoText() throws Exception {
        grantEverything();
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION);
        LocationManager locations = app.getSystemService(LocationManager.class);
        shadowOf(locations).setProviderEnabled(LocationManager.GPS_PROVIDER, true);
        Report.write(Scan.ACTIONS_FILE, "com.vendor.can.SPEED\n");
        Report.flush();
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 11).putString(Prefs.STEP_NAME, "Record a drive")
                .putBoolean(Prefs.SCAN_DONE, true).apply();
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        idleFor(Duration.ofSeconds(1));
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        find(root, "Start recording the drive").performClick();
        assertTrue("drive started", service.get().driveRunning());
        assertTrue("numbers only", Report.driving());
        assertTrue("survives a restart", Prefs.get(app).getBoolean(Prefs.DRIVE_OPEN, false));

        for (int i = 0; i < 20; i++) {
            idleFor(Duration.ofSeconds(1));
            Location l = new Location(LocationManager.GPS_PROVIDER);
            l.setLatitude(50.110922 + i * 0.000125);
            l.setLongitude(8.682127);
            l.setAccuracy(5);
            l.setSpeed(13.9f);
            l.setTime(System.currentTimeMillis());
            l.setElapsedRealtimeNanos(android.os.SystemClock.elapsedRealtimeNanos());
            shadowOf(locations).simulateLocation(l);
            android.os.Bundle nested = new android.os.Bundle();
            nested.putInt("rpm", 1800 + i);
            nested.putDouble("latitude", 50.110922);
            app.sendBroadcast(new Intent("com.vendor.can.SPEED").putExtra("speed", 50 + i).putExtra("roadName", "Hauptweg")
                    .putExtra("info", "links auf Hauptweg").putExtra("pos", l).putExtra("x", 50.110922).putExtra("sub", nested));
            idle();
        }
        Report.event("MEDIA", "Hauptweg");
        find(root, "I'm parked: finish the drive").performClick();
        assertTrue("cannot finish while moving", service.get().driveRunning());
        // Long enough to stop counting as moving (3 s) and for the 2-second check to call the signal lost (5 s).
        idleFor(Duration.ofSeconds(8));
        find(root, "I'm parked: finish the drive").performClick();
        idle();
        assertFalse("drive ended", service.get().driveRunning());
        assertFalse("normal recording again", Report.driving());
        assertFalse("flag cleared", Prefs.get(app).getBoolean(Prefs.DRIVE_OPEN, true));
        Report.event("MEDIA", "after the drive");
        Report.flush();

        File[] drives = new File(Report.dir(), Drive.FOLDER).listFiles();
        assertEquals("one drive file", 1, drives.length);
        String drive = new String(Files.readAllBytes(drives[0].toPath()), StandardCharsets.UTF_8);
        assertTrue("gps speed: " + drive, drive.contains("gps\tspeed_kmh\t50.0"));
        assertTrue("gps position: " + drive, drive.contains("gps\tlat\t50.1109220") && drive.contains("gps\tlon\t8.6821270"));
        assertTrue("vendor position kept as sent", drive.contains("com.vendor.can.SPEED\tx\t50.110922"));
        assertTrue("signal loss noted", drive.contains("gps\tsignal\tlost"));
        assertTrue("vendor speed: " + drive, drive.contains("com.vendor.can.SPEED\tspeed\t69"));
        assertTrue("nested value", drive.contains("com.vendor.can.SPEED\tsub.rpm\t18"));
        assertTrue("nested position", drive.contains("com.vendor.can.SPEED\tsub.latitude\t50.110922"));
        assertTrue("distance about 264 m: " + drive, drive.contains("distance_km 0.26"));
        assertTrue("broadcasts counted", drive.contains("# broadcasts com.vendor.can.SPEED 20"));
        String timeline = new String(Files.readAllBytes(new File(Report.dir(), "timeline.log").toPath()), StandardCharsets.UTF_8);
        assertTrue("other events return afterwards", timeline.contains("after the drive"));
        for (String text : new String[] {drive, timeline}) assertFalse("no street", text.contains("Hauptweg"));
        assertFalse("no latitude outside the drive", timeline.contains("50.11"));
        assertFalse("no longitude outside the drive", timeline.contains("8.68"));
        controller.pause().stop().destroy();
        service.destroy();
        assertNoCrash();
    }

    @Test
    public void interruptedDriveStaysPrivateUntilParked() throws Exception {
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 11).putString(Prefs.STEP_NAME, "Record a drive")
                .putBoolean(Prefs.SCAN_DONE, true).putBoolean(Prefs.DRIVE_OPEN, true).commit();
        Drive.status = "";
        app.onCreate();
        assertTrue("still numbers only after a restart", Report.driving());
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        List<String> texts = new ArrayList<>();
        texts(root, texts);
        assertTrue("interruption shown: " + texts, texts.toString().contains("The drive was interrupted"));
        find(root, "Next").performClick();
        find(root, "Save the report").performClick();
        waitForBackgroundWork();
        assertFalse("nothing saved while the drive is open", Prefs.get(app).contains(Prefs.LAST_EXPORT));
        find(root, "Back").performClick();
        find(root, "I'm parked: finish the drive").performClick();
        assertFalse("normal again", Report.driving());
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    private static void texts(View v, List<String> out) {
        if (v instanceof android.widget.TextView) out.add(((android.widget.TextView) v).getText().toString());
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), out);
        }
    }

    @Test
    public void scanAndExportProduceAReport() throws Exception {
        grantEverything();
        assertTrue("no part failed", Scan.run(app, progress -> { }).isEmpty());
        Report.event("MARK", "test event");
        Report.append(MediaBrowse.FILE, "children of __ROOT__AA:BB:CC:DD:EE:FF: 3");
        installLaunchable("com.dnv.dnv_phone", "Phone");
        File zip = Exporter.build(app, true);
        Set<String> names = new HashSet<>();
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> entries = z.entries();
            while (entries.hasMoreElements()) names.add(entries.nextElement().getName());
            assertEquals("addresses from earlier versions are shortened", "children of __ROOT__XX:XX:XX:XX:EE:FF: 3",
                    new String(z.getInputStream(z.getEntry(MediaBrowse.FILE)).readAllBytes(), StandardCharsets.UTF_8).trim());
            assertTrue("phone app wanted", new String(z.getInputStream(z.getEntry("apks/MISSING.txt")).readAllBytes(), StandardCharsets.UTF_8)
                    .contains("com.dnv.dnv_phone"));
        }
        for (String expected : new String[] {"system.txt", "props.txt", "shell.txt", "settings.txt", "connections.txt",
                "packages.tsv", "timeline.log", "final-state.txt", "logcat.txt", "scan-status.txt", "apks/MISSING.txt", "audio/inputs.txt", "audio/index.txt", Scan.ACTIONS_FILE,
                Peripherals.SUMMARY, Peripherals.CAMERAS, Peripherals.DEVICES, Peripherals.CAR_DATA}) {
            assertTrue("report contains " + expected + " but has " + names, names.contains(expected));
        }
        String system = new String(Files.readAllBytes(new File(Report.dir(), "system.txt").toPath()), StandardCharsets.UTF_8);
        assertTrue("call handling is described", system.contains("dialer role available"));
        String state = new String(Files.readAllBytes(new File(Report.dir(), "final-state.txt").toPath()), StandardCharsets.UTF_8);
        assertTrue("network state recorded", state.contains("== Network =="));
        Robolectric.setupContentProvider(Downloads.class, MediaStore.AUTHORITY);
        assertEquals(Collections.singletonList("Download folder on the unit"), Exporter.saveEverywhere(app, zip));
        assertEquals(zip.getName(), Downloads.entry.getAsString(MediaStore.Downloads.DISPLAY_NAME));
        assertEquals("visible to other apps", 0, (int) Downloads.entry.getAsInteger(MediaStore.MediaColumns.IS_PENDING));
        assertEquals("complete copy", Checks.sha256(zip), Checks.sha256(Downloads.file));
        assertNoCrash();
    }

    /** The unit's Download folder. Keeps the last file that was saved to it. */
    public static final class Downloads extends ContentProvider {
        static File file;
        static ContentValues entry;

        @Override public boolean onCreate() {
            file = new File(getContext().getCacheDir(), "downloaded");
            return true;
        }

        @Override public Uri insert(Uri uri, ContentValues values) {
            entry = new ContentValues(values);
            return ContentUris.withAppendedId(uri, 1);
        }

        @Override public int update(Uri uri, ContentValues values, String where, String[] args) {
            entry.putAll(values);
            return 1;
        }

        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
        }

        @Override public int delete(Uri uri, String where, String[] args) {
            file.delete();
            return 1;
        }

        @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
            return null;
        }

        @Override public String getType(Uri uri) {
            return "application/zip";
        }
    }

    @Test
    public void camerasAreInTheSummary() throws Exception {
        addCamera("0", CameraMetadata.LENS_FACING_EXTERNAL, CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL);
        Peripherals.scan(app);
        String summary = read(Peripherals.SUMMARY);
        assertTrue("camera listed: " + summary, summary.contains("camera API: 0 external EXTERNAL"));
        assertTrue("sections: " + summary, summary.contains("== Car data ==") && summary.contains("== USB =="));
        String cameras = read(Peripherals.CAMERAS);
        assertTrue("details: " + cameras, cameras.contains("== Camera 0 ==") && cameras.contains("capabilities: backward_compatible"));
        assertNoCrash();
    }

    @Test
    public void cameraTestLeavesACameraInUseAlone() throws Exception {
        addCamera("0", CameraMetadata.LENS_FACING_BACK, CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED);
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA);
        // Robolectric never reports a camera free, as Android does for one another app has open.
        Cameras.startOpenTest(app);
        waitForBackgroundWork();
        String test = read(Cameras.TEST_FILE);
        assertTrue("not opened: " + test, test.contains("camera 0: in use by another app, not opened"));
        assertTrue("finished: " + Cameras.testStatus, Cameras.testStatus.startsWith("Done"));
        assertNoCrash();
    }

    private void addCamera(String id, int facing, int level) {
        CameraCharacteristics ch = ShadowCameraCharacteristics.newCameraCharacteristics();
        ShadowCameraCharacteristics shadow = Shadow.extract(ch);
        shadow.set(CameraCharacteristics.LENS_FACING, facing);
        shadow.set(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL, level);
        shadow.set(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES,
                new int[] {CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE});
        ShadowCameraManager manager = Shadow.extract(app.getSystemService(CameraManager.class));
        manager.addCamera(id, ch);
    }

    private static String read(String name) throws IOException {
        Report.flush();
        return new String(Files.readAllBytes(new File(Report.dir(), name).toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void recorderStartsPollsAndStops() throws Exception {
        grantEverything();
        Report.write(Scan.ACTIONS_FILE, "com.vendor.radio.FREQ_CHANGED\n");
        Report.flush();
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        idleFor(Duration.ofSeconds(10));
        Intent vendor = new Intent("com.vendor.radio.FREQ_CHANGED").putExtra("freq", 10450).putExtra("bt_addr", "AA:BB:CC:DD:EE:FF");
        app.sendBroadcast(vendor);
        idleFor(Duration.ofSeconds(4));
        service.get().runTransport("key_next", null);
        service.get().runTransport("session_next", null);
        service.get().launchLater("com.zjinnova.zlink", 1000);
        assertNull("no service is ever stopped", shadowOf(app).getNextStoppedService());
        service.get().launchLater("com.zjinnova.zlink", 5000);
        assertTrue("pending launch can be cancelled", service.get().cancelLaunch());
        assertFalse("nothing left to cancel", service.get().cancelLaunch());
        assertTrue("radio command never reaches another app", service.get().runTransport("session_next", "com.vendor.dabradio").startsWith("Not sent"));
        assertTrue("home state lists the default", Scan.homeState(app).contains("default home"));
        shadowOf(app.getSystemService(NotificationManager.class)).setNotificationListenerAccessGranted(
                new ComponentName(app, ProbeNotificationListener.class), false);
        assertTrue("missing access named", service.get().runTransport("session_next", "com.vendor.dabradio").contains("notification access is missing"));
        assertTrue(service.get().radioSample("com.vendor.dabradio").summary.contains("notification access"));
        assertTrue(service.get().radioSample(null).summary.contains("step 2"));
        idleFor(Duration.ofSeconds(3));
        service.destroy();
        Report.flush();
        String timeline = new String(Files.readAllBytes(new File(Report.dir(), "timeline.log").toPath()), StandardCharsets.UTF_8);
        assertTrue("vendor broadcast recorded", timeline.contains("com.vendor.radio.FREQ_CHANGED"));
        assertTrue("frequency kept", timeline.contains("freq=10450"));
        assertFalse("address redacted", timeline.contains("AA:BB:CC:DD:EE:FF"));
        assertNoCrash();
    }

    @Test
    public void buttonTestsShowWhatArrived() throws Exception {
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        idle();
        Buttons.test("extra_long");
        idleFor(Duration.ofSeconds(11));
        assertEquals("Nothing arrived", Buttons.status("extra_long"));
        Buttons.test("extra_short");
        assertEquals("Press it now", Buttons.status("extra_short"));
        // Without a scan: the recorder has to know this broadcast by itself.
        app.sendBroadcast(new Intent("dynavin.intent.action.KeyEvent").putExtra("keycode", 400).putExtra("longpress", false));
        idle();
        app.sendBroadcast(new Intent("android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED"));
        idleFor(Duration.ofSeconds(11));
        String result = Buttons.status("extra_short");
        assertTrue(result, result.startsWith("Arrived: KeyEvent") && result.contains("keycode=400"));
        Prefs.get(app).edit().putInt(Prefs.STEP, 5).putString(Prefs.STEP_NAME, "Test the buttons").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        assertTrue("on the screen: " + shown(root), shown(root).contains(result));
        scrollTo(root, "Extra button: short press");
        screenshot(controller.get(), "buttons");
        controller.pause().stop().destroy();
        app.sendBroadcast(new Intent("android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED"));
        idle();
        service.destroy();
        String timeline = timeline();
        assertTrue(timeline, timeline.contains("extra_long: nothing arrived"));
        assertTrue(timeline, timeline.contains("extra_short: arrived KeyEvent"));
        assertTrue(timeline, timeline.contains("bluetooth call changed, last button KeyEvent"));
        assertTrue(timeline, timeline.contains("bluetooth call changed, no button seen in the 10 s before"));
        assertNoCrash();
    }

    /** The call the unit sends along is of a class that only its Bluetooth app has. Reading it ended Car Probe 2.9. */
    @Test
    public void aCallOfAnUnknownClassIsNoted() throws Exception {
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        idle();
        app.sendBroadcast(new Intent("dynavin.intent.action.KeyEvent").putExtra("keycode", 400));
        idle();
        Intent call = new Intent("android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED")
                .putExtra("android.bluetooth.headsetclient.extra.CALL", new android.graphics.Point(1, 2));
        android.os.Parcel parcel = android.os.Parcel.obtain();
        call.writeToParcel(parcel, 0);
        parcel.setDataPosition(0);
        Intent received = Intent.CREATOR.createFromParcel(parcel);
        received.setExtrasClassLoader(new ClassLoader(null) {});
        app.sendBroadcast(received);
        idle();
        service.destroy();
        String timeline = timeline();
        assertTrue(timeline, timeline.contains("bluetooth call changed, last button KeyEvent"));
        assertNoCrash();
    }

    @Test
    public void internetTestComparesWithAndWithoutAndroidAuto() throws Exception {
        FakeServer.start("right-key");
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        Prefs.get(app).edit().clear().putString(Prefs.DEVICE_KEY, "right-key").putInt(Prefs.STEP, 6)
                .putString(Prefs.STEP_NAME, "Test the phones").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();

        find(root, "Start the internet test").performClick();
        internetChecks(2);
        assertTrue(InternetTest.status(), InternetTest.status().contains("Online before: 3 of 3."));
        controller.pause().stop();
        // The unit gives up its own Wi-Fi for the phone. This check began before Z-Link reported that.
        zlink("ACTION_ZJ_PHONEFOUND");
        FakeServer.answer = new CountDownLatch(1);
        idleFor(Duration.ofMillis(InternetTest.EVERY_MS));
        zlink("CONNECTED");
        FakeServer.answer.countDown();
        waitForBackgroundWork();
        FakeServer.offline = true;
        internetChecks(3);
        zlink("DISCONNECT");
        internetChecks(1);
        FakeServer.offline = false;
        internetChecks(20);
        assertFalse("ends by itself", InternetTest.running());

        controller.restart().resume();
        idleFor(Duration.ofSeconds(2));
        String shown = shown(root);
        assertTrue(shown, shown.contains("The unit has no internet while Android Auto or CarPlay is connected.\nOnline before: 3 of 3. While connected: 0 of 3. After: "));
        assertTrue(shown, shown.contains(", back within "));
        assertEquals("never the car's credential", Collections.singleton("Bearer none"), FakeServer.healthKeys);
        int asked = FakeServer.requests.size();
        internetChecks(2);
        assertEquals("no more requests", asked, FakeServer.requests.size());
        Report.flush();
        String timeline = new String(Files.readAllBytes(new File(Report.dir(), "timeline.log").toPath()), StandardCharsets.UTF_8);
        assertTrue("in the report", timeline.contains("[TEST] internet test ended (time is over): The unit has no internet while"));
        controller.pause().stop().destroy();
        service.destroy();
        assertNoCrash();
    }

    @Test
    public void internetTestGivesNoAnswerItCannotKnow() throws Exception {
        FakeServer.start("right-key");
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        idle();
        InternetTest.start(app);
        internetChecks(2);
        InternetTest.stop("test");
        assertTrue(InternetTest.status(), InternetTest.status().startsWith("No answer: Z-Link didn't report a connection"));

        // Without internet before or after, the phone connection may not be what is missing it.
        FakeServer.offline = true;
        InternetTest.start(app);
        internetChecks(1);
        zlink("CONNECTED");
        internetChecks(2);
        service.destroy();
        assertFalse("ends with the recording", InternetTest.running());
        assertTrue(InternetTest.status(), InternetTest.status().startsWith("No answer: the unit was never online"));
        InternetTest.zlink("DISCONNECT");
        assertNoCrash();
    }

    /** Waits for the running check and for this many more. */
    private void internetChecks(int n) throws Exception {
        for (int i = 0; i < n; i++) {
            waitForBackgroundWork();
            idle(); // The result arrives on the main thread.
            idleFor(Duration.ofMillis(InternetTest.EVERY_MS));
        }
        waitForBackgroundWork();
        idle();
    }

    private void zlink(String status) {
        app.sendBroadcast(new Intent("com.zjinnova.zlink").putExtra("status", status));
        idle();
    }

    @Test
    public void changedSettingsAreRecordedWithoutPrivateText() throws Exception {
        UnitSettings.values.clear();
        UnitSettings.values.put(SettingsWatch.DAB_STATION, "hr3");
        UnitSettings.values.put("DSetting_phone_last", "Anna");
        UnitSettings.values.put("volume_music", "5");
        UnitSettings.values.put("DSetting_GPS_bearing", "10.5");
        UnitSettings.values.put("DPhone_call_name", "");
        UnitSettings.values.put("DPhone_call_status", "0");
        Robolectric.setupContentProvider(UnitSettings.class, "settings");
        SettingsWatch watch = new SettingsWatch(app);
        watch.start();
        waitForSetting(watch, SettingsWatch.DAB_STATION, "hr3");
        // The first pass has to finish before a change counts as one.
        Thread.sleep(300);
        UnitSettings.values.put("DSetting_phone_last", "Berta");
        UnitSettings.values.put("volume_music", "6");
        UnitSettings.values.put("DSetting_GPS_bearing", "11.5");
        UnitSettings.values.put("DPhone_call_name", "Clara");
        UnitSettings.values.put("DPhone_call_status", "2");
        UnitSettings.values.put(SettingsWatch.DAB_STATION, "hr1");
        idleFor(Duration.ofSeconds(11));
        waitForSetting(watch, SettingsWatch.DAB_STATION, "hr1");
        waitForSetting(watch, "DSetting_phone_last", "Berta");
        waitForSetting(watch, "DSetting_GPS_bearing", "11.5");
        UnitSettings.values.put(SettingsWatch.DAB_STATION, "hr4");
        app.getContentResolver().notifyChange(Uri.parse("content://settings/system/" + SettingsWatch.DAB_STATION), null);
        Thread.sleep(100);
        idleFor(Duration.ofSeconds(1));
        waitForSetting(watch, SettingsWatch.DAB_STATION, "hr4");
        Thread.sleep(100);
        watch.stop();
        String timeline = timeline();
        assertFalse("the first values are no change", timeline.contains("=hr3"));
        assertTrue(timeline, timeline.contains(SettingsWatch.DAB_STATION + "=hr1 (found by polling)"));
        assertTrue(timeline, timeline.contains(SettingsWatch.DAB_STATION + "=hr4 (notified)"));
        assertTrue(timeline, timeline.contains("DSetting_phone_last=<text>"));
        assertFalse("no contact", timeline.contains("Berta") || timeline.contains("Clara"));
        assertTrue(timeline, timeline.contains("DPhone_call_name=<filled>") && timeline.contains("DPhone_call_status=2"));
        assertFalse("a hidden value only fills the timeline", timeline.contains("bearing"));
        assertFalse("only the unit's own settings", timeline.contains("volume_music"));
        assertNoCrash();
    }

    @Test
    public void aSettingThatKeepsChangingIsNotCutOff() throws Exception {
        UnitSettings.values.clear();
        UnitSettings.values.put("DSetting_Can_speedValue", "0");
        Robolectric.setupContentProvider(UnitSettings.class, "settings");
        SettingsWatch watch = new SettingsWatch(app);
        watch.start();
        waitForSetting(watch, "DSetting_Can_speedValue", "0");
        Thread.sleep(300);
        // More changes than went through before 2.9, without a pause.
        for (int i = 1; i <= 600; i++) {
            UnitSettings.values.put("DSetting_Can_speedValue", String.valueOf(i));
            watch.check();
        }
        String first = timeline();
        assertTrue(first, first.contains("DSetting_Can_speedValue=1 ") && first.contains("DSetting_Can_speedValue=" + Pace.BURST + " "));
        assertFalse("held back", first.contains("DSetting_Can_speedValue=600"));
        android.os.SystemClock.sleep(Pace.EVERY_MS);
        watch.check();
        watch.stop();
        String timeline = timeline();
        assertTrue(timeline, timeline.contains("DSetting_Can_speedValue=600 (found by polling), 579 changes before it left out"));
        assertEquals("entries", Pace.BURST + 1, timeline.split("DSetting_Can_speedValue=", -1).length - 1);
    }

    @Test
    public void theCallerReachesNoFileOfTheReport() throws Exception {
        grantEverything();
        String number = "00491701234567";
        UnitSettings.values.clear();
        UnitSettings.values.put("DPhone_call_name", "Clara");
        UnitSettings.values.put("DPhone_call_number", number);
        UnitSettings.values.put("DPhone_call_status", "2");
        Robolectric.setupContentProvider(UnitSettings.class, "settings");
        // What Car Probe 2.8 could have left behind.
        Report.append(Drive.FOLDER + "/drive-old.tsv", "5\tsetting/system\tDPhone_call_number\t[0,73,23,1,35,69,103]");
        Scan.run(app, progress -> { });
        Drive drive = new Drive(app);
        drive.start("test");
        Thread.sleep(500);
        drive.stop("test");
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        app.sendBroadcast(new Intent("dynavin.intent.action.KeyEvent").putExtra("DPhone_call_name", "Clara").putExtra("keycode", 417));
        idle();
        service.destroy();
        assertTrue("the broadcast was recorded", timeline().contains("DPhone_call_name=<redacted>, keycode=417"));
        File zip = Exporter.build(app, false);
        String settings = null;
        StringBuilder drives = new StringBuilder();
        try (ZipFile z = new ZipFile(zip)) {
            for (ZipEntry e : Collections.list(z.entries())) {
                String text = new String(z.getInputStream(z.getEntry(e.getName())).readAllBytes(), StandardCharsets.UTF_8);
                for (String secret : new String[] {"Clara", number, "73,23,1,35,69,103"}) assertFalse(e.getName(), text.contains(secret));
                if (e.getName().equals("settings.txt")) settings = text;
                if (e.getName().startsWith(Drive.FOLDER)) drives.append(text);
            }
        }
        assertTrue(settings, settings.contains("DPhone_call_name=<filled>\n"));
        assertTrue(settings, settings.contains("DPhone_call_number=<filled>\n") && settings.contains("DPhone_call_status=2\n"));
        assertTrue(drives.toString(), drives.toString().contains("\tDPhone_call_name\t<filled>") && drives.toString().contains("\tDPhone_call_status\t2"));
        assertNoCrash();
    }

    @Test
    public void aScanFromAnEarlierVersionIsNotPassedOn() throws Exception {
        UnitSettings.values.clear();
        UnitSettings.values.put("DPhone_call_name", "");
        UnitSettings.values.put("volume_music", "5");
        Robolectric.setupContentProvider(UnitSettings.class, "settings");
        for (String caller : new String[] {"Alice", "<number> (Alice)", "<Alice>", "Bob\nAlice"}) {
            Report.write(Scan.SETTINGS_FILE, "== system ==\nDPhone_call_name=" + caller + "\nvolume_music=4\n");
            for (int save = 1; save <= 2; save++) {
                try (ZipFile z = new ZipFile(Exporter.build(app, false))) {
                    String settings = new String(z.getInputStream(z.getEntry(Scan.SETTINGS_FILE)).readAllBytes(), StandardCharsets.UTF_8);
                    assertFalse(caller + ", save " + save, settings.contains("Alice"));
                    assertTrue(settings, settings.contains("DPhone_call_name=<empty>\n") && settings.contains("volume_music=5\n"));
                }
            }
        }
        assertNoCrash();
    }

    @Test
    public void aFileThatCannotBeCleanedStaysAndEndsTheSave() throws Exception {
        String old = "5\tsetting/system\tDPhone_call_number\t[0,73,23]\n";
        String name = Drive.FOLDER + "/drive-old.tsv";
        Report.write(name, old);
        File blocked = new File(app.getFilesDir(), "cleaned.tmp");
        assertTrue(blocked.mkdir());
        try {
            Exporter.build(app, false);
            throw new AssertionError("saved a file that wasn't cleaned");
        } catch (IOException expected) {
            assertEquals("the only copy is untouched", old, new String(Files.readAllBytes(new File(Report.dir(), name).toPath()), StandardCharsets.UTF_8));
        }
        assertEquals("no report", 0, Exporter.folder(app).listFiles((dir, n) -> n.endsWith(".zip")).length);
        assertTrue(blocked.delete());
        try (ZipFile z = new ZipFile(Exporter.build(app, false))) {
            assertNull("no leftover in the report", z.getEntry("cleaned.tmp"));
            assertEquals("5\tsetting/system\tDPhone_call_number\t<filled>\n",
                    new String(z.getInputStream(z.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8));
        }
        assertNoCrash();
    }

    @Test
    public void aRecordingThatWasCutOffGoesOnByItself() throws Exception {
        long now = System.currentTimeMillis();
        Prefs.get(app).edit().clear().putBoolean(Prefs.RECORDING, true).putLong(Prefs.RECORDED_UNTIL, now - 350_000).apply();
        shadowOf(app.getSystemService(android.app.ActivityManager.class)).addApplicationExitInfo(
                org.robolectric.shadows.ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                        .setReason(android.app.ApplicationExitInfo.REASON_USER_REQUESTED).setTimestamp(now - 330_000).build());
        android.os.SystemClock.sleep(600_000); // The unit is on for longer than that.
        ProbeNotificationListener listener = Robolectric.buildService(ProbeNotificationListener.class).create().get();
        listener.onListenerConnected();
        Intent start = shadowOf(app).getNextStartedService();
        assertEquals("the recorder", RecorderService.class.getName(), start.getComponent().getClassName());
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class, start).create().startCommand(0, 1);
        idle();
        listener.onListenerConnected();
        assertNull("it runs already", shadowOf(app).getNextStartedService());
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        String shown = shown(controller.get().getWindow().getDecorView());
        assertTrue("the owner sees the gap: " + shown, shown.contains("Not recorded: ") && shown.contains(" to "));
        controller.pause().stop().destroy();
        service.destroy();
        String timeline = timeline();
        assertTrue(timeline, timeline.matches("(?s).*the recording was cut off: 3[3-9]\\d s are missing.*") && timeline.contains("recording started: notification access came back"));
        assertTrue(timeline, timeline.contains("Android ended Car Probe: reason " + android.app.ApplicationExitInfo.REASON_USER_REQUESTED));
        assertNoCrash();
    }

    @Test
    public void aStoppedRecordingStaysStopped() throws Exception {
        Prefs.get(app).edit().clear().putBoolean(Prefs.RECORDING, true).apply();
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        idle();
        ActivityController<MainActivity> controller = lastStep();
        find(controller.get().getWindow().getDecorView(), "Stop recording").performClick();
        idleFor(Duration.ofSeconds(40));
        service.destroy();
        while (shadowOf(app).getNextStartedService() != null) { }
        controller.pause().stop().restart().resume();
        idle();
        Robolectric.buildService(ProbeNotificationListener.class).create().get().onListenerConnected();
        new BootReceiver().onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertNull("nothing starts it again", shadowOf(app).getNextStartedService());
        assertFalse("and nothing is missing", Prefs.get(app).contains(Prefs.RECORDED_UNTIL));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void openingCarProbeResumesACutOffRecordingFromAnyStep() {
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 0).putBoolean(Prefs.RECORDING, true).apply();
        Robolectric.buildActivity(MainActivity.class).setup();
        assertEquals(RecorderService.class.getName(), shadowOf(app).getNextStartedService().getComponent().getClassName());
    }

    @Test
    public void aRefusedRestartIsNotedAndShown() throws Exception {
        Prefs.get(app).edit().clear().putBoolean(Prefs.RECORDING, true).apply();
        RecorderService.resume(new android.content.ContextWrapper(app) {
            @Override public ComponentName startForegroundService(Intent service) {
                throw new android.app.ForegroundServiceStartNotAllowedException("in the background");
            }
        }, RecorderService.WHY_LISTENER);
        NotificationManager notifications = app.getSystemService(NotificationManager.class);
        assertEquals("the owner is told", 1, shadowOf(notifications).size());
        assertTrue(timeline(), timeline().contains("Android did not let the recording go on (notification access came back)"));

        ServiceController<RecorderService> refused = Robolectric.buildService(RecorderService.class);
        shadowOf(refused.get()).setThrowInStartForeground(new android.app.ForegroundServiceStartNotAllowedException("in the background"));
        refused.create().startCommand(0, 1).destroy();
        assertNull("not running", RecorderService.instance);
        assertTrue(timeline(), timeline().contains("Android did not let the recording go on (restart)"));

        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        idle();
        for (android.service.notification.StatusBarNotification n : notifications.getActiveNotifications()) {
            assertFalse("no longer true", "Car Probe stopped recording".contentEquals(n.getNotification().extras.getCharSequence("android.title")));
        }
        service.destroy();
        assertNoCrash();
    }

    @Test
    public void answersSayWhenAndWithWhichVersion() throws Exception {
        Report.append(Answers.FILE, "radio_band = FM");
        Prefs.get(app).edit().clear().putString("answer_radio_band", "FM").putInt(Prefs.STEP, 3).putString(Prefs.STEP_NAME, "Watch the radio").apply();
        PackageInfo own = shadowOf(app.getPackageManager()).getInternalMutablePackageInfo(app.getPackageName());
        own.versionName = "2.9";
        own.setLongVersionCode(14);
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        assertTrue(shown(root), shown(root).contains("Answered with Car Probe 2.8 or earlier."));
        find(root, "Both").performClick();
        assertFalse("answered with this version", shown(root).contains("Answered"));
        own.versionName = "3.0";
        own.setLongVersionCode(20);
        controller.pause().resume();
        assertTrue(shown(root), shown(root).contains(" with Car Probe 2.9 (14)."));
        controller.pause().stop().destroy();
        Exporter.build(app, false);
        String answers = new String(Files.readAllBytes(new File(Report.dir(), Answers.FILE).toPath()), StandardCharsets.UTF_8);
        String[] lines = answers.split("\n");
        assertEquals("Car Probe 2.8 or earlier, date unknown: radio_band = FM", lines[0]);
        assertTrue(answers, lines[1].matches("\\d{4}-\\d\\d-\\d\\d \\d\\d:\\d\\d:\\d\\d Car Probe 2\\.9 \\(14\\): radio_band = Both"));
        Exporter.build(app, false);
        assertEquals("marked once", answers, new String(Files.readAllBytes(new File(Report.dir(), Answers.FILE).toPath()), StandardCharsets.UTF_8));
        assertNoCrash();
    }

    private static void waitForSetting(SettingsWatch watch, String key, String value) throws Exception {
        for (int i = 0; i < 100 && !value.equals(watch.value(key)); i++) Thread.sleep(50);
        assertEquals(value, watch.value(key));
    }

    private static String timeline() throws Exception {
        Report.flush();
        return new String(Files.readAllBytes(new File(Report.dir(), "timeline.log").toPath()), StandardCharsets.UTF_8);
    }

    /** Android's settings, with Dynavin's in the system table as on the unit. */
    public static final class UnitSettings extends ContentProvider {
        static final Map<String, String> values = new ConcurrentHashMap<>();

        @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) {
            android.database.MatrixCursor c = new android.database.MatrixCursor(columns);
            if (uri.getPath().equals("/system")) values.forEach((k, v) -> c.addRow(new Object[] {k, v}));
            return c;
        }

        @Override public boolean onCreate() { return true; }
        @Override public Uri insert(Uri uri, ContentValues v) { return null; }
        @Override public int update(Uri uri, ContentValues v, String where, String[] args) { return 0; }
        @Override public int delete(Uri uri, String where, String[] args) { return 0; }
        @Override public String getType(Uri uri) { return null; }
    }

    @Test
    public void outboxKeepsTheNewestFive() throws Exception {
        for (int i = 0; i < 7; i++) {
            File zip = new File(app.getCacheDir(), "binnacle-probe-report-2026120" + i + ".zip");
            Files.write(zip.toPath(), ("report " + i).getBytes(StandardCharsets.UTF_8));
            Uploader.queue(app, zip);
        }
        File[] waiting = Uploader.waiting(app);
        assertEquals(5, waiting.length);
        assertEquals("oldest dropped first", "binnacle-probe-report-20261202.zip", waiting[0].getName());
        File[] parts = Uploader.outbox(app).listFiles((d, n) -> n.endsWith(".part"));
        assertEquals("no partial copies left", 0, parts.length);
    }

    @Test
    public void reportThatCannotWaitForUploadIsShown() throws Exception {
        grantEverything();
        Uploader.status = "";
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 12).putString(Prefs.STEP_NAME, "Save the report")
                .putString(Prefs.DEVICE_KEY, "right-key").apply();
        // A file in place of the outbox folder makes every copy into it fail.
        File outbox = new File(app.getFilesDir(), "outbox");
        Files.write(outbox.toPath(), new byte[0]);
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        save(root);
        String name = new File(Prefs.get(app).getString(Prefs.LAST_EXPORT, "")).getName();
        assertTrue("problem shown: " + shown(root), shown(root).contains(name + " will not be uploaded: it could not be copied"));
        assertTrue("way out shown: " + shown(root), shown(root).contains("tap Save the report again"));

        assertTrue(outbox.delete());
        save(root);
        assertFalse("gone once a report is waiting: " + shown(root), shown(root).contains("will not be uploaded"));
        assertTrue("waiting: " + shown(root), shown(root).contains("1 report waiting"));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void fullStorageIsNamedAsTheReason() {
        IOException e = new IOException("write failed: ENOSPC (No space left on device)");
        assertTrue(Uploader.queueProblem("report.zip", 4096, 1024, e).contains("storage is full (4 KB needed, 1 KB free)"));
        assertFalse(Uploader.queueProblem("report.zip", 4096, 8192, e).contains("storage is full"));
    }

    private void save(View root) throws Exception {
        find(root, "Save the report").performClick();
        waitForBackgroundWork();
        // The screen refreshes once a second.
        idleFor(Duration.ofSeconds(2));
    }

    /** Reads the code off the screen like a phone would, and approves it. */
    @Test
    public void approvalOnAPhoneConnectsTheCar() throws Exception {
        FakeServer.start("old-key");
        ActivityController<MainActivity> controller = stepOne("old-key");
        View root = controller.get().getWindow().getDecorView();
        screenshot(controller.get(), "ready");
        startPairing(root);
        assertTrue("code for a phone that can't scan: " + shown(root), shown(root).contains(FakeServer.CODE));
        assertTrue("page to type it on: " + shown(root), shown(root).contains("https://auth.example/device,"));
        assertTrue("time left: " + shown(root), shown(root).contains("Valid for another "));
        Bitmap screen = draw(controller.get());
        int[] pixels = new int[screen.getWidth() * screen.getHeight()];
        screen.getPixels(pixels, 0, screen.getWidth(), 0, 0, screen.getWidth(), screen.getHeight());
        BinaryBitmap seen = new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(screen.getWidth(), screen.getHeight(), pixels)));
        assertEquals(FakeServer.LINK, new QRCodeReader().decode(seen).getText());
        assertEquals("nothing changes before the approval", "old-key", Prefs.get(app).getString(Prefs.DEVICE_KEY, null));

        FakeServer.state = "connected";
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        String credential = Prefs.get(app).getString(Prefs.DEVICE_KEY, "");
        assertTrue("256 random bits: " + credential, credential.matches("[A-Za-z0-9_-]{43}"));
        assertEquals("the one this car started with", credential, FakeServer.pairing);
        assertTrue("shown: " + shown(root), shown(root).contains("Connected.\nThe server knows this car now."));
        assertFalse("code gone: " + shown(root), shown(root).contains(FakeServer.CODE));
        assertEquals("the old one ends", Collections.singletonList("old-key"), FakeServer.disconnected);
        assertTrue(find(root, "Check for updates").isEnabled());
        scrollTo(root, "Connect to the server");
        screenshot(controller.get(), "connected");
        String timeline = read("timeline.log");
        assertFalse("no secret in the report", timeline.contains(credential) || timeline.contains(FakeServer.CODE));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void theCodeIsAskedAboutOnlyWhileItIsOnTheScreen() throws Exception {
        FakeServer.start("none");
        ActivityController<MainActivity> controller = stepOne(null);
        View root = controller.get().getWindow().getDecorView();
        startPairing(root);
        screenshot(controller.get(), "connect");
        controller.pause().stop();
        Thread.sleep(300);
        int asked = FakeServer.requests.size();
        Thread.sleep(500);
        assertEquals("quiet in the background", asked, FakeServer.requests.size());
        controller.start().resume();
        Thread.sleep(500);
        assertTrue("goes on when back", FakeServer.requests.size() > asked);

        find(root, "Next").performClick();
        waitForBackgroundWork();
        asked = FakeServer.requests.size();
        Thread.sleep(300);
        assertEquals("over after leaving the step", asked, FakeServer.requests.size());
        find(root, "Back").performClick();
        find(root, "I'm parked: connect with your phone");

        startPairing(root);
        idleFor(Duration.ofSeconds(601));
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("expired: " + shown(root), shown(root).contains("The code expired. Connect again"));
        assertFalse(Prefs.get(app).contains(Prefs.DEVICE_KEY));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void pairingSaysWhyItDidNotConnect() throws Exception {
        FakeServer.start("none");
        ActivityController<MainActivity> controller = stepOne(null);
        View root = controller.get().getWindow().getDecorView();
        startPairing(root);
        FakeServer.message = "The connection was declined on the phone.";
        FakeServer.state = "refused";
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("reason: " + shown(root), shown(root).contains("Not connected.\nThe connection was declined on the phone. Connect again"));

        FakeServer.offline = true;
        FakeServer.state = "pending";
        tapParked(root, "I'm parked: connect with your phone");
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("offline: " + shown(root), shown(root).contains("No connection to the server"));
        FakeServer.offline = false;

        startPairing(root);
        FakeServer.offline = true;
        Thread.sleep(300);
        idleFor(Duration.ofSeconds(2));
        assertTrue("goes on: " + shown(root), shown(root).contains("Still trying.") && shown(root).contains(FakeServer.CODE));
        FakeServer.offline = false;
        FakeServer.state = "connected";
        waitForBackgroundWork();
        assertTrue("connected after an interruption: " + Connection.status, Connection.ready(app));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void approvalThatArrivesAfterCancelIsDropped() throws Exception {
        FakeServer.start("old-key");
        ActivityController<MainActivity> controller = stepOne("old-key");
        View root = controller.get().getWindow().getDecorView();
        startPairing(root);
        FakeServer.answer = new CountDownLatch(1);
        FakeServer.state = "connected";
        int asked = FakeServer.requests.size();
        for (int i = 0; i < 100 && FakeServer.requests.size() <= asked; i++) Thread.sleep(20);
        find(root, "Cancel").performClick();
        FakeServer.answer.countDown();
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertEquals("keeps the connection it had", "old-key", Prefs.get(app).getString(Prefs.DEVICE_KEY, null));
        assertEquals("the new one ends", Collections.singletonList(FakeServer.pairing), FakeServer.disconnected);
        assertTrue("shown: " + shown(root), shown(root).contains("Cancelled."));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void lostAnswersDoNotLoseTheConnection() throws Exception {
        FakeServer.start("none");
        FakeServer.passphrase = "correct horse";
        FakeServer.passphraseAnswersLost = 2;
        FakeServer.checksLost = true;
        ActivityController<MainActivity> controller = stepOne(null);
        View root = controller.get().getWindow().getDecorView();
        typePassphrase(root, FakeServer.passphrase);
        assertTrue("says what is open: " + shown(root), shown(root).contains("the connection broke before the last check"));
        assertEquals("the one the server accepts", FakeServer.acceptedKey, Prefs.get(app).getString(Prefs.DEVICE_KEY, null));

        FakeServer.checksLost = false;
        tapParked(root, "Check the connection");
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("shown: " + shown(root), shown(root).contains("The server accepts this car."));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    /** Leaving step 1 stops only the wait for a phone. */
    @Test
    public void passphraseConnectsAlsoAfterLeavingTheStep() throws Exception {
        FakeServer.start("none");
        FakeServer.passphrase = "correct horse";
        FakeServer.answer = new CountDownLatch(1);
        ActivityController<MainActivity> controller = stepOne(null);
        View root = controller.get().getWindow().getDecorView();
        tapParked(root, "I'm parked: use the passphrase");
        AlertDialog entry = (AlertDialog) ShadowDialog.getLatestDialog();
        editText(entry.getWindow().getDecorView()).setText(FakeServer.passphrase);
        entry.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        Connection.cancel();
        FakeServer.answer.countDown();
        waitForBackgroundWork();
        assertTrue("connected: " + Connection.status, Connection.ready(app));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void passphraseIsSentAsTypedAndNotKept() throws Exception {
        FakeServer.start("none");
        FakeServer.passphrase = " ä \"quoted\" 日本 ";
        ActivityController<MainActivity> controller = stepOne(null);
        View root = controller.get().getWindow().getDecorView();
        typePassphrase(root, FakeServer.passphrase.trim());
        assertTrue("wrong one: " + shown(root), shown(root).contains("Not connected.\nThat isn't the passphrase."));
        assertFalse("nothing kept", Prefs.get(app).contains(Prefs.DEVICE_KEY));

        typePassphrase(root, FakeServer.passphrase);
        assertTrue("right one: " + shown(root), shown(root).contains("The server knows this car now."));
        assertFalse("not on the unit: " + Prefs.get(app).getAll(), Prefs.get(app).getAll().toString().contains("quoted"));
        assertFalse("not in the report", read("timeline.log").contains("quoted"));

        tapParked(root, "Disconnect");
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("disconnected: " + shown(root), shown(root).contains("Not connected.\nDisconnected."));
        assertEquals("the server ended it", 1, FakeServer.disconnected.size());
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void nothingStartsWithoutAConnection() throws Exception {
        FakeServer.start("right-key");
        FakeServer.refusal = "Authentik ended this car's connection.";
        ActivityController<MainActivity> controller = stepOne(null);
        View root = controller.get().getWindow().getDecorView();
        assertFalse("not connected", find(root, "Check for updates").isEnabled());
        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "refused-key").apply();
        idleFor(Duration.ofSeconds(2));
        assertTrue("not asked yet", find(root, "Check for updates").isEnabled());
        find(root, "Check for updates").performClick();
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("why: " + shown(root), shown(root).contains("Not connected. Authentik ended this car's connection. Connect again in step 1"));
        assertFalse("refused", find(root, "Check for updates").isEnabled());
        controller.pause().stop().destroy();

        // Also after a restart, and in the last step.
        Connection.status = "";
        Prefs.get(app).edit().putInt(Prefs.STEP, 12).putString(Prefs.STEP_NAME, "Save the report").apply();
        controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        root = controller.get().getWindow().getDecorView();
        assertFalse("no upload", find(root, "Upload now").isEnabled());
        find(root, "Go to step 1 to connect").performClick();

        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").apply();
        tapParked(root, "Check the connection");
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("accepted again: " + shown(root), shown(root).contains("Connected.\nThe server accepts this car."));
        assertTrue(find(root, "Check for updates").isEnabled());
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    private ActivityController<MainActivity> stepOne(String key) {
        Connection.status = "";
        Prefs.get(app).edit().clear().putString(Prefs.DEVICE_KEY, key).apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        return controller;
    }

    private void startPairing(View root) throws Exception {
        tapParked(root, "I'm parked: connect with your phone");
        for (int i = 0; i < 100 && Connection.waiting == null; i++) Thread.sleep(20);
        idleFor(Duration.ofSeconds(2));
        find(root, "Cancel");
    }

    private void typePassphrase(View root, String passphrase) throws Exception {
        tapParked(root, "I'm parked: use the passphrase");
        AlertDialog entry = (AlertDialog) ShadowDialog.getLatestDialog();
        editText(entry.getWindow().getDecorView()).setText(passphrase);
        entry.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
    }

    private static void tapParked(View root, String button) {
        find(root, button).performClick();
        idle();
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
    }

    private static Bitmap draw(MainActivity a) {
        View screen = a.getWindow().getDecorView();
        Bitmap image = Bitmap.createBitmap(screen.getWidth(), screen.getHeight(), Bitmap.Config.ARGB_8888);
        screen.draw(new Canvas(image));
        return image;
    }

    private static void screenshot(MainActivity a, String name) throws Exception {
        String folder = System.getenv("SCREENSHOTS");
        if (folder == null) return;
        try (OutputStream out = new FileOutputStream(new File(folder, name + ".png"))) {
            draw(a).compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }

    /** Scrolls the step so that this text is at the top. */
    private static void scrollTo(View root, String text) {
        ArrayList<View> found = new ArrayList<>();
        root.findViewsWithText(found, text, View.FIND_VIEWS_WITH_TEXT);
        View view = found.get(0);
        ((View) view.getParent().getParent()).scrollTo(0, view.getTop());
        idle();
    }

    @Test
    public void deviceKeyGoesOnlyToAppsWithTheSameSignature() throws Exception {
        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").apply();
        Robolectric.setupContentProvider(DeviceKeyProvider.class, DeviceKey.PROVIDER.getAuthority());
        signedApp("net.lipkau.binnacle.launcher", 20001, app.getPackageName());
        signedApp("com.evil", 20002, null);

        ShadowBinder.setCallingUid(20001);
        assertEquals("right-key", DeviceKey.fromCarProbe(app));
        ShadowBinder.setCallingUid(20002);
        assertNull(DeviceKey.fromCarProbe(app));
        try {
            app.getContentResolver().call(DeviceKey.PROVIDER, DeviceKey.METHOD, null, null);
            throw new AssertionError("gave the key to another app");
        } catch (SecurityException expected) {
            // As it should.
        } finally {
            ShadowBinder.reset();
        }
    }

    /** Installs an app signed like {@code sameAs}, or with a key of its own. */
    private void signedApp(String pkg, int uid, String sameAs) {
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        pi.applicationInfo = new ApplicationInfo();
        pi.applicationInfo.packageName = pkg;
        pi.applicationInfo.uid = uid;
        pi.signatures = new Signature[] {new Signature(sameAs == null ? "bb" : "aa")};
        shadowOf(app.getPackageManager()).installPackage(pi);
        shadowOf(app.getPackageManager()).setPackagesForUid(uid, pkg);
        shadowOf(app.getPackageManager()).getInternalMutablePackageInfo(app.getPackageName()).signatures =
                new Signature[] {new Signature("aa")};
    }

    @Test
    public void connectionCannotChangeWhileItIsUsed() throws Exception {
        FakeServer.start("right-key");
        FakeServer.answer = new CountDownLatch(1);
        ActivityController<MainActivity> controller = stepOne("right-key");
        View root = controller.get().getWindow().getDecorView();
        Updater.PROBE.check(app);
        find(root, "I'm parked: connect with your phone").performClick();
        idle();
        assertNull("not during the update check", ShadowDialog.getLatestDialog());

        FakeServer.answer.countDown();
        waitForBackgroundWork();
        find(root, "I'm parked: connect with your phone").performClick();
        idle();
        assertTrue("possible after it", ShadowDialog.getLatestDialog() instanceof AlertDialog);
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void reportIsSentOnlyWithAnAcceptedKey() throws Exception {
        FakeServer.start("right-key");
        File zip = new File(app.getCacheDir(), "binnacle-probe-report-20261201.zip");
        Files.write(zip.toPath(), "report".getBytes(StandardCharsets.UTF_8));
        Uploader.queue(app, zip);
        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "wrong-key").apply();
        Uploader.start(app);
        waitForBackgroundWork();
        assertEquals("asked once, nothing uploaded", Collections.singletonList("GET /v1/update"), FakeServer.requests);
        assertTrue("reason shown: " + Uploader.status, Uploader.status.contains("The server doesn't know this car. Connect again"));
        assertEquals("still waiting", 1, Uploader.waiting(app).length);

        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").remove(Prefs.CONNECTION_PROBLEM).apply();
        Uploader.start(app);
        waitForBackgroundWork();
        assertTrue("uploaded: " + FakeServer.requests, FakeServer.requests.contains("PUT /v1/reports/" + Checks.sha256(zip)));
        assertEquals("confirmed and removed: " + Uploader.status, 0, Uploader.waiting(app).length);
    }

    @Test
    public void refusedReportDoesNotHoldUpTheOthers() throws Exception {
        FakeServer.start("right-key");
        String[] names = {"broken", "large", "small"};
        File[] zips = new File[names.length];
        for (int i = 0; i < names.length; i++) {
            zips[i] = new File(app.getCacheDir(), "report-" + i + "-" + names[i] + ".zip");
            Files.write(zips[i].toPath(), names[i].getBytes(StandardCharsets.UTF_8));
            Uploader.queue(app, zips[i]);
        }
        FakeServer.refusals.put(Checks.sha256(zips[0]), FakeServer.BREAKS);
        FakeServer.refusals.put(Checks.sha256(zips[1]), 413);
        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").apply();
        long[] retries = Uploader.RETRY_MS.clone();
        Arrays.fill(Uploader.RETRY_MS, 0);
        try {
            Uploader.start(app);
            waitForBackgroundWork();
        } finally {
            System.arraycopy(retries, 0, Uploader.RETRY_MS, 0, retries.length);
        }
        assertTrue("the small one arrives: " + FakeServer.requests, FakeServer.requests.contains("PUT /v1/reports/" + Checks.sha256(zips[2])));
        List<String> waiting = new ArrayList<>();
        for (File f : Uploader.waiting(app)) waiting.add(f.getName());
        assertEquals("refused ones stay", Arrays.asList("report-0-broken.zip", "report-1-large.zip"), waiting);
        assertTrue("count shown: " + Uploader.status, Uploader.status.startsWith("Uploaded 1 of 3 reports."));
        assertTrue("reasons shown: " + Uploader.status, Uploader.status.contains("report-0-broken.zip stays waiting: The connection broke")
                && Uploader.text(app).contains("report-1-large.zip is stopped: The report is larger"));
    }

    @Test
    public void interruptedUploadContinuesWhereItStopped() throws Exception {
        FakeServer.start("right-key");
        FakeServer.continues = true;
        File zip = new File(app.getCacheDir(), "report-0.zip");
        Files.write(zip.toPath(), "ten bytes.".getBytes(StandardCharsets.UTF_8));
        String sha256 = Checks.sha256(zip);
        FakeServer.received.put(sha256, "ten".getBytes(StandardCharsets.UTF_8));
        // More interruptions than the attempts an upload without progress gets.
        FakeServer.breakAfter = 1;
        Uploader.queue(app, zip);
        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").apply();
        long[] retries = Uploader.RETRY_MS.clone();
        Arrays.fill(Uploader.RETRY_MS, 0);
        try {
            Uploader.start(app);
            waitForBackgroundWork();
        } finally {
            System.arraycopy(retries, 0, Uploader.RETRY_MS, 0, retries.length);
        }
        assertEquals("confirmed and removed: " + Uploader.status, 0, Uploader.waiting(app).length);
        assertEquals(Arrays.asList("bytes 3-9/10", "bytes 4-9/10", "bytes 5-9/10", "bytes 6-9/10", "bytes 7-9/10", "bytes 8-9/10",
                "bytes 9-9/10"), FakeServer.ranges);
        assertEquals("ten bytes.", new String(FakeServer.received.get(sha256), StandardCharsets.UTF_8));
    }

    @Test
    public void smallReportGoesOutByItselfOnceThereIsAConnection() throws Exception {
        queued("report.zip", "small");
        JobInfo job = pendingJob();
        for (int needed : new int[] {NetworkCapabilities.NET_CAPABILITY_INTERNET, NetworkCapabilities.NET_CAPABILITY_VALIDATED}) {
            assertTrue("waits for internet", job.getRequiredNetwork().hasCapability(needed));
        }
        assertFalse("a hotspot will do", job.getRequiredNetwork().hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED));
        assertTrue("nothing sent before", FakeServer.requests.isEmpty());
        assertTrue(Uploader.text(app), Uploader.text(app).contains("Waiting for a connection with internet"));

        online(true);
        UploadJob running = startJob();
        waitForBackgroundWork();
        assertEquals("on the server: " + Uploader.status, 0, Uploader.waiting(app).length);
        assertTrue("job ended", shadowOf(running).getIsJobFinished());
        assertFalse("for good", shadowOf(running).getIsRescheduleNeeded());
    }

    @Test
    public void uploadGoesOnWhenTheConnectionComesBack() throws Exception {
        String sha256 = Checks.sha256(queued("report.zip", "ten bytes."));
        online(true);
        FakeServer.continues = true;
        FakeServer.breakAfter = 4;
        FakeServer.staysBroken = true;
        withoutPauses(() -> {
            startJob();
            waitForBackgroundWork();
        });
        assertEquals("still waiting", 1, Uploader.waiting(app).length);

        FakeServer.offline = false;
        FakeServer.staysBroken = false;
        FakeServer.breakAfter = Integer.MAX_VALUE;
        startJob();
        waitForBackgroundWork();
        assertEquals("on the server: " + Uploader.status, 0, Uploader.waiting(app).length);
        assertEquals("only the rest was sent", Collections.singletonList("bytes 4-9/10"), FakeServer.ranges);
        assertEquals("ten bytes.", new String(FakeServer.received.get(sha256), StandardCharsets.UTF_8));
    }

    @Test
    public void lostConnectionIsWaitedForAndABusyServerGetsAPause() throws Exception {
        queued("report.zip", "small");
        FakeServer.offline = true;
        app.getSystemService(JobScheduler.class).cancelAll();
        withoutPauses(() -> {
            online(false);
            UploadJob running = startJob();
            waitForBackgroundWork();
            assertFalse("no pause", shadowOf(running).getIsRescheduleNeeded());
            assertEquals(0, pendingJob().getMinLatencyMillis());

            online(true);
            running = startJob();
            waitForBackgroundWork();
            assertTrue("pause that gets longer", shadowOf(running).getIsRescheduleNeeded());
        });
    }

    @Test
    public void limitedServerIsLeftAloneForAnHour() throws Exception {
        FakeServer.refusals.put(Checks.sha256(queued("report.zip", "small")), 429);
        online(true);
        UploadJob running = startJob();
        waitForBackgroundWork();
        assertFalse(shadowOf(running).getIsRescheduleNeeded());
        assertEquals(60 * 60_000, pendingJob().getMinLatencyMillis());
        Uploader.ensureScheduled(app);
        assertEquals("opening the app doesn't shorten it", 60 * 60_000, pendingJob().getMinLatencyMillis());
    }

    @Test
    public void uploadsWaitForTheEndOfADrive() throws Exception {
        String put = "PUT /v1/reports/" + Checks.sha256(queued("report.zip", "small"));
        online(true);
        FakeServer.answer = new CountDownLatch(1);
        UploadJob running = startJob();
        for (int i = 0; i < 100 && FakeServer.requests.isEmpty(); i++) Thread.sleep(20);
        app.getSystemService(JobScheduler.class).cancelAll();
        Prefs.get(app).edit().putBoolean(Prefs.DRIVE_OPEN, true).putInt(Prefs.STEP, 11).putString(Prefs.STEP_NAME, "Record a drive").commit();
        Report.setDriving(true);
        try {
            FakeServer.answer.countDown();
            waitForBackgroundWork();
            assertFalse("stopped: " + FakeServer.requests, FakeServer.requests.contains(put));
            assertFalse(shadowOf(running).getIsRescheduleNeeded());
            assertNull("nothing planned", pendingJob());
            new BootReceiver().onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
            assertNull("not after a restart either", pendingJob());
            assertTrue(Uploader.text(app), Uploader.text(app).contains("wait until you finish the drive"));

            ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
            idle();
            find(controller.get().getWindow().getDecorView(), "I'm parked: finish the drive").performClick();
            assertTrue("planned after the drive", pendingJob() != null);
            controller.pause().stop().destroy();
        } finally {
            Report.setDriving(false);
        }
        startJob();
        waitForBackgroundWork();
        assertTrue("sent after it", FakeServer.requests.contains(put));
    }

    @Test
    public void refusedCredentialIsNotTriedAgain() throws Exception {
        queued("report.zip", "small");
        online(true);
        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "refused-key").apply();
        UploadJob running = startJob();
        app.getSystemService(JobScheduler.class).cancelAll();
        waitForBackgroundWork();
        assertFalse(shadowOf(running).getIsRescheduleNeeded());
        assertNull("nothing planned", pendingJob());
        new BootReceiver().onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
        Uploader.ensureScheduled(app);
        assertNull("not after a restart either", pendingJob());
        assertFalse("a job that is left does nothing", newJob().onStartJob(Shadow.newInstanceOf(JobParameters.class)));
        assertEquals("asked once", Collections.singletonList("GET /v1/update"), FakeServer.requests);

        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").apply();
        Connection.check(app);
        waitForBackgroundWork();
        assertTrue("planned once the car is connected", pendingJob() != null);
    }

    @Test
    public void largeReportWaitsForATapAndIsNotSentTwice() throws Exception {
        File large = new File(app.getCacheDir(), "large.zip");
        try (RandomAccessFile f = new RandomAccessFile(large, "rw")) {
            f.setLength(Uploader.ASK_ABOVE + 1);
        }
        connect();
        Uploader.queue(app, large);
        assertNull("not by itself", pendingJob());
        assertTrue(Uploader.text(app), Uploader.text(app).contains("large.zip is large (25 MB). Tap Upload now"));

        online(true);
        ActivityController<MainActivity> controller = lastStep();
        View root = controller.get().getWindow().getDecorView();
        // This server can't continue an upload, so another try would send everything again.
        FakeServer.breakAfter = 2 * 1024 * 1024;
        withoutPauses(() -> {
            tapParked(root, "Upload now"); // Confirms the size here.
            waitForBackgroundWork();
        });
        assertEquals("one body only", 1, FakeServer.bodies);
        assertTrue(Uploader.text(app), Uploader.text(app).contains("all 25 MB would be sent again. Tap Upload now"));
        app.getSystemService(JobScheduler.class).cancelAll();
        Uploader.ensureScheduled(app);
        assertNull("not by itself", pendingJob());

        // A server that keeps the first part gets only the rest, without another tap.
        FakeServer.continues = true;
        FakeServer.received.put(Checks.sha256(large), new byte[(int) Uploader.ASK_ABOVE]);
        FakeServer.breakAfter = Integer.MAX_VALUE;
        tapParked(root, "Upload now");
        waitForBackgroundWork();
        assertEquals("on the server: " + Uploader.status, 0, Uploader.waiting(app).length);
        assertEquals("the rest only", 1, FakeServer.ranges.size());
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void automaticUploadsCanBeTurnedOff() throws Exception {
        queued("report.zip", new String(new char[900 * 1024]));
        online(true);
        ActivityController<MainActivity> controller = lastStep();
        View root = controller.get().getWindow().getDecorView();
        FakeServer.answer = new CountDownLatch(1);
        startJob();
        for (int i = 0; i < 100 && FakeServer.requests.isEmpty(); i++) Thread.sleep(20);
        screenshot(controller.get(), "save");
        scrollTo(root, "Send to the server");
        screenshot(controller.get(), "upload");
        checkBox(root, "Upload reports up to 25 MB by itself").performClick();
        FakeServer.answer.countDown();
        waitForBackgroundWork();
        assertEquals("stopped", 1, Uploader.waiting(app).length);
        assertNull("nothing planned", pendingJob());
        assertFalse("a job that is left does nothing", newJob().onStartJob(Shadow.newInstanceOf(JobParameters.class)));
        assertTrue(Uploader.text(app), Uploader.text(app).contains("report.zip waits until you tap Upload now"));

        find(root, "Upload now").performClick();
        waitForBackgroundWork();
        assertEquals("a tap still sends it", 0, Uploader.waiting(app).length);
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void tappedUploadGoesOnAfterLeavingTheScreen() throws Exception {
        Prefs.get(app).edit().putBoolean(Prefs.AUTO_UPLOAD, false).apply();
        queued("report.zip", "small");
        online(true);
        FakeServer.answer = new CountDownLatch(1);
        Uploader.start(app);
        assertTrue("a job keeps the app running", pendingJob() != null);
        UploadJob running = startJob();
        online(false);
        assertTrue("goes on when the connection is back", running.onStopJob(Shadow.newInstanceOf(JobParameters.class)));
        FakeServer.answer.countDown();
        waitForBackgroundWork();
        assertEquals("stopped with the job", 1, Uploader.waiting(app).length);

        online(true);
        startJob();
        waitForBackgroundWork();
        assertEquals("on the server: " + Uploader.status, 0, Uploader.waiting(app).length);
    }

    @Test
    public void restartedUnitPlansTheWaitingReports() throws Exception {
        queued("report.zip", "small");
        app.getSystemService(JobScheduler.class).cancelAll();
        new BootReceiver().onReceive(app, new Intent(Intent.ACTION_BOOT_COMPLETED));
        assertTrue(pendingJob() != null);
    }

    @Test
    public void launchersCrashGoesOutByItselfAndOnlyOnce() throws Exception {
        connect();
        Robolectric.setupContentProvider(DeviceKeyProvider.class, DeviceKey.PROVIDER.getAuthority());
        signedApp("net.lipkau.binnacle.launcher", 20001, app.getPackageName());
        signedApp("com.evil", 20002, null);
        try {
            ShadowBinder.setCallingUid(20002);
            try {
                handOver(1, "from another app");
                throw new AssertionError("took a report from another app");
            } catch (SecurityException expected) {
                // As it should.
            }
            ShadowBinder.setCallingUid(20001);
            assertTrue(handOver(1, "the launcher crashed"));
            assertTrue("waits for a connection", pendingJob() != null && FakeServer.requests.isEmpty());
            online(true);
            startJob();
            waitForBackgroundWork();
            assertEquals(1, FakeServer.received.size());
            byte[] sent = FakeServer.received.values().iterator().next();
            try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(sent))) {
                assertEquals("crash.txt", zip.getNextEntry().getName());
                byte[] text = new byte[100];
                assertEquals("the launcher crashed", new String(text, 0, zip.read(text), StandardCharsets.UTF_8));
            }
            assertEquals(0, Crashes.waiting(app).length);

            assertTrue("dealt with, so the launcher deletes it", handOver(1, "the launcher crashed"));
            assertEquals("but not sent again", 0, Crashes.waiting(app).length);
        } finally {
            ShadowBinder.reset();
        }
    }

    @Test
    public void aCrashLoopIsLimitedAndLeavesSavedReportsAlone() throws Exception {
        connect();
        for (int i = 0; i < 5; i++) {
            File zip = new File(app.getCacheDir(), "report-" + i + ".zip");
            Files.write(zip.toPath(), new byte[] {(byte) i});
            Uploader.queue(app, zip);
        }
        for (int i = 0; i < 20; i++) assertTrue(Crashes.take(app, id(i), "crash " + i));
        assertEquals(5, Crashes.waiting(app).length);
        assertEquals("saved reports stay", 5, Uploader.waiting(app).length);
        online(true);
        startJob();
        waitForBackgroundWork();
        assertEquals("all sent: " + Uploader.status, 10, FakeServer.bodies);

        Crashes.take(app, id(30), "crash 30");
        assertEquals("no more today", 0, Crashes.waiting(app).length);
        SharedPreferences prefs = app.getSharedPreferences("crashes", 0);
        long old = System.currentTimeMillis() - Duration.ofDays(2).toMillis();
        prefs.edit().putString("seen", prefs.getString("seen", "").replaceAll("(?m)^\\d+", "" + old)).commit();
        Crashes.take(app, id(0), "crash 0");
        assertEquals("the same crash, never again", 0, Crashes.waiting(app).length);
        Crashes.take(app, id(30), "crash 30");
        assertEquals("another one, tomorrow", 1, Crashes.waiting(app).length);
    }

    @Test
    public void crashReportsCanBeTurnedOff() throws Exception {
        connect();
        online(true);
        Crashes.take(app, id(1), "crash");
        FakeServer.answer = new CountDownLatch(1);
        startJob();
        for (int i = 0; i < 100 && FakeServer.requests.isEmpty(); i++) Thread.sleep(20);
        ActivityController<MainActivity> controller = lastStep();
        CheckBox box = checkBox(controller.get().getWindow().getDecorView(), "Send crash reports by itself");
        assertTrue("on by default", box.isChecked());
        box.performClick();
        FakeServer.answer.countDown();
        waitForBackgroundWork();
        assertEquals("the one being sent didn't leave", 0, FakeServer.bodies);
        assertEquals("nothing waits", 0, Crashes.waiting(app).length);

        List<Throwable> android = crash();
        assertEquals(1, android.size());
        assertEquals("not kept", 0, Crash.kept(app).length);
        assertTrue("dropped for the launcher", Crashes.take(app, id(2), "crash"));
        assertEquals(0, Crashes.waiting(app).length);
        controller.pause().stop().destroy();
    }

    @Test
    public void ownCrashIsSentByTheNextProcess() throws Exception {
        connect();
        online(true);
        List<Throwable> android = crash();
        assertEquals("Android hears of it", 1, android.size());
        assertEquals(1, Crash.kept(app).length);
        assertTrue("nothing sent, and not before the process is gone", FakeServer.requests.isEmpty() && pendingJob().getMinLatencyMillis() >= 60_000);

        Crashes.collect(app);
        assertEquals("taken over", 0, Crash.kept(app).length);
        startJob();
        waitForBackgroundWork();
        assertEquals("on the server: " + Uploader.status, 1, FakeServer.bodies);
        assertEquals(0, Crashes.waiting(app).length);
    }

    @Test
    public void crashReportsWaitForTheEndOfADrive() throws Exception {
        connect();
        online(true);
        Report.setDriving(true);
        try {
            crash();
            Crashes.collect(app);
            assertEquals(1, Crashes.waiting(app).length);
            assertNull("nothing planned", pendingJob());
            assertFalse("a job that is left does nothing", newJob().onStartJob(Shadow.newInstanceOf(JobParameters.class)));
        } finally {
            Report.setDriving(false);
        }
        Uploader.schedule(app);
        assertTrue("planned after the drive", pendingJob() != null);
    }

    @Test
    public void crashReportsGoOutWithoutAutomaticUploads() throws Exception {
        queued("report.zip", "small");
        Crashes.take(app, id(1), "crash");
        Uploader.setAutomatic(app, false);
        assertTrue("still planned", pendingJob() != null);
        online(true);
        startJob();
        waitForBackgroundWork();
        assertEquals("only the crash report", 1, FakeServer.bodies);
        assertEquals(1, Uploader.waiting(app).length);
    }

    @Test
    public void aRefusedCrashReportIsDropped() throws Exception {
        connect();
        online(true);
        Crashes.take(app, id(1), "crash");
        FakeServer.refusals.put(Checks.sha256(Crashes.waiting(app)[0]), 400);
        startJob();
        app.getSystemService(JobScheduler.class).cancelAll();
        waitForBackgroundWork();
        assertEquals(0, Crashes.waiting(app).length);
        assertNull("nothing planned", pendingJob());
    }

    private static String id(int crash) {
        return Checks.sha256(new byte[] {(byte) crash});
    }

    private boolean handOver(int crash, String text) {
        Bundle report = new Bundle();
        report.putString(Crash.ID, id(crash));
        report.putString(Crash.TEXT, text);
        return app.getContentResolver().call(DeviceKey.PROVIDER, Crash.METHOD, null, report).getBoolean(Crash.TAKEN);
    }

    /** Crashes this process, and returns what reached Android's own handler. */
    private List<Throwable> crash() {
        List<Throwable> android = new ArrayList<>();
        Thread.UncaughtExceptionHandler before = Thread.getDefaultUncaughtExceptionHandler();
        try {
            Thread.setDefaultUncaughtExceptionHandler((thread, error) -> android.add(error));
            ProbeApp.handleCrashes(app);
            Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), new IllegalStateException("test"));
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(before);
        }
        return android;
    }

    private interface Block {
        void run() throws Exception;
    }

    private static void withoutPauses(Block block) throws Exception {
        long[] retries = Uploader.RETRY_MS.clone();
        Arrays.fill(Uploader.RETRY_MS, 0);
        try {
            block.run();
        } finally {
            System.arraycopy(retries, 0, Uploader.RETRY_MS, 0, retries.length);
        }
    }

    private void connect() {
        FakeServer.start("right-key");
        Uploader.status = "";
        online(false);
        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").apply();
    }

    /** Connects the car and puts a report into the outbox. */
    private File queued(String name, String content) throws Exception {
        connect();
        File zip = new File(app.getCacheDir(), name);
        Files.write(zip.toPath(), content.getBytes(StandardCharsets.UTF_8));
        Uploader.queue(app, zip);
        return zip;
    }

    private void online(boolean on) {
        ConnectivityManager networks = app.getSystemService(ConnectivityManager.class);
        NetworkCapabilities n = ShadowNetworkCapabilities.newInstance();
        if (on) shadowOf(n).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        if (on) shadowOf(n).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        shadowOf(networks).setNetworkCapabilities(networks.getActiveNetwork(), n);
    }

    private JobInfo pendingJob() {
        return app.getSystemService(JobScheduler.class).getPendingJob(UploadJob.ID);
    }

    private static UploadJob newJob() {
        return Robolectric.buildService(UploadJob.class).create().get();
    }

    /** What Android does when the job's network is there. */
    private static UploadJob startJob() {
        UploadJob job = newJob();
        assertTrue("has something to do", job.onStartJob(Shadow.newInstanceOf(JobParameters.class)));
        return job;
    }

    private ActivityController<MainActivity> lastStep() {
        Prefs.get(app).edit().putInt(Prefs.STEP, 12).putString(Prefs.STEP_NAME, "Save the report").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        return controller;
    }

    private static CheckBox checkBox(View v, String start) {
        if (v instanceof CheckBox && ((CheckBox) v).getText().toString().startsWith(start)) return (CheckBox) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                CheckBox found = checkBox(g.getChildAt(i), start);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test
    public void onlyInstallingAnUpdateAsksWhetherTheCarIsParked() throws Exception {
        FakeServer.start("right-key");
        FakeServer.update = "{\"package\":\"" + app.getPackageName() + "\",\"versionCode\":999,\"versionName\":\"9.9\",\"size\":1}";
        Prefs.get(app).edit().clear().putString(Prefs.DEVICE_KEY, "right-key").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        find(root, "Check for updates").performClick();
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        find(root, "Download version 9.9").performClick();
        waitForBackgroundWork();
        assertTrue("downloaded without a question: " + FakeServer.requests, FakeServer.requests.contains("GET /v1/apk/999"));
        assertNull(ShadowDialog.getLatestDialog());

        Updater.PROBE.downloaded = Updater.PROBE.offered;
        idleFor(Duration.ofSeconds(2));
        find(root, "I'm parked: install version 9.9").performClick();
        idle();
        assertTrue("installing asks first", ShadowDialog.getLatestDialog() instanceof AlertDialog);
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    private static final String LAUNCHER = "net.lipkau.binnacle.launcher";
    private static final byte[] LAUNCHER_APK = new byte[58 * 1024];
    private static final String OUR_KEY = "aa";

    @Test
    public void installsTheLauncherAndOpensIt() throws Exception {
        ActivityController<MainActivity> controller = launcherOffered(LAUNCHER, OUR_KEY);
        View root = controller.get().getWindow().getDecorView();
        assertTrue("not there yet: " + shown(root), shown(root).contains("Not installed."));
        tapAndWait(root, "Look for the launcher");
        scrollTo(root, "The dashboard for this unit.");
        screenshot(controller.get(), "launcher");
        tapAndWait(root, "Download launcher 0.2");
        assertEquals(Arrays.asList("GET /v1/launcher/update", "GET /v1/launcher/apk/2"), FakeServer.requests);
        assertNull("no question for a download", ShadowDialog.getLatestDialog());
        assertNull("nothing for Car Probe itself", Updater.PROBE.offered);
        assertFalse(new File(app.getCacheDir(), "update.apk").exists());

        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        find(root, "I'm parked: install launcher 0.2").performClick();
        idle();
        assertEquals("not before the answer", 0, installer.getMySessions().size());
        tapParked(root, "I'm parked: install launcher 0.2");
        waitForBackgroundWork();
        assertEquals(1, installer.getMySessions().size());
        assertEquals(LAUNCHER, installer.getMySessions().get(0).getAppPackageName());

        while (shadowOf(app).getNextStartedActivity() != null) { }
        app.sendBroadcast(installerAnswer(PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(Intent.EXTRA_INTENT, new Intent("confirm")));
        idle();
        assertEquals("confirm", shadowOf(app).getNextStartedActivity().getAction());
        app.sendBroadcast(installerAnswer(PackageInstaller.STATUS_FAILURE_ABORTED).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "INSTALL_FAILED_ABORTED"));
        idleFor(Duration.ofSeconds(2));
        assertTrue("declined: " + shown(root), shown(root).contains("Not installed: cancelled."));
        assertEquals("the answer is not Car Probe's", "", Updater.PROBE.status);
        find(root, "I'm parked: install launcher 0.2");
        app.sendBroadcast(installerAnswer(PackageInstaller.STATUS_FAILURE_STORAGE).putExtra(PackageInstaller.EXTRA_STATUS_MESSAGE, "Not enough space"));
        idleFor(Duration.ofSeconds(2));
        assertTrue("failed: " + shown(root), shown(root).contains("Not installed: Not enough space"));

        // Noticed even if the installer's answer doesn't arrive.
        installLaunchable(LAUNCHER, "Binnacle");
        PackageInfo installed = shadowOf(app.getPackageManager()).getInternalMutablePackageInfo(LAUNCHER);
        installed.setLongVersionCode(2);
        installed.versionName = "0.2";
        idleFor(Duration.ofSeconds(2));
        assertTrue("installed: " + shown(root), shown(root).contains("Version 0.2 is installed."));
        for (Button b : buttons(root)) assertFalse("offer gone", b.getText().toString().endsWith("launcher 0.2"));
        assertFalse(new File(app.getCacheDir(), "launcher.apk").exists());
        find(root, "Open the launcher").performClick();
        assertEquals(LAUNCHER, shadowOf(app).getNextStartedActivity().getComponent().getPackageName());

        tapAndWait(root, "Look for a newer launcher");
        assertTrue(shown(root), shown(root).contains("The launcher is up to date."));
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void refusesALauncherFromAnotherKeyOrAnotherApp() throws Exception {
        String[][] wrong = {{app.getPackageName(), OUR_KEY, "The download is a different app."}, {LAUNCHER, "bb", "signed with a different key"}};
        for (String[] apk : wrong) {
            ActivityController<MainActivity> controller = launcherOffered(apk[0], apk[1]);
            View root = controller.get().getWindow().getDecorView();
            tapAndWait(root, "Look for the launcher");
            tapAndWait(root, "Download launcher 0.2");
            assertTrue(shown(root), shown(root).contains(apk[2]));
            find(root, "Download launcher 0.2");
            assertNull("nothing to install", Updater.LAUNCHER.downloaded);
            assertFalse("not kept", new File(app.getCacheDir(), "launcher.apk").exists());
            controller.pause().stop().destroy();
        }
        ActivityController<MainActivity> controller = launcherOffered(LAUNCHER, OUR_KEY);
        FakeServer.launcher = FakeServer.launcher.replace(LAUNCHER, app.getPackageName());
        tapAndWait(controller.get().getWindow().getDecorView(), "Look for the launcher");
        assertNull("Car Probe's build is no launcher", Updater.LAUNCHER.offered);
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    @Test
    public void saysWhyThereIsNoLauncherToInstall() throws Exception {
        ActivityController<MainActivity> controller = launcherOffered(LAUNCHER, OUR_KEY);
        View root = controller.get().getWindow().getDecorView();
        String release = FakeServer.launcher;
        FakeServer.launcher = null;
        tapAndWait(root, "Look for the launcher");
        assertTrue(shown(root), shown(root).contains("The server has no launcher to offer."));
        assertFalse("an old server didn't look at the credential", shown(root).contains("The server accepts this car."));

        FakeServer.launcher = release;
        shadowOf(app.getPackageManager()).setCanRequestPackageInstalls(false);
        tapAndWait(root, "Look for the launcher");
        while (shadowOf(app).getNextStartedActivity() != null) { }
        find(root, "Allow installing apps").performClick();
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(app).getNextStartedActivity().getAction());

        FakeServer.cutOff = true;
        tapAndWait(root, "Download launcher 0.2");
        assertTrue(shown(root), shown(root).contains("The download was cut off"));
        assertFalse(new File(app.getCacheDir(), "launcher.apk").exists());
        FakeServer.launcher = null;
        tapAndWait(root, "Download launcher 0.2");
        assertTrue(shown(root), shown(root).contains("The server doesn't offer this version any more."));
        FakeServer.offline = true;
        tapAndWait(root, "Look for the launcher");
        assertTrue(shown(root), shown(root).contains("No connection to the server"));

        Prefs.get(app).edit().remove(Prefs.DEVICE_KEY).apply();
        idleFor(Duration.ofSeconds(2));
        assertFalse("not connected", find(root, "Look for the launcher").isEnabled());
        controller.pause().stop().destroy();
    }

    /** Step 1 of a connected car, with launcher 0.2 on the server, whose APK says it is {@code pkg} signed by {@code signer}. */
    private ActivityController<MainActivity> launcherOffered(String pkg, String signer) {
        FakeServer.start("right-key");
        FakeServer.launcher = "{\"package\":\"" + LAUNCHER + "\",\"versionCode\":2,\"versionName\":\"0.2\",\"sha256\":\"" + Checks.sha256(LAUNCHER_APK)
                + "\",\"size\":" + LAUNCHER_APK.length + ",\"certSha256\":\"" + Checks.sha256(new Signature(OUR_KEY).toByteArray()) + "\",\"notes\":\"\"}";
        PackageInfo apk = new PackageInfo();
        apk.packageName = pkg;
        apk.setLongVersionCode(2);
        apk.signingInfo = signedWith(signer);
        shadowOf(app.getPackageManager()).setPackageArchiveInfo(new File(app.getCacheDir(), "launcher.apk").getPath(), apk);
        shadowOf(app.getPackageManager()).getInternalMutablePackageInfo(app.getPackageName()).signingInfo = signedWith(OUR_KEY);
        shadowOf(app.getPackageManager()).setCanRequestPackageInstalls(true);
        return stepOne("right-key");
    }

    private static SigningInfo signedWith(String signer) {
        SigningInfo info = Shadow.newInstanceOf(SigningInfo.class);
        shadowOf(info).setSignatures(new Signature[] {new Signature(signer)});
        return info;
    }

    /** The answer to the launcher's installation, as Android sends it to Car Probe. */
    private Intent installerAnswer(int status) {
        return new Intent(app, InstallReceiver.class).setAction("net.lipkau.binnacle.probe.LAUNCHER_INSTALL_STATUS")
                .putExtra(PackageInstaller.EXTRA_STATUS, status);
    }

    @Test
    public void onlyAndroidCanAnswerForTheInstaller() throws Exception {
        assertFalse("not open to other apps", app.getPackageManager().getReceiverInfo(new ComponentName(app, InstallReceiver.class), 0).exported);
        ActivityController<MainActivity> controller = launcherOffered(LAUNCHER, OUR_KEY);
        View root = controller.get().getWindow().getDecorView();
        for (String action : new String[] {"LAUNCHER_INSTALL_STATUS", "INSTALL_STATUS"}) {
            Intent forged = installerAnswer(PackageInstaller.STATUS_PENDING_USER_ACTION).setAction("net.lipkau.binnacle.probe." + action)
                    .setClass(app, MainActivity.class).putExtra(Intent.EXTRA_INTENT, new Intent("forged"));
            controller.newIntent(forged);
            idle();
            assertNull("opens nothing for another app", shadowOf(app).getNextStartedActivity());
            ActivityController<MainActivity> started = Robolectric.buildActivity(MainActivity.class, forged).setup();
            idle();
            assertNull("nor when it starts Car Probe", shadowOf(app).getNextStartedActivity());
            started.pause().stop().destroy();
        }
        controller.pause().stop().restart().resume();

        // The way Android sends its answer: through what Car Probe gave the installer.
        PackageInstaller installer = app.getPackageManager().getPackageInstaller();
        tapAndWait(root, "Look for the launcher");
        tapAndWait(root, "Download launcher 0.2");
        tapParked(root, "I'm parked: install launcher 0.2");
        waitForBackgroundWork();
        int session = installer.getMySessions().get(0).getSessionId();
        controller.pause().stop();
        app.sendBroadcast(installerAnswer(PackageInstaller.STATUS_PENDING_USER_ACTION).putExtra(PackageInstaller.EXTRA_SESSION_ID, session)
                .putExtra(Intent.EXTRA_INTENT, new Intent("confirm")));
        idle();
        assertNull("no question over another app", shadowOf(app).getNextStartedActivity());
        assertEquals("given up", 0, installer.getMySessions().size());
        controller.restart().resume();
        idleFor(Duration.ofSeconds(2));
        tapParked(root, "I'm parked: install launcher 0.2");
        waitForBackgroundWork();
        assertEquals("installs again", 1, installer.getMySessions().size());
        shadowOf(app).getBroadcastIntents().clear();
        // Robolectric leaves the status out here, so this shows only where the answer goes.
        shadowOf(installer).setSessionSucceeds(installer.getMySessions().get(0).getSessionId());
        idle();
        List<Intent> answers = shadowOf(app).getBroadcastIntents();
        assertEquals(1, answers.size());
        assertEquals(InstallReceiver.class.getName(), answers.get(0).getComponent().getClassName());
        app.sendBroadcast(installerAnswer(PackageInstaller.STATUS_SUCCESS));
        idle();
        assertEquals("Installed.", Updater.LAUNCHER.status);
        controller.pause().stop().destroy();
        assertNoCrash();
    }

    private void tapAndWait(View root, String button) throws Exception {
        find(root, button).performClick();
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
    }

    private static EditText editText(View v) {
        if (v instanceof EditText) return (EditText) v;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                EditText found = editText(g.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String shown(View root) {
        List<String> texts = new ArrayList<>();
        texts(root, texts);
        return texts.toString();
    }

    /** Answers every HTTPS request of this JVM like the probe server, without a network. */
    private static final class FakeServer extends URLStreamHandler {
        static final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        /** Instead of a status: the connection breaks while the report is being sent. */
        static final int BREAKS = -1;
        /** The status for a report with this SHA-256. Every other report is accepted. */
        static final Map<String, Integer> refusals = new ConcurrentHashMap<>();
        /** Whether this server can continue an upload. Servers before 1.2 can't. */
        static volatile boolean continues;
        /** What arrived of each report, by its SHA-256. */
        static final Map<String, byte[]> received = new ConcurrentHashMap<>();
        /** The connection breaks after this many bytes of a report, unless they finish it. */
        static volatile int breakAfter;
        /** After that, the server can't be reached any more. */
        static volatile boolean staysBroken;
        /** How many uploads began to send their report. */
        static volatile int bodies;
        /** The Content-Range of every upload that continues one. */
        static final List<String> ranges = Collections.synchronizedList(new ArrayList<>());
        /** The answer to an update check, or null without a release. */
        static volatile String update;
        /** The same for the launcher, whose APK is LAUNCHER_APK. */
        static volatile String launcher;
        /** The connection breaks in the middle of an APK. */
        static volatile boolean cutOff;
        /** The server answers once this is open. */
        static volatile CountDownLatch answer;
        private static final String LAUNCHER_PATH = "/v1/launcher/";
        static final String CODE = "123456789";
        static final String LINK = "https://auth.example/device?code=" + CODE;
        /** What the owner did with the code, as the server tells it. */
        static volatile String state;
        static volatile String message;
        static volatile String passphrase;
        /** The credential of the car that is being connected. */
        static volatile String pairing;
        static final List<String> disconnected = Collections.synchronizedList(new ArrayList<>());
        /** Why the server doesn't accept a credential. */
        static volatile String refusal;
        static volatile boolean offline;
        /** The credentials sent with a check for internet. */
        static final Set<String> healthKeys = ConcurrentHashMap.newKeySet();
        /** How many accepted passphrases the car gets no answer to. */
        static volatile int passphraseAnswersLost;
        /** The car gets no answer when it asks whether it is connected. */
        static volatile boolean checksLost;
        private static volatile String acceptedKey;
        private static boolean installed;

        static void start(String key) {
            acceptedKey = key;
            answer = new CountDownLatch(0);
            requests.clear();
            refusals.clear();
            continues = false;
            received.clear();
            breakAfter = Integer.MAX_VALUE;
            staysBroken = false;
            bodies = 0;
            ranges.clear();
            update = null;
            launcher = null;
            cutOff = false;
            state = "pending";
            message = "";
            passphrase = null;
            pairing = null;
            disconnected.clear();
            refusal = "unauthorized";
            offline = false;
            healthKeys.clear();
            passphraseAnswersLost = 0;
            checksLost = false;
            // Java allows one factory per JVM.
            if (!installed) URL.setURLStreamHandlerFactory(protocol -> protocol.equals("https") ? new FakeServer() : null);
            installed = true;
        }

        @Override
        protected URLConnection openConnection(URL url) {
            return new HttpsURLConnection(url) {
                private int code;
                private String error = "refused";
                private final ByteArrayOutputStream body = new ByteArrayOutputStream();

                @Override public int getResponseCode() throws IOException {
                    if (code != 0) return code;
                    if (offline) throw new ConnectException("offline");
                    requests.add(getRequestMethod() + " " + url.getPath());
                    boolean interrupted = false;
                    while (answer.getCount() > 0) {
                        try {
                            answer.await();
                        } catch (InterruptedException e) {
                            interrupted = true; // The answer may already be on its way.
                        }
                    }
                    if (interrupted) Thread.currentThread().interrupt();
                    if (url.getPath().equals("/healthz")) {
                        healthKeys.add(getRequestProperty("Authorization"));
                        return code = 200;
                    }
                    String key = getRequestProperty("Authorization").substring("Bearer ".length());
                    if (url.getPath().equals("/v1/pairing")) {
                        if (getRequestMethod().equals("POST")) pairing = key;
                        if (state.equals("connected") && key.equals(pairing)) acceptedKey = key;
                        code = getRequestMethod().equals("POST") ? 201 : 200;
                    } else if (url.getPath().equals("/v1/passphrase")) {
                        if (body.toString("UTF-8").equals(new JSONObject(Collections.singletonMap("passphrase", passphrase)).toString())) {
                            acceptedKey = key;
                            if (passphraseAnswersLost-- > 0) throw new ConnectException("lost");
                            code = 201;
                        } else {
                            error = "That isn't the passphrase.";
                            code = 403;
                        }
                    } else if (url.getPath().equals("/v1/credential")) {
                        disconnected.add(key);
                        code = 204;
                    } else if (checksLost) {
                        throw new ConnectException("lost");
                    } else if (!key.equals(acceptedKey)) {
                        error = refusal;
                        code = 401;
                    } else if (getRequestMethod().equals("PUT")) code = refusals.getOrDefault(sha256(), 201);
                    else if (url.getPath().startsWith(LAUNCHER_PATH)) code = launcher != null ? 200 : 404;
                    else code = update != null && url.getPath().equals("/v1/update") || asksForReport() ? 200 : 404;
                    return code;
                }

                @Override public InputStream getInputStream() {
                    if (url.getPath().startsWith(LAUNCHER_PATH + "apk/")) return apk();
                    String answer = url.getPath().equals(LAUNCHER_PATH + "update") ? launcher : url.getPath().equals("/v1/pairing") ? pairingAnswer()
                            : getRequestMethod().equals("DELETE") || url.getPath().equals("/v1/passphrase") ? ""
                            : asksForReport() ? "{\"received\":" + received.getOrDefault(sha256(), new byte[0]).length + "}"
                            : getRequestMethod().equals("GET") ? update
                            : "{\"sha256\":\"" + Checks.sha256(received.get(sha256())) + "\"}";
                    return new ByteArrayInputStream(answer.getBytes(StandardCharsets.UTF_8));
                }

                @Override public InputStream getErrorStream() {
                    return new ByteArrayInputStream(new JSONObject(Collections.singletonMap("error", error)).toString().getBytes(StandardCharsets.UTF_8));
                }

                private InputStream apk() {
                    if (!cutOff) return new ByteArrayInputStream(LAUNCHER_APK);
                    return new SequenceInputStream(new ByteArrayInputStream(LAUNCHER_APK, 0, 5), new InputStream() {
                        @Override public int read() throws IOException {
                            throw new ProtocolException("unexpected end of stream");
                        }
                    });
                }

                private String pairingAnswer() {
                    // An interval of 0 is as fast as the app goes.
                    return getRequestMethod().equals("POST")
                            ? "{\"code\":\"" + CODE + "\",\"page\":\"https://auth.example/device\",\"link\":\"" + LINK + "\",\"expiresIn\":600,\"interval\":0}"
                            : "{\"state\":\"" + state + "\",\"message\":\"" + message + "\"}";
                }

                @Override public OutputStream getOutputStream() throws IOException {
                    if (!getRequestMethod().equals("PUT")) return body;
                    if (refusals.getOrDefault(sha256(), 0) == BREAKS) throw new IOException("Broken pipe");
                    String range = getRequestProperty("Content-Range");
                    if (range == null) received.put(sha256(), new byte[0]);
                    else ranges.add(range);
                    bodies++;
                    return new OutputStream() {
                        private int left = breakAfter;

                        @Override public void write(int b) {
                            throw new UnsupportedOperationException();
                        }

                        @Override public void write(byte[] b, int off, int len) throws IOException {
                            byte[] before = received.get(sha256());
                            int n = Math.min(len, left);
                            byte[] now = Arrays.copyOf(before, before.length + n);
                            System.arraycopy(b, off, now, before.length, n);
                            received.put(sha256(), now);
                            left -= n;
                            if (n < len && staysBroken) offline = true;
                            if (n < len) throw new IOException("Broken pipe");
                        }
                    };
                }

                private boolean asksForReport() {
                    return continues && getRequestMethod().equals("GET") && url.getPath().startsWith("/v1/reports/");
                }

                private String sha256() {
                    return url.getPath().substring(url.getPath().lastIndexOf('/') + 1);
                }

                @Override public void connect() { }
                @Override public void disconnect() { }
                @Override public boolean usingProxy() { return false; }
                @Override public String getCipherSuite() { return ""; }
                @Override public Certificate[] getLocalCertificates() { return null; }
                @Override public Certificate[] getServerCertificates() { return null; }
            };
        }
    }

    private void assertNoCrash() throws Exception {
        Report.flush();
        File errors = new File(Report.dir(), "errors.txt");
        if (!errors.exists()) return;
        String text = new String(Files.readAllBytes(errors.toPath()), StandardCharsets.UTF_8);
        System.out.println("--- errors.txt ---\n" + text);
        assertFalse("crash recorded: " + text, text.contains("CRASH"));
    }

    private void waitForBackgroundWork() throws Exception {
        for (int i = 0; i < 300; i++) {
            idle();
            Thread.sleep(100);
            boolean busy = false;
            for (Thread t : Thread.getAllStackTraces().keySet()) {
                String n = t.getName();
                busy |= n.equals("scan") || n.equals("export") || n.equals("save") || n.equals("snapshot") || n.equals("upload")
                        || n.equals("cameratest") || n.equals("update") || n.equals("connect") || n.equals("upload-abort") || n.equals("internet-test");
            }
            if (!busy) return;
        }
        throw new AssertionError("background work did not finish");
    }

    private static void idle() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10));
    }

    private static void idleFor(Duration d) {
        shadowOf(Looper.getMainLooper()).idleFor(d);
    }

    private static Button find(View root, String label) {
        for (Button b : buttons(root)) if (label.contentEquals(b.getText())) return b;
        throw new AssertionError("no button " + label);
    }

    private static List<Button> buttons(View root) {
        List<Button> out = new ArrayList<>();
        collect(root, out);
        return out;
    }

    private static void collect(View v, List<Button> out) {
        if (v instanceof Button && !(v instanceof android.widget.CheckBox) && v.getVisibility() == View.VISIBLE) out.add((Button) v);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) collect(g.getChildAt(i), out);
        }
    }
}
