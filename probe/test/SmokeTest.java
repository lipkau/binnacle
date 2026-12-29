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
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.content.pm.Signature;
import android.database.Cursor;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.DeviceKey;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowBinder;
import org.robolectric.shadows.ShadowCameraCharacteristics;
import org.robolectric.shadows.ShadowCameraManager;
import org.robolectric.shadows.ShadowDialog;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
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

import javax.net.ssl.HttpsURLConnection;

/** Walks the whole app on a simulated Android 14 and taps every button on every step. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = ProbeApp.class)
public class SmokeTest {
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        installLaunchable("com.vendor.dabradio", "DAB Radio");
        installLaunchable("com.zjinnova.zlink", "ZLink");
        installHome("com.vendor.launcher", "Car Home");
        installLaunchable("com.vendor.hud", "HUD");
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
                if (label.equals("Next") || label.equals("Back")) continue;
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
        File zip = Exporter.build(app, true);
        Set<String> names = new HashSet<>();
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> entries = z.entries();
            while (entries.hasMoreElements()) names.add(entries.nextElement().getName());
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

    @Test
    public void deviceKeyIsCheckedWhenEntered() throws Exception {
        FakeServer.start("right-key");
        Uploader.status = "";
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 12).putString(Prefs.STEP_NAME, "Save the report").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        enterKey(root, "Enter the device key", "wrong-key");
        assertTrue("typo shown: " + shown(root), shown(root).contains("doesn't accept this device key"));
        enterKey(root, "Change the device key", "right-key");
        assertTrue("right key confirmed: " + shown(root), shown(root).contains("The server accepts the device key."));
        assertEquals(Arrays.asList("GET /v1/update", "GET /v1/update"), FakeServer.requests);
        controller.pause().stop().destroy();
        assertNoCrash();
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
    public void keyCannotChangeWhileItIsChecked() throws Exception {
        FakeServer.start("right-key");
        FakeServer.answer = new CountDownLatch(1);
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 12).putString(Prefs.STEP_NAME, "Save the report")
                .putString(Prefs.DEVICE_KEY, "wrong-key").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        Uploader.checkKey(app);
        find(root, "Change the device key").performClick();
        idle();
        assertNull("no key entry during the check", ShadowDialog.getLatestDialog());

        FakeServer.answer.countDown();
        waitForBackgroundWork();
        find(root, "Change the device key").performClick();
        idle();
        assertTrue("key entry after the check", ShadowDialog.getLatestDialog() instanceof AlertDialog);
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
        assertTrue("reason shown: " + Uploader.status, Uploader.status.contains("doesn't accept this device key"));
        assertEquals("still waiting", 1, Uploader.waiting(app).length);

        Prefs.get(app).edit().putString(Prefs.DEVICE_KEY, "right-key").apply();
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
                && Uploader.status.contains("report-1-large.zip stays waiting: The report is larger"));
    }

    @Test
    public void deviceKeyLoadsFromTheUsbStick() throws Exception {
        String key = "Zx8Cv7Bn6Mm5Lk4Jh3Gf2Dd1";
        FakeServer.start(key);
        Uploader.status = "";
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 12).putString(Prefs.STEP_NAME, "Save the report").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();

        pickKeyFile(controller.get(), root, Checks.sha256(key.getBytes(StandardCharsets.UTF_8)) + "\n");
        AlertDialog refused = (AlertDialog) ShadowDialog.getLatestDialog();
        assertTrue("hash refused", shadowOf(refused).getMessage().toString().contains("The hash belongs on the probe server"));
        assertFalse("no key saved", Prefs.get(app).contains(Prefs.DEVICE_KEY));
        refused.dismiss();

        pickKeyFile(controller.get(), root, "\uFEFF" + key + "\r\n");
        AlertDialog delete = (AlertDialog) ShadowDialog.getLatestDialog();
        assertTrue("asks to delete the file", shadowOf(delete).getTitle().toString().contains("Delete device-key.txt"));
        assertEquals(key, Prefs.get(app).getString(Prefs.DEVICE_KEY, null));
        delete.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        waitForBackgroundWork();
        idleFor(Duration.ofSeconds(2));
        assertTrue("key confirmed: " + shown(root), shown(root).contains("The server accepts the device key."));

        controller.pause().stop().destroy();
        Report.flush();
        String timeline = new String(Files.readAllBytes(new File(Report.dir(), "timeline.log").toPath()), StandardCharsets.UTF_8);
        assertTrue("load recorded", timeline.contains("device key loaded from file"));
        assertFalse("key never in the report", timeline.contains(key));
        assertNoCrash();
    }

    /** Taps the load button in step 13 and picks a file with this content. */
    private void pickKeyFile(MainActivity activity, View root, String content) throws Exception {
        find(root, "Load the key from the USB stick").performClick();
        idle();
        Intent picker = shadowOf(activity).getNextStartedActivityForResult().intent;
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.getAction());
        File file = new File(app.getCacheDir(), "device-key.txt");
        Files.write(file.toPath(), content.getBytes(StandardCharsets.UTF_8));
        shadowOf(activity).receiveResult(picker, MainActivity.RESULT_OK, new Intent().setData(Uri.fromFile(file)));
        waitForBackgroundWork();
        // The screen refreshes once a second.
        idleFor(Duration.ofSeconds(2));
    }

    /** Types a key in step 13, saves it and confirms that the car is parked. */
    private void enterKey(View root, String button, String key) throws Exception {
        find(root, button).performClick();
        idle();
        AlertDialog entry = (AlertDialog) ShadowDialog.getLatestDialog();
        editText(entry.getWindow().getDecorView()).setText(key);
        entry.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        AlertDialog parked = (AlertDialog) ShadowDialog.getLatestDialog();
        assertTrue("asks whether the car is parked", parked != entry);
        parked.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        waitForBackgroundWork();
        // The screen refreshes once a second.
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
        /** The server answers once this is open. */
        static volatile CountDownLatch answer;
        private static volatile String acceptedKey;
        private static boolean installed;

        static void start(String key) {
            acceptedKey = key;
            answer = new CountDownLatch(0);
            requests.clear();
            refusals.clear();
            // Java allows one factory per JVM.
            if (!installed) URL.setURLStreamHandlerFactory(protocol -> protocol.equals("https") ? new FakeServer() : null);
            installed = true;
        }

        @Override
        protected URLConnection openConnection(URL url) {
            return new HttpsURLConnection(url) {
                private final ByteArrayOutputStream body = new ByteArrayOutputStream();
                private int code;

                @Override public int getResponseCode() {
                    if (code != 0) return code;
                    try {
                        answer.await();
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                    requests.add(getRequestMethod() + " " + url.getPath());
                    if (!("Bearer " + acceptedKey).equals(getRequestProperty("Authorization"))) code = 401;
                    else code = getRequestMethod().equals("PUT") ? refusals.getOrDefault(sha256(), 201) : 404;
                    return code;
                }

                @Override public InputStream getInputStream() {
                    return new ByteArrayInputStream(("{\"sha256\":\"" + Checks.sha256(body.toByteArray()) + "\"}").getBytes(StandardCharsets.UTF_8));
                }

                @Override public InputStream getErrorStream() {
                    return new ByteArrayInputStream("{\"error\":\"refused\"}".getBytes(StandardCharsets.UTF_8));
                }

                @Override public OutputStream getOutputStream() throws IOException {
                    if (refusals.getOrDefault(sha256(), 0) == BREAKS) throw new IOException("Broken pipe");
                    return body;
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
                        || n.equals("key file")
                        || n.equals("cameratest");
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
