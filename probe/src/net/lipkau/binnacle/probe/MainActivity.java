package net.lipkau.binnacle.probe;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.Installer;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The guided test. Every step can be skipped, and answers are saved as soon as they are tapped. */
public final class MainActivity extends Activity {
    private static final int BG = 0xFF0D0F12;
    private static final int PANEL = 0xFF181C21;
    private static final int RAISED = 0xFF2A313A;
    private static final int TEXT = 0xFFF4F5F6;
    private static final int DIM = 0xFFB4BBC4;
    private static final int AMBER = 0xFFFFB347;
    private static final int ON_AMBER = 0xFF1D1305;
    private static final int GOOD = 0xFF7BD88F;

    private static final int REQUEST_PERMISSIONS = 1;
    private static final int REQUEST_SAVE = 2;
    private static final int REQUEST_CAMERA = 3;
    private static final Pattern RADIO_APP = Pattern.compile("radio|tuner|\\bdab|\\bfm\\b");
    private static final Pattern PHONE_APP = Pattern.compile("zlink|z-link|qlink|q-link|carlink|carplay|autokit|zjinnova");

    private static final String[] TITLES = {
            "Get ready", "Pick the apps", "Scan the system", "Watch the radio", "Test radio control",
            "Test the buttons", "Test the phones", "Test a call", "Test opening by itself", "Test a fresh start", "Test the info display",
            "Record a drive", "Save the report",
    };
    private static final int STEP_SCAN = 2;
    private static final int STEP_LAST = TITLES.length - 1;

    /** The visible Car Probe, or null. Used only on the main thread. */
    static MainActivity onScreen;

