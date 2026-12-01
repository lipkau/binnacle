package app.carprobe.dynavin;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Application;
import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.location.Location;
import android.location.LocationManager;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
        assertEquals("com.vendor.hud", Prefs.get(app).getString(Prefs.WAKE_APP, null));
    }

    @Test
    public void serviceTrialIsAnsweredInItsOwnSection() throws Exception {
        grantEverything();
        ServiceController<RecorderService> service = Robolectric.buildService(RecorderService.class,
                new Intent().putExtra("why", RecorderService.WHY_USER)).create().startCommand(0, 1);
        Prefs.get(app).edit().clear().putInt(Prefs.STEP, 10).putString(Prefs.STEP_NAME, "Test the info display")
                .putString(Prefs.HOME_APP, "com.vendor.launcher").putString(Prefs.WAKE_APP, "com.vendor.hud").apply();
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class).setup();
        idle();
        View root = controller.get().getWindow().getDecorView();
        find(root, "Connect to a background service").performClick();
        idle();
        android.app.AlertDialog dialog = (android.app.AlertDialog) org.robolectric.shadows.ShadowDialog.getLatestDialog();
        shadowOf(dialog).clickOnItem(0);
        idle();
        List<String> texts = new ArrayList<>();
        texts(root, texts);
        int tried = -1;
        int count = 0;
        int section5 = -1;
        for (int i = 0; i < texts.size(); i++) {
            if (texts.get(i).startsWith("Last tried: com.vendor.launcher")) { tried = i; count++; }
            if (texts.get(i).startsWith("5. ")) section5 = i;
        }
        assertEquals("asked once: " + texts, 1, count);
        assertTrue("asked in section 4", section5 > 0 && tried < section5);
        find(root, "Disconnect from services").performClick();
        idle();
        texts.clear();
        texts(root, texts);
        for (String t : texts) assertFalse("question gone after disconnecting", t.startsWith("Last tried"));
        controller.pause().stop().destroy();
        service.destroy();
        assertNoCrash();
    }

    @Test
    public void driveKeepsSpeedButNoPlaces() throws Exception {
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
        idleFor(Duration.ofSeconds(5));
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
        assertTrue("vendor speed: " + drive, drive.contains("com.vendor.can.SPEED\tspeed\t69"));
        assertTrue("nested value", drive.contains("com.vendor.can.SPEED\tsub.rpm\t18"));
        assertTrue("distance about 264 m: " + drive, drive.contains("distance_km 0.26"));
        assertTrue("broadcasts counted", drive.contains("# broadcasts com.vendor.can.SPEED 20"));
        String timeline = new String(Files.readAllBytes(new File(Report.dir(), "timeline.log").toPath()), StandardCharsets.UTF_8);
        assertTrue("other events return afterwards", timeline.contains("after the drive"));
        for (String text : new String[] {drive, timeline}) {
            assertFalse("no street", text.contains("Hauptweg"));
            assertFalse("no latitude", text.contains("50.11"));
            assertFalse("no longitude", text.contains("8.68"));
        }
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
        Scan.run(app, progress -> { });
        Report.event("MARK", "test event");
        File zip = Exporter.build(app, true);
        Set<String> names = new HashSet<>();
        try (ZipFile z = new ZipFile(zip)) {
            Enumeration<? extends ZipEntry> entries = z.entries();
            while (entries.hasMoreElements()) names.add(entries.nextElement().getName());
        }
        for (String expected : new String[] {"system.txt", "props.txt", "shell.txt", "settings.txt", "connections.txt",
                "packages.tsv", "timeline.log", "final-state.txt", "logcat.txt", Scan.ACTIONS_FILE}) {
            assertTrue("report contains " + expected + " but has " + names, names.contains(expected));
        }
        String system = new String(Files.readAllBytes(new File(Report.dir(), "system.txt").toPath()), StandardCharsets.UTF_8);
        assertTrue("call handling is described", system.contains("dialer role available"));
        assertFalse("saved somewhere", Exporter.saveEverywhere(app, zip).isEmpty());
        assertNoCrash();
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
        java.util.List<ComponentName> reachable = service.get().reachableServices("com.vendor.launcher");
        assertEquals("only the open service is offered", 1, reachable.size());
        String bound = service.get().wake(reachable, true);
        assertTrue("bind reported: " + bound, bound.contains("of 1 connection requests"));
        String started = service.get().wake(reachable, false);
        assertTrue("start reported: " + started, started.contains("of 1 start requests"));
        service.get().releaseServices();
        assertNull("a vendor service is never stopped", shadowOf(app).getNextStoppedService());
        assertTrue("started service stays listed", RecorderService.startedServices().contains("com.vendor.launcher"));
        service.get().launchLater("com.zjinnova.zlink", 5000);
        assertTrue("pending launch can be cancelled", service.get().cancelLaunch());
        assertFalse("nothing left to cancel", service.get().cancelLaunch());
        assertTrue("radio command never reaches another app", service.get().runTransport("session_next", "com.vendor.dabradio").startsWith("Not sent"));
        assertTrue("home state lists the default", Scan.homeState(app).contains("default home"));
        idleFor(Duration.ofSeconds(3));
        service.destroy();
        Report.flush();
        String timeline = new String(Files.readAllBytes(new File(Report.dir(), "timeline.log").toPath()), StandardCharsets.UTF_8);
        assertTrue("vendor broadcast recorded", timeline.contains("com.vendor.radio.FREQ_CHANGED"));
        assertTrue("frequency kept", timeline.contains("freq=10450"));
        assertFalse("address redacted", timeline.contains("AA:BB:CC:DD:EE:FF"));
        assertNoCrash();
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
                busy |= n.equals("scan") || n.equals("export") || n.equals("save") || n.equals("snapshot");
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
