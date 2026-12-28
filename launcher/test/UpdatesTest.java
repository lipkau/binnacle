package net.lipkau.binnacle.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Application;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.database.Cursor;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.DeviceKey;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowDialog;
import org.robolectric.shadows.ShadowNetworkCapabilities;
import org.robolectric.shadows.ShadowToast;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.net.URLStreamHandler;
import java.nio.charset.StandardCharsets;
import java.security.cert.Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.HttpsURLConnection;

/** The way to Android's Wi-Fi screen, and updates from the first check to Android's installer. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = BinnacleApp.class, qualifiers = "w853dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class UpdatesTest {
    private static final byte[] APK = "the new version".getBytes(StandardCharsets.UTF_8);
    private static final String OURS = "aa";
    private Application app;
    private Updates updates;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        updates = BinnacleApp.of(app).updates;
        FakeServer.start();
        network(NetworkCapabilities.TRANSPORT_WIFI, true, true);
        carProbe("right-key");
        shadowOf(app.getPackageManager()).getInternalMutablePackageInfo(app.getPackageName()).signingInfo = signedWith(OURS);
        shadowOf(app.getPackageManager()).setCanRequestPackageInstalls(true);
    }

    @Test
    public void opensTheWifiPanelOrTheSettingsScreen() throws Exception {
        shadowOf(app).checkActivities(true);
        Activity home = home().get();
        home.findViewById(R.id.wifi).performClick();
        assertEquals(app.getString(R.string.no_settings), ShadowToast.getTextOfLatestToast());

        settingsScreen(Settings.ACTION_WIFI_SETTINGS);
        home.findViewById(R.id.wifi).performClick();
        assertEquals(Settings.ACTION_WIFI_SETTINGS, shadowOf(app).getNextStartedActivity().getAction());

        settingsScreen(Settings.Panel.ACTION_WIFI);
        home.findViewById(R.id.wifi).performClick();
        assertEquals(Settings.Panel.ACTION_WIFI, shadowOf(app).getNextStartedActivity().getAction());
    }

    @Test
    public void asksByItselfOnlyOnFreeWifi() throws Exception {
        network(NetworkCapabilities.TRANSPORT_CELLULAR, true, true);
        home();
        network(NetworkCapabilities.TRANSPORT_WIFI, true, false);
        tick();
        network(NetworkCapabilities.TRANSPORT_WIFI, false, true);
        tick();
        shadowOf(app.getSystemService(ConnectivityManager.class)).setActiveNetworkInfo(null);
        tick();
        assertEquals(Collections.emptyList(), FakeServer.requests);

        network(NetworkCapabilities.TRANSPORT_WIFI, true, true);
        tick();
        assertEquals(Collections.singletonList("/v1/launcher/update"), FakeServer.requests);
        tick();
        assertEquals("once an hour", 1, FakeServer.requests.size());
        SystemClock.sleep(Duration.ofHours(1).toMillis());
        tick();
        assertEquals(2, FakeServer.requests.size());
    }

    @Test
    public void downloadsAndInstallsOnlyAfterATapAndOnlyOnTheScreen() throws Exception {
        FakeServer.release = release(APK, app.getPackageName());
        downloaded(app.getPackageName(), OURS);
        ActivityController<HomeActivity> home = home();
        assertEquals(View.VISIBLE, home.get().findViewById(R.id.update).getVisibility());
        LauncherTest.screenshot(home.get(), "update");
        // The first start has the most buttons beside the clock: this, "Finish setup" and "Wi-Fi", which comes last.
        TextView wifi = home.get().findViewById(R.id.wifi);
        assertTrue("Wi-Fi fits", wifi.getWidth() >= wifi.getPaint().measureText(wifi.getText().toString()) + wifi.getPaddingStart() + wifi.getPaddingEnd());
        assertEquals("found, but not downloaded", Collections.singletonList("/v1/launcher/update"), FakeServer.requests);

        home.get().findViewById(R.id.update).performClick();
        AlertDialog question = (AlertDialog) ShadowDialog.getLatestDialog();
        assertEquals("What's new", shadowOf(question).getMessage().toString());
        idle();
        assertEquals(1, FakeServer.requests.size());
        question.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        assertEquals("/v1/launcher/apk/9", FakeServer.requests.get(1));
        assertEquals("handed to Android", 1, app.getPackageManager().getPackageInstaller().getMySessions().size());
        assertFalse(new File(app.getCacheDir(), "update.apk").exists());

        PackageInstaller.SessionInfo session = app.getPackageManager().getPackageInstaller().getMySessions().get(0);
        Intent confirm = new Intent("confirm");
        Intent answer = new Intent(app, InstallReceiver.class)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, session.getSessionId())
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_PENDING_USER_ACTION)
                .putExtra(Intent.EXTRA_INTENT, confirm);
        while (shadowOf(app).getNextStartedActivity() != null) { }
        new InstallReceiver().onReceive(app, answer);
        assertEquals("confirm", shadowOf(app).getNextStartedActivity().getAction());

        home.pause().stop();
        new InstallReceiver().onReceive(app, answer);
        assertNull("nothing pops up over another app", shadowOf(app).getNextStartedActivity());
        assertEquals(app.getString(R.string.update_left), updates.status);
    }

    @Test
    public void refusesAnUpdateFromAnotherKeyOrForAnotherApp() throws Exception {
        FakeServer.release = release(APK, "net.lipkau.binnacle.probe");
        Activity home = home().get();
        assertNull("Car Probe's build is no update for Binnacle", updates.offered);

        FakeServer.release = release(APK, app.getPackageName());
        downloaded(app.getPackageName(), "bb");
        updates.check();
        idle();
        home.findViewById(R.id.update).performClick();
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        assertTrue(updates.status, updates.status.contains("signed with a different key"));
        assertEquals(0, app.getPackageManager().getPackageInstaller().getMySessions().size());
    }

    @Test
    public void asksForTheRightToInstallFirst() throws Exception {
        FakeServer.release = release(APK, app.getPackageName());
        shadowOf(app.getPackageManager()).setCanRequestPackageInstalls(false);
        home().get().findViewById(R.id.update).performClick();
        ((AlertDialog) ShadowDialog.getLatestDialog()).getButton(AlertDialog.BUTTON_POSITIVE).performClick();
        idle();
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, shadowOf(app).getNextStartedActivity().getAction());
        assertEquals("nothing downloaded", 1, FakeServer.requests.size());
    }

    @Test
    public void takesTheKeyFromCarProbeAndFollowsItsChanges() throws Exception {
        carProbe(null);
        Activity setup = Robolectric.buildActivity(SetupActivity.class).setup().get();
        checkNow(setup);
        assertEquals(app.getString(R.string.update_no_key), updates.status);
        assertEquals("no request without a key", 0, FakeServer.requests.size());

        carProbe("right-key");
        checkNow(setup);
        assertEquals(app.getString(R.string.update_none), updates.status);
        // From now on without Car Probe.
        carProbe(null);
        checkNow(setup);
        assertEquals(app.getString(R.string.update_none), updates.status);

        FakeServer.acceptedKey = "new-key";
        carProbe("right-key");
        FakeServer.requests.clear();
        checkNow(setup);
        assertEquals(app.getString(R.string.update_key_refused), updates.status);
        assertEquals("a refused key counts towards the server's limit", 1, FakeServer.requests.size());
        carProbe("new-key");
        checkNow(setup);
        assertEquals(app.getString(R.string.update_none), updates.status);
    }

    @Test
    public void staysQuietWithoutTheServer() throws Exception {
        FakeServer.offline = true;
        Activity home = home().get();
        assertEquals(View.GONE, home.findViewById(R.id.update).getVisibility());
        assertNull(ShadowToast.getLatestToast());
        assertEquals(app.getString(R.string.update_offline), updates.status);
    }

    private ActivityController<HomeActivity> home() throws Exception {
        ActivityController<HomeActivity> home = Robolectric.buildActivity(HomeActivity.class).setup();
        idle();
        return home;
    }

    private void tick() throws Exception {
        app.sendBroadcast(new Intent(Intent.ACTION_TIME_TICK));
        idle();
    }

    /** Taps the last row of Setup. */
    private void checkNow(Activity setup) throws Exception {
        ViewGroup rows = setup.findViewById(R.id.rows);
        View row = rows.getChildAt(rows.getChildCount() - 1);
        assertEquals(app.getString(R.string.setup_updates), ((TextView) row.findViewById(R.id.name)).getText().toString());
        row.performClick();
        idle();
    }

    /** Runs what the main thread has to do, then the network's work, then what that posted. */
    private static void idle() throws Exception {
        shadowOf(Looper.getMainLooper()).idle();
        AppsActivity.LOADER.submit(() -> { }).get();
        Updates.WORKER.submit(() -> { }).get();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void network(int transport, boolean internet, boolean unmetered) {
        ConnectivityManager networks = app.getSystemService(ConnectivityManager.class);
        NetworkCapabilities n = ShadowNetworkCapabilities.newInstance();
        shadowOf(n).addTransportType(transport);
        if (internet) shadowOf(n).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        if (unmetered) shadowOf(n).addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        else shadowOf(n).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
        shadowOf(networks).setNetworkCapabilities(networks.getActiveNetwork(), n);
    }

    private void settingsScreen(String action) {
        ComponentName screen = new ComponentName("com.android.settings", action);
        shadowOf(app.getPackageManager()).addActivityIfNotPresent(screen);
        IntentFilter filter = new IntentFilter(action);
        filter.addCategory(Intent.CATEGORY_DEFAULT);
        shadowOf(app.getPackageManager()).addIntentFilterForActivity(screen, filter);
    }

    /** What Android reads from the downloaded file. */
    private void downloaded(String pkg, String signer) {
        PackageInfo info = new PackageInfo();
        info.packageName = pkg;
        info.setLongVersionCode(9);
        info.signingInfo = signedWith(signer);
        shadowOf(app.getPackageManager()).setPackageArchiveInfo(new File(app.getCacheDir(), "update.apk").getPath(), info);
    }

    private static SigningInfo signedWith(String signer) {
        SigningInfo info = Shadow.newInstanceOf(SigningInfo.class);
        shadowOf(info).setSignatures(new Signature[] {new Signature(signer)});
        return info;
    }

    private static String release(byte[] apk, String pkg) {
        return "{\"package\":\"" + pkg + "\",\"versionCode\":9,\"versionName\":\"0.9\",\"sha256\":\"" + Checks.sha256(apk)
                + "\",\"size\":" + apk.length + ",\"certSha256\":\"" + Checks.sha256(new Signature(OURS).toByteArray()) + "\",\"notes\":\"What's new\"}";
    }

    private static void carProbe(String key) {
        CarProbe.key = key;
        Robolectric.setupContentProvider(CarProbe.class, DeviceKey.PROVIDER.getAuthority());
    }

    /** Car Probe's DeviceKeyProvider, which has its own test there. */
    public static final class CarProbe extends ContentProvider {
        static String key;

        @Override public Bundle call(String method, String arg, Bundle extras) {
            Bundle answer = new Bundle();
            answer.putString(method, key);
            return answer;
        }

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String where, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
    }

    /** Answers every HTTPS request of this JVM like the probe server, without a network. */
    private static final class FakeServer extends URLStreamHandler {
        static final List<String> requests = Collections.synchronizedList(new ArrayList<>());
        static volatile String acceptedKey;
        /** The answer to an update check, or null if there is no release. */
        static volatile String release;
        static volatile boolean offline;
        private static boolean installed;

        static void start() {
            requests.clear();
            acceptedKey = "right-key";
            release = null;
            offline = false;
            // Java allows one factory per JVM.
            if (!installed) URL.setURLStreamHandlerFactory(protocol -> protocol.equals("https") ? new FakeServer() : null);
            installed = true;
        }

        @Override
        protected URLConnection openConnection(URL url) {
            return new HttpsURLConnection(url) {
                @Override public int getResponseCode() throws IOException {
                    if (offline) throw new IOException("offline");
                    requests.add(url.getPath());
                    if (!("Bearer " + acceptedKey).equals(getRequestProperty("Authorization"))) return 401;
                    return release == null ? 404 : 200;
                }

                @Override public InputStream getInputStream() {
                    return new ByteArrayInputStream(url.getPath().contains("/apk/") ? APK : release.getBytes(StandardCharsets.UTF_8));
                }

                @Override public InputStream getErrorStream() { return null; }
                @Override public void connect() { }
                @Override public void disconnect() { }
                @Override public boolean usingProxy() { return false; }
                @Override public String getCipherSuite() { return ""; }
                @Override public Certificate[] getLocalCertificates() { return null; }
                @Override public Certificate[] getServerCertificates() { return null; }
            };
        }
    }
}