    private static volatile boolean scanning;
    private static volatile String scanProgress = "";
    private static volatile boolean browsed;
    private static volatile String exportStatus = "";
    private static volatile boolean exporting;
    private boolean launchArmed;
    /** One snapshot at a time: a fair lock lets them run in the order they were asked for. */
    private static final java.util.concurrent.locks.ReentrantLock SNAPSHOT = new java.util.concurrent.locks.ReentrantLock(true);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;
    private LinearLayout content;
    private ScrollView scroll;
    private TextView stepLabel;
    private TextView titleView;
    private TextView recordingLabel;
    private Button back;
    private Button next;
    private TextView liveKey;
    private TextView liveSession;
    private TextView liveScan;
    private TextView liveExport;
    private TextView liveHome;
    private TextView liveDrive;
    private TextView liveUpload;
    private TextView liveUpdate;
    private TextView liveLauncher;
    private TextView liveConnection;
    private TextView liveCode;
    /** What step 1 and step 13 were drawn for: their buttons depend on it. */
    private Connection.Waiting shownWaiting;
    private boolean shownReady;
    private boolean shownKey;
    private List<Object> shownOffers;
    private TextView liveMic;
    private TextView liveStation;
    private final Map<String, TextView> liveButtons = new LinkedHashMap<>();
    private TextView liveCamera;
    private TextView liveInternet;
    private String lastKey = "Nothing pressed yet";
    private int step;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshLive();
            handler.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = Prefs.get(this);
        step = savedStep();
        noticeUpdate();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(buildShell());
    }

    /** After an update, Android may have turned notification access off. Step 1 shows it; go there if it is off. */
    private void noticeUpdate() {
        long current = Installer.installedVersion(this);
        long seen = prefs.getLong(Prefs.SEEN_VERSION, current);
        prefs.edit().putLong(Prefs.SEEN_VERSION, current).apply();
        if (seen == current) return;
        Report.event("UPDATE", "now running version " + version(getPackageName()) + " (" + current + "), was " + seen);
        if (!Perms.notificationAccess(this)) step = 0;
    }

    @Override
    protected void onResume() {
        super.onResume();
        render();
        handler.post(tick);
    }

    @Override
    protected void onStart() {
        super.onStart();
        onScreen = this;
        Connection.onScreen(true);
        Uploader.ensureScheduled(this);
        RecorderService service = RecorderService.instance;
        if (service != null && service.cancelLaunch()) {
            Toast.makeText(this, "Background test cancelled: you came back before it ran", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    protected void onStop() {
        if (onScreen == this) onScreen = null;
        Connection.onScreen(false);
        RecorderService service = RecorderService.instance;
        String pkg = prefs.getString(Prefs.PHONE_APP, null);
        if (launchArmed && service != null && pkg != null && !isChangingConfigurations()) {
            launchArmed = false;
            service.launchLater(pkg, 8000);
        }
        super.onStop();
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(tick);
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        // Asked for only by the camera test's button, after the user said the car is parked.
        if (code == REQUEST_CAMERA && Perms.camera(this)) Cameras.startOpenTest(this);
        render();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            InputDevice device = e.getDevice();
            lastKey = KeyEvent.keyCodeToString(e.getKeyCode()) + "  (scan code " + e.getScanCode() + ", from "
                    + (device == null ? "unknown" : device.getName()) + ")";
            Report.event("KEY", lastKey);
            if (e.getRepeatCount() == 0) Buttons.heard(KeyEvent.keyCodeToString(e.getKeyCode()));
        }
        return super.dispatchKeyEvent(e);
    }

    private View buildShell() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(BG);
        root.setPadding(dp(28), dp(18), dp(28), dp(16));

        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        stepLabel = text("", 16, DIM);
        titleView = text("", 30, TEXT);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titles.addView(stepLabel);
        titles.addView(titleView);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        recordingLabel = text("", 16, DIM);
        header.addView(recordingLabel);
        root.addView(header);

        scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(0, dp(12), 0, dp(12));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout footer = new LinearLayout(this);
        back = button("Back", false, v -> goTo(step - 1));
        next = button("Next", true, v -> goTo(step + 1));
        footer.addView(back, new LinearLayout.LayoutParams(dp(180), dp(68)));
        footer.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        footer.addView(next, new LinearLayout.LayoutParams(dp(240), dp(68)));
        root.addView(footer);
        return root;
    }

    /** Resumes by step name, so an update that inserts steps does not land on the wrong screen. */
    private int savedStep() {
        String name = prefs.getString(Prefs.STEP_NAME, null);
        for (int i = 0; name != null && i < TITLES.length; i++) if (TITLES[i].equals(name)) return i;
        return Math.max(0, Math.min(prefs.getInt(Prefs.STEP, 0), STEP_LAST));
    }

    private void goTo(int target) {
        step = Math.max(0, Math.min(target, STEP_LAST));
        Connection.cancel(); // The code is on step 1 only.
        prefs.edit().putInt(Prefs.STEP, step).putString(Prefs.STEP_NAME, TITLES[step]).apply();
        Report.event("MARK", "step " + (step + 1) + ": " + TITLES[step]);
        render();
        scroll.scrollTo(0, 0);
    }

    private void render() {
        liveKey = null;
        liveSession = null;
        liveScan = null;
        liveExport = null;
        liveHome = null;
        liveDrive = null;
        liveUpload = null;
        liveUpdate = null;
        liveLauncher = null;
        liveConnection = null;
        liveCode = null;
        shownWaiting = Connection.waiting;
        shownReady = Connection.ready(this);
        shownKey = prefs.contains(Prefs.DEVICE_KEY);
        liveMic = null;
        liveStation = null;
        liveButtons.clear();
        liveCamera = null;
        liveInternet = null;
        content.removeAllViews();
        stepLabel.setText("Step " + (step + 1) + " of " + TITLES.length);
        titleView.setText(TITLES[step]);
        back.setVisibility(step == 0 ? View.INVISIBLE : View.VISIBLE);
        next.setVisibility(step == STEP_LAST ? View.INVISIBLE : View.VISIBLE);
        // A recording that was cut off goes on from any step, but one that the owner stopped only in the steps that need it.
        boolean wanted = step >= STEP_SCAN && step < STEP_LAST || prefs.getBoolean(Prefs.RECORDING, false);
        if (wanted && RecorderService.instance == null) startRecording();
        switch (step) {
            case 0: stepReady(); break;
            case 1: stepApps(); break;
            case 2: stepScan(); break;
            case 3: stepRadio(); break;
            case 4: stepControl(); break;
            case 5: stepButtons(); break;
            case 6: stepPhones(); break;
            case 7: stepCall(); break;
            case 8: stepAutoOpen(); break;
            case 9: stepFreshStart(); break;
            case 10: stepCluster(); break;
            case 11: stepDrive(); break;
            default: stepSave(); break;
        }
        refreshLive();
    }

    private void startRecording() {
        prefs.edit().putBoolean(Prefs.RECORDING, true).apply();
        try {
            RecorderService.start(this, RecorderService.WHY_USER);
        } catch (Throwable t) {
            Report.error("start recording", t);
        }
    }

    private void refreshLive() {
        // Checking and connecting run in the background, so their buttons change once the answer is there.
        boolean connectionChanged = Connection.waiting != shownWaiting || Connection.ready(this) != shownReady
                || prefs.contains(Prefs.DEVICE_KEY) != shownKey;
        if (liveLauncher != null) Updater.LAUNCHER.forgetInstalled(this);
        if (liveUpdate != null && !offers().equals(shownOffers)
                || (liveConnection != null || liveUpload != null) && connectionChanged) {
            render();
            return;
        }
        boolean recording = RecorderService.instance != null;
        String missing = prefs.getString(Prefs.NOT_RECORDED, null);
        recordingLabel.setText((Report.driving() ? "● Drive mode · numbers only" : recording ? "● Recording · " + Report.eventCount() + " events" : "Not recording")
                + (missing == null ? "" : "\nNot recorded: " + missing));
        recordingLabel.setTextColor(recording ? GOOD : DIM);
        if (liveKey != null) liveKey.setText(lastKey);
        if (liveScan != null) {
            boolean done = prefs.getBoolean(Prefs.SCAN_DONE, false);
            String problems = prefs.getString(Prefs.SCAN_PROBLEMS, "");
            liveScan.setText(scanning ? scanProgress + "…" : !done ? "Not started"
                    : problems.isEmpty() ? "Scan finished. Tap Next."
                    : "Scan finished, but these parts failed: " + problems + ". The report says why. Tap Next, or run it again.");
        }
        // Leaving the scan screen would not stop the scan, but a report saved meanwhile would miss parts of it.
        next.setEnabled(!(step == STEP_SCAN && scanning));
        next.setAlpha(next.isEnabled() ? 1f : 0.4f);
        if (liveUpload != null) liveUpload.setText(uploadText());
        if (liveUpdate != null) liveUpdate.setText(Updater.PROBE.status.isEmpty() ? "Not checked yet" : Updater.PROBE.status);
        if (liveLauncher != null) liveLauncher.setText(launcherText());
        if (liveConnection != null) liveConnection.setText(Connection.text(this));
        if (liveCode != null) liveCode.setText(timeLeft(shownWaiting.secondsLeft()));
        if (liveMic != null) liveMic.setText(Audio.testStatus.isEmpty() ? "Not tested yet" : Audio.testStatus);
        if (liveCamera != null) liveCamera.setText(Cameras.testStatus.isEmpty() ? "Not tested yet" : Cameras.testStatus);
        if (liveInternet != null) liveInternet.setText(InternetTest.status());
        if (liveExport != null) liveExport.setText(exportStatus);
        if (liveStation != null) liveStation.setText(stationText());
        for (Map.Entry<String, TextView> e : liveButtons.entrySet()) e.getValue().setText(Buttons.status(e.getKey()));
        if (liveSession != null) liveSession.setText(sessionText());
        if (liveDrive != null) liveDrive.setText(driveText());
        if (liveHome != null) liveHome.setText(homeText());
    }

    /** What the buttons for installing in step 1 depend on. */
    private List<Object> offers() {
        return Arrays.asList(Updater.PROBE.offered, Updater.PROBE.downloaded, Updater.LAUNCHER.offered, Updater.LAUNCHER.downloaded,
                Installer.installedVersion(this, Updater.LAUNCHER.pkg));
    }

    private String launcherText() {
        String installed = version(Updater.LAUNCHER.pkg);
        String now = installed == null ? "Not installed." : "Version " + installed + " is installed.";
        return Updater.LAUNCHER.status.isEmpty() ? now : now + "\n" + Updater.LAUNCHER.status;
    }

    private String stationText() {
        RecorderService service = RecorderService.instance;
        if (service == null) return "Recording has not started";
        String fm = service.setting(SettingsWatch.FM_STATION);
        String dab = service.setting(SettingsWatch.DAB_STATION);
        return fm == null && dab == null ? "The unit stores no station name" : "FM: " + fm + "\nDAB+: " + dab;
    }

    private String sessionText() {
        RecorderService service = RecorderService.instance;
        if (service == null) return "Recording has not started";
        if (!Perms.notificationAccess(this)) return "Radio status unavailable: notification access is missing (step 1)";
        String pkg = service.sessionSummary(prefs.getString(Prefs.RADIO_APP, null));
        if (pkg != null) return "Radio media session found: " + pkg;
        return "The radio app has no media session. Start the radio and come back. Other sessions: " + service.otherSessions();
    }

    // Steps

    private void stepReady() {
        note("Car Probe version " + version(getPackageName()));
        body("Park the car and leave the ignition on. This takes about 40 minutes plus an optional drive, and you can skip any step.");
        body("Car Probe only observes. It sends radio commands and opens apps only when you tap a test button. "
                + "It records app names, connection events, station names and your phones' Bluetooth names. Bluetooth "
                + "addresses are shortened, and message and notification texts are not recorded. The optional drive test "
                + "records where, when and how fast you drove. Car Probe uses the internet only for the "
                + "probe server: to upload the reports you saved and crash reports, which you can turn off in step 13, and when you connect, "
                + "check for updates, get the launcher or test the internet in step 7. It works the same without it.");
        if (prefs.getLong(Prefs.SEEN_VERSION, 0) > 0 && !Perms.notificationAccess(this)) {
            note("After an update, check that notification access below is still allowed.");
        }
        heading("Allow access");
        permission("Bluetooth, phone status and notifications", Perms.bluetooth(this) && Perms.phoneState(this) && Perms.notifications(this), v ->
                requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.READ_PHONE_STATE,
                        Manifest.permission.POST_NOTIFICATIONS}, REQUEST_PERMISSIONS));
        permission("Notification access (reads the radio status, and lets a recording go on after the unit slept)", Perms.notificationAccess(this), v -> openNotificationAccess());
        permission("Usage access (sees which app is in front)", Perms.usageAccess(this), v -> open(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)));
        note("If Android says Restricted setting, tap OK and come back here. Then tap the button below, open the ⋮ menu at "
                + "the top right, choose Allow restricted settings, and try again. The menu entry may appear only after "
                + "Android has shown that message once.");
        add(button("Open Car Probe app info", false, v -> open(appSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS))), dp(64));

        heading("Connect to the server");
        body("Updates and uploads need Wi-Fi with internet, and the server has to know this car. You connect it once.");
        liveConnection = status();
        if (shownWaiting != null) {
            showCode(shownWaiting.offer);
            add(button("Cancel", false, v -> { Connection.cancel(); render(); }), dp(64));
        } else {
            boolean first = !shownReady;
            add(button("I'm parked: connect with your phone", first, v -> whenFree(() -> whenParked(() -> Connection.byPhone(this)))), dp(64));
            add(button("I'm parked: use the passphrase", false, v -> whenFree(() -> whenParked(this::enterPassphrase))), dp(64));
            if (shownKey) {
                LinearLayout row = row();
                row.addView(button("Check the connection", false, v -> whenFree(() -> whenParked(() -> Connection.check(this)))), weighted());
                row.addView(button("Disconnect", false, v -> whenFree(() -> whenParked(() -> Connection.disconnect(this)))), weighted());
                add(row, dp(64));
            }
        }

        heading("Updates");
        body("Android asks you to confirm before anything is installed.");
        liveUpdate = status();
        add(needsConnection(button("Check for updates", false, v -> whenReady(() -> Updater.PROBE.check(this)))), dp(64));
        shownOffers = offers();
        offer(Updater.PROBE, "version");

        heading("Binnacle, the launcher");
        body("The dashboard for this unit. Installing it changes nothing else: it opens like any other app, and becomes the "
                + "home screen only if you turn that on in its Setup.");
        liveLauncher = status();
        Intent launcher = getPackageManager().getLaunchIntentForPackage(Updater.LAUNCHER.pkg);
        if (launcher != null) add(button("Open the launcher", false, v -> open(launcher)), dp(64));
        add(needsConnection(button(launcher == null ? "Look for the launcher" : "Look for a newer launcher", false,
                v -> whenReady(() -> Updater.LAUNCHER.check(this)))), dp(64));
        offer(Updater.LAUNCHER, "launcher");
    }

    /** The buttons that download and install what the server offers, if it does. */
    private void offer(Updater updater, String what) {
        Checks.Update offered = updater.offered;
        if (offered == null) return;
        String build = what + " " + offered.versionName;
        if (!getPackageManager().canRequestPackageInstalls()) {
            note("First allow Car Probe to install apps, then come back here.");
            add(button("Allow installing apps", false, v -> open(appSettings(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES))), dp(64));
        }
        if (updater.downloaded == null) {
            add(needsConnection(button("Download " + build, true, v -> whenReady(() -> updater.download(this)))), dp(68));
        } else {
            add(button("I'm parked: install " + build, true, v -> whenParked(() -> updater.install(this))), dp(68));
        }
    }

    /** The version name of an installed app, or null if it isn't installed. */
    private String version(String pkg) {
        try {
            return getPackageManager().getPackageInfo(pkg, 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return null;
        }
    }

    private void stepApps() {
        detectApps();
        body("Check that these are the right apps. Tap one to change it.");
        heading("Radio app");
        add(button(appLabel(Prefs.RADIO_APP), false, v -> chooseApp(Prefs.RADIO_APP, "Which app is the radio?")), dp(68));
        heading("Z-Link (Android Auto and CarPlay)");
        note("Not the Bluetooth Phone app: the app that shows Android Auto and CarPlay.");
        add(button(appLabel(Prefs.PHONE_APP), false, v -> chooseApp(Prefs.PHONE_APP, "Which app is Z-Link?")), dp(68));
        heading("Dynavin home screen");
        add(button(homeLabel(), false, v -> chooseHome()), dp(68));
    }

    private void stepScan() {
        body("This reads the unit's settings, hardware and installed apps. It can take a few minutes, and it changes nothing.");
        add(button("Run the scan", true, v -> startScan()), dp(72));
        liveScan = status();
        if (!scanning && !prefs.getBoolean(Prefs.SCAN_DONE, false)) startScan();

        heading("Cameras (optional)");
        body("Opens each camera that no other app is using, for " + Cameras.TEST_SECONDS + " seconds, and counts the pictures "
                + "that arrive. Nothing is shown or saved: the report keeps only whether pictures came, their size and how many "
                + "per second. Android asks for the camera permission when you start it. Stay on this screen until it says Done.");
        liveCamera = status();
        add(button("I'm parked: test the cameras", false, v -> whenParked(() -> {
            if (!Perms.camera(this)) requestPermissions(new String[] {Manifest.permission.CAMERA}, REQUEST_CAMERA);
            else Cameras.startOpenTest(this);
        })), dp(68));
    }

    private void startScan() {
        if (scanning) return;
        scanning = true;
        scanProgress = "Starting";
        new Thread(() -> {
            List<String> failed = Scan.run(getApplicationContext(), progress -> scanProgress = progress);
            Report.flush();
            prefs.edit().putBoolean(Prefs.SCAN_DONE, true).putString(Prefs.SCAN_PROBLEMS, String.join(", ", failed)).apply();
            RecorderService service = RecorderService.instance;
            if (service != null) service.reloadVendorReceivers();
            scanning = false;
        }, "scan").start();
    }

    private void stepRadio() {
        body("1. Tap Open the radio and make sure a station is playing.\n"
                + "2. Tap three different presets, waiting about 10 seconds on each.\n"
                + "3. Return here through the app list, or pull down the notification and tap Car Probe.");
        add(button("Open the radio", true, v -> { mark("radio watch started"); openApp(Prefs.RADIO_APP); }), dp(72));
        answer("radio_background", "Back here, is the radio still playing?", "Yes", "No");
        answer("radio_band", "What were you listening to?", "DAB+", "FM", "Both");
        heading("DAB+ song and picture");
        body("Wait for song text and a picture on the radio’s Now Playing screen. Come back here while it plays, "
                + "then check what Android shares. Repeat after the song or picture changes.");
        add(button("Check DAB+ text and picture", true, v -> checkRadio()), dp(72));
        answer("dab_match", "What matched the radio’s Now Playing screen?", "Both", "Song text", "Picture", "Neither");
        heading("Station names the unit stores");
        liveStation = status();
        note("Change the station a few more times, on DAB+ and FM if you can, and look here after each change.");
        answer("station_setting", "Does the name for what you hear follow each change?", "Yes", "Only on DAB+", "Only on FM", "No");
    }

    private void checkRadio() {
        RecorderService service = RecorderService.instance;
        if (service == null || Report.driving()) {
            Toast.makeText(this, "Start a regular recording first", Toast.LENGTH_SHORT).show();
            return;
        }
        String pkg = prefs.getString(Prefs.RADIO_APP, null);
        RadioSample sample = service.radioSample(pkg);
        Report.event("TEST", "DAB+ check " + pkg + " " + sample.summary.replace('\n', ' '));
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("What the radio shares with Android")
                .setMessage(sample.summary).setPositiveButton("Close", null);
        if (sample.picture != null) {
            ImageView image = new ImageView(this);
            image.setAdjustViewBounds(true);
            image.setMaxHeight(dp(160));
            image.setImageBitmap(sample.picture);
            dialog.setView(image);
        }
        dialog.show();
    }

    private void stepControl() {
        if (!browsed) {
            browsed = true;
            MediaBrowse.run(this, () -> Report.event("MEDIA", "station list scan finished"));
        }
        body("Leave the radio playing. Tap each test and listen, then say whether the station changed.");
        liveSession = status();
        control("session_next", "Next station (app command)");
        control("session_prev", "Previous station (app command)");
        control("key_next", "Next station (media key)");
        control("key_prev", "Previous station (media key)");
        control("direct", "Jump straight to another station");
    }

    private void control(String id, String label) {
        add(button(label, false, v -> {
            RecorderService service = RecorderService.instance;
            String result = service == null ? "Recording has not started"
                    : service.runTransport(id, prefs.getString(Prefs.RADIO_APP, null));
            Report.event("TEST", id + ": " + result);
            Toast.makeText(this, result, Toast.LENGTH_SHORT).show();
        }), dp(64));
        answer("control_" + id, "Did the station change?", "Yes", "No", "Not sent");
    }

    private void stepButtons() {
        body("Press Vol+, Vol−, the extra button and Home, one at a time. Come back here after any button that leaves this screen.");
        heading("Last button seen here");
        liveKey = status();
        answer("button_home", "What did the Home button open?", "New home app", "Dynavin home", "Something else");
        answer("button_extra", "Did the extra button open Z-Link?", "Yes", "No");
        heading("One button at a time");
        body("Tap a test, then press that button once within " + Buttons.WINDOW_MS / 1000 + " seconds. If it leaves this screen, come back "
                + "here to see what arrived. Skip a button your steering wheel doesn't have. Don't press answer or hang up here: they "
                + "could redial. Step 8 covers them.");
        buttonTest("swc_next", "Steering wheel: next");
        buttonTest("swc_prev", "Steering wheel: previous");
        buttonTest("swc_mode", "Steering wheel: mode");
        buttonTest("swc_voice", "Steering wheel: voice");
        buttonTest("extra_short", "Extra button: short press");
        buttonTest("extra_long", "Extra button: long press");
        buttonTest("home_short", "Home: short press");
        buttonTest("home_long", "Home: long press");
        heading("Microphone in the top bar");
        body("With only Bluetooth connected, tap the microphone at the top left of the Dynavin home screen, then come back here. "
                + "Repeat it while Z-Link shows Android Auto.");
        answer("mic_bluetooth", "With only Bluetooth, what did it open?", "Phone app", "Voice assistant", "Nothing", "Something else");
        answer("mic_zlink", "With Android Auto, what did it open?", "Assistant", "Phone app", "Nothing", "Something else");
        answer("top_bar_values", "Do the Dynavin top bar's signal bars and battery match the phone's?", "Yes", "No", "No phone connected");
    }

    /** Shows and records which presses reach an ordinary app. */
    private void buttonTest(String id, String label) {
        add(button("Test " + label, false, v -> {
            if (RecorderService.instance == null) {
                Toast.makeText(this, "Recording has not started", Toast.LENGTH_LONG).show();
                return;
            }
            Buttons.test(id);
            refreshLive();
        }), dp(64));
        liveButtons.put(id, status());
    }

    private void stepPhones() {
        body("Run these one at a time. Start with both phones' Bluetooth and Wi-Fi off, then turn on only the phones each test needs.");
        phoneTest("android", "Android phone only");
        phoneTest("iphone", "iPhone only");
        heading("Both phones");
        phoneMarks("both", "both phones");
        answer("phone_both_app", "What did Z-Link do?", "Picked one itself", "Showed a list", "Nothing");
        answer("phone_both_winner", "Which phone ended up connected?", "Android", "iPhone", "Neither");
        answer("phone_radio_return", "After a phone disconnected, did the radio come back by itself?", "Yes", "No");

        heading("Internet during Android Auto");
        body("This finds out whether the Dynavin itself has internet while Android Auto is connected. Car Probe asks the probe "
                + "server for a tiny page every 15 seconds for 5 minutes, also behind Z-Link.\n"
                + "1. Turn off both phones' Bluetooth, so Android Auto isn't connected. Give the Dynavin internet, for example with "
                + "the Pixel's hotspot.\n2. Tap Start the internet test and wait until \"Online before\" counts at least one check.\n"
                + "3. Turn on the Pixel's Bluetooth, let Android Auto connect, and leave it connected for a minute.\n"
                + "4. Turn the Pixel's Bluetooth and Wi-Fi off to end Android Auto, turn its hotspot on again, and come back here.");
        add(button("Start the internet test", true, v -> startInternetTest()), dp(68));
        liveInternet = status();
        note("If there is no internet while connected, try it once more with Bluetooth tethering instead of the hotspot on the Pixel.");
    }

    private void startInternetTest() {
        String problem = null;
        if (RecorderService.instance == null) problem = "Recording has not started. Try again in a moment";
        else if (Report.driving()) problem = "Finish the drive in step 12 first";
        else if (InternetTest.running()) problem = "The test is already running";
        else InternetTest.start(this);
        if (problem != null) Toast.makeText(this, problem, Toast.LENGTH_LONG).show();
        refreshLive();
    }

    private void phoneTest(String id, String title) {
        heading(title);
        phoneMarks(id, title);
        answer("phone_" + id + "_connect", "Did it connect by itself?", "Yes", "No");
        answer("phone_" + id + "_open", "Did Z-Link open by itself?", "Yes", "No");
    }

    private void phoneMarks(String id, String title) {
        LinearLayout row = row();
        row.addView(button("Start test", true, v -> snapshot(title + " started")), weighted());
        row.addView(button("Test finished", false, v -> snapshot(title + " finished")), weighted());
        add(row, dp(68));
    }

    private void stepCall() {
        body("This shows whether a new Bluetooth Phone app could take over calls, including the answer button on the steering wheel. "
                + "You need both phones: the Pixel takes the call, the iPhone makes it.");
        heading("Call over Bluetooth only");
        body("1. Turn off the iPhone's Bluetooth. Turn off the Pixel's Wi-Fi so Android Auto does not start, and wait until "
                + "the Dynavin shows the Pixel connected by Bluetooth.\n2. Tap Start test.\n3. Call the Pixel from the iPhone.\n"
                + "4. Let it ring for 10 seconds, then press the answer button on the steering wheel.\n"
                + "5. Talk for about 10 seconds, then end the call with the steering wheel.\n6. Come back here and tap Test finished.");
        phoneMarks("call_bt", "Bluetooth call");
        answer("call_ring_screen", "What appeared when it rang?", "Full call screen", "Small pop-up", "Nothing");
        answer("call_swc_answer", "Did the steering wheel button answer it?", "Yes", "No");
        answer("call_swc_hangup", "Did the steering wheel end it?", "Yes", "No");
        answer("call_audio", "Where did you hear the caller?", "Car speakers", "Phone");
        heading("Same call with Android Auto");
        note("Turn the Pixel's Wi-Fi back on, wait for Android Auto, and repeat the call. This is the comparison.");
        phoneMarks("call_aa", "Android Auto call");
        answer("call_aa_swc_answer", "Did the steering wheel button answer it?", "Yes", "No");

        heading("Which microphone calls use");
        body("The installer added a microphone because the car's own didn't work for voice control. This finds out which one "
                + "calls use and how they sound.\n1. Tap Start test, then call your mailbox from the car over Bluetooth, or someone "
                + "who can tell you what they hear.\n2. Say \"added\", then tap or scratch the added microphone for 3 seconds.\n"
                + "3. Say \"roof\", then tap the car's own microphone in the roof console for 3 seconds.\n4. Say a few sentences "
                + "normally, end the call, and listen to the message.\n5. Tap Test finished.");
        phoneMarks("call_mic", "Microphone call");
        answer("call_mic_heard", "Which tapping was loud in the message?", "Added mic", "Roof mic", "Both", "Neither");
        answer("call_mic_sound", "How did your voice sound?", "Clear", "Quiet or far", "Echo or noise", "Robotic");

        heading("Microphone levels (optional)");
        body("Records each microphone for 15 seconds: 5 quiet, 5 speaking, 5 tapping the added microphone. The report keeps "
                + "only numbers (how loud, how noisy, which pitches); no sound is saved. Needs the microphone permission, used "
                + "only while this test runs. Close the windows; run the engine if you can.");
        if (!Perms.microphone(this)) {
            add(button("Allow the microphone", false, v -> requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQUEST_PERMISSIONS)), dp(64));
        } else {
            liveMic = status();
            add(button("I'm parked: test the microphones", true, v -> whenParked(() -> {
                if (!Audio.testing()) Audio.startLevelTest(this);
            })), dp(68));
        }
    }

    private void stepAutoOpen() {
        body("This checks whether an app in the background may open Z-Link, which auto-open depends on.\n"
                + "1. Disconnect both phones (Bluetooth off), so nothing else opens Z-Link.\n2. Tap the button, then press Home.\n"
                + "3. 8 seconds after this screen is gone, Car Probe tries to open Z-Link. Stay on the home screen and watch.\n"
                + "If you come back to Car Probe before that, the attempt is cancelled and you can try again.");
        note("What this can't prove: Car Probe is an ordinary app here. Android 14 gives the default home app more freedom "
                + "to open apps, so a No doesn't rule out auto-open from a new launcher. A Yes means it works even without that.");
        add(button("Arm the test, then press Home", true, v -> {
            if (RecorderService.instance == null || prefs.getString(Prefs.PHONE_APP, null) == null) {
                Toast.makeText(this, "Pick Z-Link in step 2 first", Toast.LENGTH_LONG).show();
                return;
            }
            launchArmed = true;
            mark("background launch armed");
            Toast.makeText(this, "Armed. Press Home now", Toast.LENGTH_LONG).show();
        }), dp(72));
        answer("auto_open", "Did Z-Link open by itself?", "Yes", "No", "Cancelled");
    }

    private void stepFreshStart() {
        body("1. Leave the radio playing, tap Ignition goes off now, and turn the ignition off.\n"
                + "2. Wait until the screen has been off for 2 minutes.\n3. Start the car and touch nothing for 1 minute.\n"
                + "4. Come back here, tap Back on, and answer below.");
        note("Recording goes on by itself after the unit slept, if notification access is allowed in step 1. If a minute or more is "
                + "missing, the top right says so.");
        LinearLayout row = row();
        row.addView(button("Ignition goes off now", true, v -> snapshot("ignition off")), weighted());
        row.addView(button("Back on", false, v -> snapshot("ignition back on")), weighted());
        add(row, dp(68));
        note("Full restarts recorded so far: " + prefs.getInt(Prefs.BOOTS, 0) + ". Time since the unit last started: "
                + android.os.SystemClock.elapsedRealtime() / 60_000 + " min (if this is large after the test, the unit only slept).");
        answer("start_radio", "Was the radio playing by itself after starting?", "Yes", "No");
        answer("start_screen", "What was on screen first?", "Home screen", "Radio", "Phone app", "Other");
    }

    private void stepCluster() {
        body("This finds out what keeps the station, directions and caller showing on the display behind the steering wheel, "
                + "and whether the extra button still works with another home app. "
                + "For directions, connect the Android phone and start a Google Maps route in Android Auto first. "
                + "Old text can stay on that display, so each question asks about something new: change the station, "
                + "wait for the next direction, or call the Pixel from the iPhone, then look for about 30 seconds.");
        liveHome = status();

        heading("1. With the Dynavin home screen");
        note("Tap Choose home app and pick the Dynavin home screen if it is not the default, then press Home and come back here.");
        add(button("Choose home app", false, v -> openHomeSettings()), dp(64));
        clusterMark("dynavin", "Dynavin home");
        clusterQuestions("cluster_dynavin");

        heading("2. With your other home app");
        note("Tap Choose home app and pick your other home app, then press Home and come back here.");
        add(button("Choose home app", false, v -> openHomeSettings()), dp(64));
        clusterMark("other", "Other home");
        clusterQuestions("cluster_other");
        answer("cluster_other_when", "When did new information stop appearing?", "At once", "After a while", "After a restart", "It didn't stop");

        heading("3. Open the Dynavin home screen once");
        note("Keep your other home app as the default. Tap the button, wait 10 seconds, press Home to return to your other home app, "
                + "then come back here. Change the station and wait for a new direction.");
        add(button("Open the Dynavin home screen", true, v -> { mark("open vendor home once"); openVendorHome(); }), dp(68));
        answer("cluster_after_open", "Does the display show the new information now?", "Both, and it stays", "Both, then it stops",
                "Station only", "Directions only", "No");
        extraButton("cluster_after_open");

        heading("4. Finish");
        note("Tap Choose home app and pick the home app you want to keep using for now.");
        add(button("Choose home app", false, v -> openHomeSettings()), dp(64));
    }

    private void clusterQuestions(String prefix) {
        answer(prefix + "_radio", "Change the station. Does the display show the new one?", "Yes", "No", "Not tested");
        answer(prefix + "_nav", "Does it show the next new direction?", "Yes", "No", "Not tested");
        answer(prefix + "_caller", "Call the Pixel from the iPhone. Does it show the caller?", "Yes", "No", "Not tested");
        extraButton(prefix);
    }

    private void extraButton(String prefix) {
        buttonTest(prefix + "_extra_short", "Extra button: short press");
        answer(prefix + "_extra", "Did the short press open Z-Link?", "Yes", "No", "Not tested");
        buttonTest(prefix + "_extra_long", "Extra button: long press");
    }

    private void clusterMark(String id, String title) {
        add(button("Record the state now", true, v -> {
            record("info display: " + title, () -> Scan.homeState(getApplicationContext()) + Scan.connections(getApplicationContext()));
        }), dp(64));
    }

    private String homeText() {
        ResolveInfo current = getPackageManager().resolveActivity(homeIntent(), PackageManager.MATCH_DEFAULT_ONLY);
        String now = current == null || current.activityInfo == null ? "none" : current.activityInfo.packageName;
        if ("android".equals(now)) now = "not set (Android asks each time)";
        String vendor = prefs.getString(Prefs.HOME_APP, null);
        return "Default home app now: " + now + (vendor != null && vendor.equals(now) ? "  (Dynavin)" : "");
    }

    private void stepDrive() {
        body("Optional. This compares GPS speed with the numbers the unit makes available, to find out whether a new home screen "
                + "could show speed, consumption or other trip data.");
        note("It records where, when and how fast you drove, and how far. During the drive Car Probe records only numbers, "
                + "app names and its own notes: text from the unit, such as street names or messages, is left out.");

        heading("1. While parked: look at the unit's own apps");
        note("Open Vehicle and OBD and photograph any values they show. Don't change settings or clear faults.");
        answer("drive_vehicle_app", "What does Vehicle show?", "Speed or consumption", "Other values", "No values", "Not checked");
        answer("drive_obd_app", "What does OBD show?", "Asks for an adapter", "Values", "Something else", "Not checked");

        heading("2. While parked: start");
        if (!prefs.getBoolean(Prefs.SCAN_DONE, false)) {
            note("Run the scan in step 3 first. This version looks for vehicle data too, so it needs a new scan.");
        }
        permission("Location (choose Precise and While using the app)", Perms.location(this), v ->
                requestPermissions(new String[] {Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                        REQUEST_PERMISSIONS));
        note("If Allow does nothing: step 1, Open Car Probe app info, Permissions, Location.");
        if (Drive.hasGps(this) && !Drive.gpsOn(this)) {
            add(button("Location is off. Open its settings", false, v -> open(new Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))), dp(64));
        }
        answer("drive_screen", "What will stay on screen during the drive?", "Radio or home", "Vehicle", "Android Auto");
        add(button("Start recording the drive", true, v -> startDrive()), dp(72));
        liveDrive = status();
        body("Before you set off, open the app you chose above. Then leave the screen alone until you have parked. Drive for about "
                + "15 minutes, ideally with some stops and different speeds. Recording stops by itself after 2 hours.");

        heading("3. When parked again, before switching off");
        note("Photograph the trip figures behind the steering wheel (distance, average speed and average consumption), then tap the button.");
        add(button("I'm parked: finish the drive", true, v -> finishDrive()), dp(72));
        note("If the unit restarted on the way, tap it too. If Vehicle shows live values, a second drive with Vehicle on screen is "
                + "useful, because some units only send values while that app is open.");
    }

    private void startDrive() {
        RecorderService service = RecorderService.instance;
        String problem;
        if (service == null) problem = "Recording has not started. Try again in a moment";
        else if (scanning || !prefs.getBoolean(Prefs.SCAN_DONE, false)) problem = "Finish the scan in step 3 first";
        else if (exporting) problem = "Wait until the report is saved";
        else if (InternetTest.running()) problem = "Wait until the internet test in step 7 is over";
        else if (Report.driving() && !service.driveRunning()) problem = "Finish the earlier drive first, using the button below";
        else problem = service.startDrive(prefs.getString("answer_drive_screen", "not answered"));
        Toast.makeText(this, problem == null ? "Recording the drive" : problem, Toast.LENGTH_LONG).show();
        render();
    }

    private void finishDrive() {
        RecorderService service = RecorderService.instance;
        if (service != null && service.driveMoving()) {
            Toast.makeText(this, "Finish this when the car is parked", Toast.LENGTH_LONG).show();
            return;
        }
        if (!Report.driving()) {
            Toast.makeText(this, "No drive is being recorded", Toast.LENGTH_SHORT).show();
            return;
        }
        if (service != null) service.endDrive("parked");
        Report.event("DRIVE", "user is parked");
        prefs.edit().putBoolean(Prefs.DRIVE_OPEN, false).commit();
        Report.setDriving(false);
        Uploader.schedule(this);
        render();
    }

    private String driveText() {
        RecorderService service = RecorderService.instance;
        boolean running = service != null && service.driveRunning();
        if (Report.driving() && !running && Drive.status.isEmpty()) {
            return "The drive was interrupted, probably because the unit slept or restarted. When parked, tap I'm parked below. What was recorded is kept.";
        }
        if (Report.driving() && !running) return Drive.status + " When parked, tap I'm parked below.";
        return Drive.status.isEmpty() ? "No drive recorded since Car Probe started" : Drive.status;
    }

    private void stepSave() {
        body("Plug in a USB stick and tap Save. When the file picker opens, choose the USB stick. A copy also goes to the unit's Download folder.");
        CheckBox apks = new CheckBox(this);
        apks.setText("Also include the radio, Z-Link, home, phone and vehicle app files (up to 200 MB, helps if their controls need closer study)");
        apks.setTextColor(TEXT);
        apks.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        add(apks, ViewGroup.LayoutParams.WRAP_CONTENT);
        add(button("Save the report", true, v -> export(apks.isChecked())), dp(72));
        liveExport = status();
        add(button("Choose the USB stick again", false, v -> {
            File zip = lastExport();
            if (zip == null) Toast.makeText(this, "Tap Save the report first", Toast.LENGTH_LONG).show();
            else pickUsbTarget(zip);
        }), dp(64));
        add(button("Allow direct saving to USB", false, v -> open(appSettings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION))), dp(64));
        note("Use this if the file picker does not open or does not show the stick, then tap Save again. "
                + "Last resort: open the file manager, go to the Download folder and copy the binnacle-probe-report file to the stick.");
        add(button("Stop recording", false, v -> stopRecording()), dp(64));

        heading("Send to the server");
        body("The newest five saved reports also wait here until the probe server confirms it has them. Car Probe uses the "
                + "connection the unit has, such as your phone's hotspot, and never changes the Wi-Fi. You can leave this screen and drive "
                + "off: an interrupted upload continues where it stopped. During a drive recording nothing is uploaded.");
        CheckBox automatic = new CheckBox(this);
        automatic.setText("Upload reports up to " + Uploader.size(Uploader.ASK_ABOVE) + " by itself. Larger ones wait until you tap Upload now.");
        automatic.setTextColor(TEXT);
        automatic.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        automatic.setChecked(Uploader.automatic(this));
        automatic.setOnCheckedChangeListener((v, on) -> { Uploader.setAutomatic(getApplicationContext(), on); refreshLive(); });
        add(automatic, ViewGroup.LayoutParams.WRAP_CONTENT);
        CheckBox crashes = new CheckBox(this);
        crashes.setText("Send crash reports by itself. If Car Probe or the launcher crashes, its report says where in the code, with the version and the time.");
        crashes.setTextColor(TEXT);
        crashes.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        crashes.setChecked(Crashes.on(this));
        crashes.setOnCheckedChangeListener((v, on) -> { Crashes.set(getApplicationContext(), on); refreshLive(); });
        add(crashes, ViewGroup.LayoutParams.WRAP_CONTENT);
        liveUpload = status();
        if (!shownReady) add(button("Go to step 1 to connect", false, v -> goTo(0)), dp(64));
        add(needsConnection(button("Upload now", true, v -> whenReady(this::upload))), dp(68));
    }

    /** Ends recording, but first adds the media sessions to the report, which only the running recorder can see. */
    private void stopRecording() {
        RecorderService service = RecorderService.instance;
        if (service != null) Report.write("final-media-at-stop.txt", service.mediaSnapshot());
        Report.event("REC", "stopped by the user");
        prefs.edit().putBoolean(Prefs.RECORDING, false).apply();
        Interruption.forget(this);
        stopService(new Intent(this, RecorderService.class));
        render();
    }

    private String uploadText() {
        String problem = prefs.getString(Prefs.QUEUE_PROBLEM, null);
        return problem == null ? queueText() : problem + "\n\n" + queueText();
    }

    private String queueText() {
        if (!Connection.ready(this)) return Connection.text(this) + " Reports are kept here until the car is connected.";
        return Uploader.text(this);
    }

    private static String timeLeft(long seconds) {
        return "Valid for another " + seconds / 60 + ":" + String.format(java.util.Locale.ROOT, "%02d", seconds % 60) + " min";
    }

    /** The QR code, and beside it the same as text for a phone that can't scan it. */
    private void showCode(Pairing.Offer offer) {
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        QrView qr = new QrView(this, offer.link);
        qr.setContentDescription("QR code for " + offer.page);
        row.addView(qr, new LinearLayout.LayoutParams(dp(230), dp(230)));
        LinearLayout beside = new LinearLayout(this);
        beside.setOrientation(LinearLayout.VERTICAL);
        beside.setPadding(dp(20), 0, 0, 0);
        beside.addView(text("Scan this with your phone and approve Car Probe. Or open this page and enter the code:", 19, TEXT));
        beside.addView(text(offer.page, 19, AMBER));
        TextView code = text(offer.code, 34, TEXT);
        code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        beside.addView(code);
        liveCode = text("", 17, DIM);
        beside.addView(liveCode);
        row.addView(beside, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        add(row, ViewGroup.LayoutParams.WRAP_CONTENT);
        row.post(() -> row.requestRectangleOnScreen(new android.graphics.Rect(0, 0, row.getWidth(), row.getHeight())));
    }

    private void enterPassphrase() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setSingleLine(true);
        // Visible, because a typo on this screen is likelier than someone looking over your shoulder.
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setHint("Passphrase");
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Passphrase of the probe server")
                .setMessage("Type it exactly as you set it on the server, including spaces. Car Probe sends it once and doesn't keep it.")
                .setView(input)
                .setPositiveButton("Connect", (d, w) -> {
                    String passphrase = input.getText().toString();
                    if (passphrase.isEmpty()) return;
                    Connection.byPassphrase(this, passphrase);
                    render();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private Button needsConnection(Button button) {
        button.setEnabled(shownReady);
        button.setAlpha(shownReady ? 1f : 0.4f);
        return button;
    }

    /** Runs what needs the server once the car is connected. None of it needs a parked car, but a drive recording comes first. */
    private void whenReady(Runnable action) {
        if (!Connection.ready(this)) {
            Toast.makeText(this, "Connect in step 1 first", Toast.LENGTH_LONG).show();
            return;
        }
        if (Connection.busy()) {
            Toast.makeText(this, "Wait until the connection attempt finishes", Toast.LENGTH_LONG).show();
            return;
        }
        if (driveOpen()) return;
        action.run();
        render();
    }

    /** One request to the server at a time: a new connection ends the credential that an upload may be using. */
    private void whenFree(Runnable action) {
        if (Connection.busy() || Uploader.running() || Updater.PROBE.busy() || Updater.LAUNCHER.busy()) {
            Toast.makeText(this, "Wait until the upload, update or connection attempt finishes", Toast.LENGTH_LONG).show();
            return;
        }
        action.run();
    }

    private void upload() {
        long bytes = Uploader.waitingBytes(this);
        if (bytes <= Uploader.ASK_ABOVE) {
            Uploader.start(this);
            return;
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Upload " + bytes / (1024 * 1024) + " MB?")
                .setMessage("On a phone hotspot this uses mobile data.")
                .setPositiveButton("Upload", (d, w) -> Uploader.start(this))
                .setNegativeButton("Not now", null)
                .show();
    }

    private boolean driveOpen() {
        RecorderService service = RecorderService.instance;
        if (!Report.driving() && (service == null || !service.driveMoving())) return false;
        Toast.makeText(this, "Finish the drive in step 12 first", Toast.LENGTH_LONG).show();
        return true;
    }

    /** For what interrupts the app or needs both hands, such as installing and connecting. Never during a drive recording. */
    private void whenParked(Runnable action) {
        if (driveOpen()) return;
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle("Is the car parked?")
                .setPositiveButton("Yes, parked", (d, w) -> { action.run(); render(); })
                .setNegativeButton("No", null)
                .show();
    }

    private void export(boolean includeApks) {
        if (exporting) {
            Toast.makeText(this, "Already saving, please wait", Toast.LENGTH_SHORT).show();
            return;
        }
        if (scanning) {
            exportStatus = "The scan from step 3 is still running. Wait until it finishes, then tap Save again.";
            return;
        }
        if (Report.driving()) {
            exportStatus = "A drive is still open. When parked, go Back to Record a drive and tap I'm parked, then save.";
            return;
        }
        exporting = true;
        exportStatus = "Building the report…";
        new Thread(() -> {
            try {
                File zip = Exporter.build(getApplicationContext(), includeApks);
                prefs.edit().putString(Prefs.LAST_EXPORT, zip.getPath()).apply();
                Uploader.queue(getApplicationContext(), zip);
                List<String> saved = Exporter.saveEverywhere(getApplicationContext(), zip);
                exportStatus = "Report built (" + zip.length() / 1024 + " KB). "
                        + (saved.isEmpty() ? "" : "Copies saved to: " + String.join(", ", saved) + ". ")
                        + "Now choose the USB stick." + health();
                runOnUiThread(() -> pickUsbTarget(zip));
            } catch (Throwable t) {
                Report.error("export", t);
                exportStatus = "Saving failed: " + t + health();
            } finally {
                exporting = false;
            }
        }, "export").start();
    }

    private static String health() {
        String s = "";
        if (Report.writeFailures() > 0) s += "\nWarning: " + Report.writeFailures() + " report writes failed; the unit may be low on storage.";
        if (Report.droppedCount() > 0) s += "\nNote: " + Report.droppedCount() + " background events were left out because the timeline is full.";
        return s;
    }

    private File lastExport() {
        String path = prefs.getString(Prefs.LAST_EXPORT, null);
        File zip = path == null ? null : new File(path);
        return zip != null && zip.isFile() ? zip : null;
    }

    private void pickUsbTarget(File zip) {
        prefs.edit().putString(Prefs.SAVE_TARGET, zip.getPath()).apply();
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE, zip.getName());
        try {
            startActivityForResult(intent, REQUEST_SAVE);
        } catch (RuntimeException e) {
            Report.error("file picker", e);
            exportStatus += "\nThis unit's file picker did not open. Tap Allow direct saving to USB, then Save again, "
                    + "or copy the report from the Download folder with the file manager.";
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != REQUEST_SAVE) return;
        // The report the picker was opened for, even if another one was saved while it was open.
        String path = prefs.getString(Prefs.SAVE_TARGET, null);
        File zip = path == null || !new File(path).isFile() ? null : new File(path);
        if (result != RESULT_OK || data == null || data.getData() == null) {
            exportStatus = "No location chosen. Tap Choose the USB stick again to retry.";
            return;
        }
        if (zip == null) {
            exportStatus = "The report file is gone. Tap Save the report again.";
            return;
        }
        Uri target = data.getData();
        exportStatus = "Writing to the chosen location…";
        new Thread(() -> {
            try {
                Exporter.copyToUri(getApplicationContext(), zip, target);
                exportStatus = "Saved to the location you chose: " + zip.getName() + " (" + zip.length() / 1024 + " KB). Done.";
                Report.event("MARK", "report saved to picked location");
            } catch (Throwable t) {
                Report.error("save to picked location", t);
                exportStatus = "Could not write there: " + t.getMessage()
                        + "\nTap Choose the USB stick again, or use Allow direct saving to USB, or copy the file from the Download folder.";
            }
        }, "save").start();
    }

    // Actions

    private void mark(String what) {
        Report.event("MARK", what);
    }

    private void snapshot(String what) {
        record(what, () -> Scan.connections(getApplicationContext()) + "== Calls ==\n" + Scan.calls(getApplicationContext()));
    }

    private interface Capture {
        String run();
    }

    /** Captures the state right now, and only says so once it is written, so the user does not change things too early. */
    private void record(String what, Capture capture) {
        mark(what);
        Toast.makeText(this, "Recording: " + what + "…", Toast.LENGTH_SHORT).show();
        String header = "\n===== " + what + " at " + new java.util.Date() + " up=" + android.os.SystemClock.elapsedRealtime() / 1000 + "s =====\n";
        new Thread(() -> {
            String body;
            SNAPSHOT.lock();
            try {
                body = capture.run();
                Report.append("snapshots.txt", header + body);
            } catch (Throwable t) {
                Report.append("snapshots.txt", header + "capture failed: " + t + "\n");
            } finally {
                SNAPSHOT.unlock();
            }
            runOnUiThread(() -> Toast.makeText(this, "Recorded: " + what, Toast.LENGTH_SHORT).show());
        }, "snapshot").start();
    }

    private void detectApps() {
        Map<String, String> apps = launchableApps();
        for (Map.Entry<String, String> app : apps.entrySet()) {
            String haystack = (app.getKey() + " " + app.getValue()).toLowerCase();
            if (!prefs.contains(Prefs.RADIO_APP) && RADIO_APP.matcher(haystack).find()) prefs.edit().putString(Prefs.RADIO_APP, app.getKey()).apply();
            if (!prefs.contains(Prefs.PHONE_APP) && PHONE_APP.matcher(haystack).find()) prefs.edit().putString(Prefs.PHONE_APP, app.getKey()).apply();
        }
        if (!prefs.contains(Prefs.HOME_APP)) {
            String vendor = vendorHome();
            if (vendor != null) prefs.edit().putString(Prefs.HOME_APP, vendor).apply();
        }
    }

    private Map<String, String> launchableApps() {
        PackageManager pm = getPackageManager();
        List<ResolveInfo> found = pm.queryIntentActivities(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.MATCH_ALL);
        List<String[]> rows = new ArrayList<>();
        for (ResolveInfo r : found) rows.add(new String[] {String.valueOf(r.loadLabel(pm)), r.activityInfo.packageName});
        Collections.sort(rows, (a, b) -> a[0].compareToIgnoreCase(b[0]));
        Map<String, String> apps = new LinkedHashMap<>();
        for (String[] row : rows) apps.put(row[1], row[0]);
        return apps;
    }

    private static Intent homeIntent() {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
    }

    /** Home apps other than Android's own placeholders, with system apps first. */
    private List<ResolveInfo> homeApps() {
        List<ResolveInfo> found = new ArrayList<>();
        for (ResolveInfo r : getPackageManager().queryIntentActivities(homeIntent(), PackageManager.MATCH_ALL)) {
            String pkg = r.activityInfo.packageName;
            if (pkg.equals(getPackageName()) || pkg.equals("com.android.settings") || pkg.equals("android")) continue;
            found.add(r);
        }
        Collections.sort(found, (a, b) -> Boolean.compare(!isSystem(a), !isSystem(b)));
        return found;
    }

    private static boolean isSystem(ResolveInfo r) {
        return (r.activityInfo.applicationInfo.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0;
    }

    private String vendorHome() {
        for (ResolveInfo r : homeApps()) if (isSystem(r)) return r.activityInfo.packageName;
        return null;
    }

    private String homeLabel() {
        String pkg = prefs.getString(Prefs.HOME_APP, null);
        if (pkg == null) return "Not chosen. Tap to pick.";
        for (ResolveInfo r : homeApps()) {
            if (r.activityInfo.packageName.equals(pkg)) return r.loadLabel(getPackageManager()) + "  (" + pkg + ")";
        }
        return pkg;
    }

    private void chooseHome() {
        List<ResolveInfo> homes = homeApps();
        String[] labels = new String[homes.size()];
        for (int i = 0; i < labels.length; i++) {
            labels[i] = homes.get(i).loadLabel(getPackageManager()) + "  (" + homes.get(i).activityInfo.packageName + ")";
        }
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle("Which is the Dynavin home screen?")
                .setItems(labels, (d, which) -> {
                    String pkg = homes.get(which).activityInfo.packageName;
                    prefs.edit().putString(Prefs.HOME_APP, pkg).apply();
                    Answers.write(this, Prefs.HOME_APP, pkg);
                    render();
                }).show();
    }

    private void openVendorHome() {
        String pkg = prefs.getString(Prefs.HOME_APP, null);
        for (ResolveInfo r : homeApps()) {
            if (!r.activityInfo.packageName.equals(pkg)) continue;
            open(homeIntent().setComponent(new ComponentName(pkg, r.activityInfo.name)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            return;
        }
        Toast.makeText(this, "Pick the Dynavin home screen in step 2 first", Toast.LENGTH_LONG).show();
    }

    private void openHomeSettings() {
        try {
            startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
        } catch (RuntimeException e) {
            open(new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS));
        }
    }

    private String appLabel(String key) {
        String pkg = prefs.getString(key, null);
        if (pkg == null) return "Not chosen. Tap to pick.";
        String label = launchableApps().get(pkg);
        return (label == null ? pkg : label) + "  (" + pkg + ")";
    }

    private void chooseApp(String key, String title) {
        Map<String, String> apps = launchableApps();
        String[] packages = apps.keySet().toArray(new String[0]);
        String[] labels = apps.values().toArray(new String[0]);
        new AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert).setTitle(title).setItems(labels, (d, which) -> {
            prefs.edit().putString(key, packages[which]).apply();
            Answers.write(this, key, packages[which]);
            render();
        }).show();
    }

    private void openApp(String key) {
        String pkg = prefs.getString(key, null);
        Intent intent = pkg == null ? null : getPackageManager().getLaunchIntentForPackage(pkg);
        if (intent == null) {
            Toast.makeText(this, "Pick the app in step 2 first", Toast.LENGTH_LONG).show();
            return;
        }
        open(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void openNotificationAccess() {
        Intent detail = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                        new ComponentName(this, ProbeNotificationListener.class).flattenToString());
        try {
            startActivity(detail);
        } catch (RuntimeException e) {
            open(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
        }
    }

    private Intent appSettings(String action) {
        return new Intent(action, Uri.parse("package:" + getPackageName()));
    }

    void open(Intent intent) {
        try {
            startActivity(intent);
        } catch (RuntimeException e) {
            // Missing screens and vendor-locked screens (SecurityException) both end up here.
            Report.error("open " + intent.getAction() + " " + intent.getComponent(), e);
            Toast.makeText(this, "This screen is not available on this unit", Toast.LENGTH_LONG).show();
        }
    }

    // View helpers

    private void answer(String key, String question, String... options) {
        TextView label = text(question, 19, TEXT);
        label.setPadding(0, dp(10), 0, dp(6));
        content.addView(label);
        String current = prefs.getString("answer_" + key, null);
        String earlier = current == null ? null : Answers.earlier(this, key);
        if (earlier != null) note(earlier);
        LinearLayout row = row();
        for (String option : options) {
            row.addView(button(option, option.equals(current), v -> {
                prefs.edit().putString("answer_" + key, option).apply();
                Answers.write(this, key, option);
                Report.event("ANSWER", key + " = " + option);
                render();
            }), weighted());
        }
        add(row, dp(64));
    }

    private void permission(String label, boolean granted, View.OnClickListener grant) {
        LinearLayout row = row();
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(text(label, 19, TEXT), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (granted) {
            TextView ok = text("Allowed", 19, GOOD);
            ok.setPadding(dp(16), 0, dp(16), 0);
            row.addView(ok);
        } else {
            row.addView(button("Allow", true, grant), new LinearLayout.LayoutParams(dp(150), dp(60)));
        }
        add(row, dp(68));
    }

    private void body(String value) {
        TextView view = text(value, 20, TEXT);
        view.setLineSpacing(dp(4), 1);
        add(view, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void note(String value) {
        add(text(value, 17, DIM), ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private void heading(String value) {
        TextView view = text(value, 22, AMBER);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setPadding(0, dp(12), 0, 0);
        add(view, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    private TextView status() {
        TextView view = text("", 20, AMBER);
        view.setBackground(rounded(PANEL));
        view.setPadding(dp(16), dp(14), dp(16), dp(14));
        add(view, ViewGroup.LayoutParams.WRAP_CONTENT);
        return view;
    }

    private void add(View view, int height) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
        params.bottomMargin = dp(10);
        content.addView(view, params);
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout.LayoutParams weighted() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1);
        params.setMarginEnd(dp(10));
        return params;
    }

    private TextView text(String value, int sp, int color) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        return view;
    }

    private Button button(String label, boolean primary, View.OnClickListener listener) {
        Button view = new Button(this);
        view.setText(label);
        view.setAllCaps(false);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        view.setTextColor(primary ? ON_AMBER : TEXT);
        view.setTypeface(Typeface.DEFAULT_BOLD);
        view.setBackground(rounded(primary ? AMBER : RAISED));
        view.setStateListAnimator(null);
        view.setOnClickListener(listener);
        return view;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dp(10));
        return drawable;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
