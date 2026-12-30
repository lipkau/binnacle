package net.lipkau.binnacle.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.Activity;
import android.app.Application;
import android.app.NotificationManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Looper;
import android.provider.Settings;
import android.text.Layout;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.GridView;
import android.widget.TextView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;

/** What the dashboard shows and does on a simulated Android 14, on the smallest screen the unit might report. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = BinnacleApp.class, qualifiers = "w853dp-h480dp-land-hdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class LauncherTest {
    private static final long SKIP = PlaybackState.ACTION_SKIP_TO_NEXT | PlaybackState.ACTION_SKIP_TO_PREVIOUS;
    private static final long PAUSE = PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE;
    private static final String PIXEL = "AA:BB:CC:00:00:01";
    private static final String IPHONE = "AA:BB:CC:00:00:02";
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        install("com.vendor.radio", "Radio");
        install("com.vendor.btphone", "Phone");
        install("com.vendor.air", "Air");
        // As on the unit: two apps with the same name.
        install("com.zjinnova.zlink", "ZLINK5");
        install("com.zjinnova.zlink2", "ZLINK5");
    }

    @Test
    public void startsWithoutAnyPermission() throws Exception {
        Activity home = home();
        assertEquals(View.VISIBLE, home.findViewById(R.id.finish_setup).getVisibility());
        assertEquals("Radio", text(home, R.id.title));
        gone(home, R.id.previous, R.id.next, R.id.play_pause, R.id.phones, R.id.favourites);
        assertFalse(dial(home).contains("km/h"));
        screenshot(home, "first-start");
        home.findViewById(R.id.finish_setup).performClick();
        assertEquals(SetupActivity.class.getName(), shadowOf(app).getNextStartedActivity().getComponent().getClassName());
    }

    @Test
    public void radioShowsTheStationAndHasNoPause() throws Exception {
        allow();
        MediaController radio = session("com.vendor.radio", PlaybackState.STATE_PLAYING, SKIP | PAUSE, "Radio Swiss Jazz", "Dave Brubeck: Take Five");
        Activity home = home();
        assertEquals("Radio Swiss Jazz", text(home, R.id.title));
        gone(home, R.id.finish_setup, R.id.play_pause, R.id.favourites);
        assertEquals(View.VISIBLE, home.findViewById(R.id.next).getVisibility());

        shadowOf(radio).setMetadata(metadata("SRF 3", null));
        shadowOf(radio).executeOnMetadataChanged(metadata("SRF 3", null));
        idle();
        assertEquals("SRF 3", text(home, R.id.title));
    }

    @Test
    public void showsTheStationThatTheUnitPlaysAndFollowsTheBand() throws Exception {
        allow();
        phone(PIXEL, "Pixel 10", 4, 3);
        phone(IPHONE, "iPhone", 2, 5);
        // On the unit the radio has a session that says nothing.
        session("com.vendor.radio", PlaybackState.STATE_NONE, 0, null, null);
        set(UnitSettings.FM_FAVOURITES, fm(0, "Coast FM") + fm(105, "Radio Alto") + fm(184, "") + fm(203, "Lake 3"));
        set(UnitSettings.DAB_FAVOURITES, dab("Harbour", "Harbour Radio") + dab("Jazz One", "Jazz One Digital"));
        plays("FM", "Radio Alto");
        Activity home = home();
        assertEquals("FM radio", text(home, R.id.source));
        assertEquals("Radio Alto", text(home, R.id.title));
        gone(home, R.id.subtitle);
        assertEquals(Arrays.asList("Coast FM", "Radio Alto", "105.9 MHz", "Lake 3"), favourites(home));
        assertEquals("Radio Alto", lit(home));
        set(UnitSettings.SPEED, "72");
        screenshot(home, "radio");

        plays("FM", "105.9MHZ");
        assertEquals("105.9 MHz", text(home, R.id.title));
        assertEquals("105.9 MHz", lit(home));
        // Tuned to nothing.
        plays("FM", "87.4MHZ");
        assertEquals("FM radio", text(home, R.id.title));
        gone(home, R.id.source, R.id.subtitle);
        assertNull(lit(home));

        plays("Dab", "Jazz One");
        assertEquals("DAB radio", text(home, R.id.source));
        assertEquals("Jazz One", text(home, R.id.title));
        assertEquals(Arrays.asList("Harbour", "Jazz One"), favourites(home));
        assertEquals("Jazz One", lit(home));
        set(UnitSettings.DAB_FAVOURITES, dab("Harbour", "Harbour Radio") + dab("Jazz One", "") + dab("New", ""));
        assertEquals(Arrays.asList("Harbour", "Jazz One", "New"), favourites(home));
        // Two with the name that plays: it isn't known which one it is.
        set(UnitSettings.DAB_FAVOURITES, dab("Jazz One", "") + dab("Jazz One", ""));
        assertNull(lit(home));

        plays("AM", "810KHZ");
        assertEquals("AM radio", text(home, R.id.source));
        assertEquals("810 kHz", text(home, R.id.title));
        gone(home, R.id.favourites);
    }

    @Test
    public void takesTheBandAndTheStationFromOneSource() throws Exception {
        allow();
        session("com.vendor.radio", PlaybackState.STATE_PLAYING, SKIP, "Radio Alto", "Evening show");
        plays("FM", "Radio Alto");
        Activity home = home();
        assertEquals("Evening show", text(home, R.id.subtitle));
        // The session is still at the station before.
        plays("Dab", "Harbour");
        assertEquals("DAB radio", text(home, R.id.source));
        assertEquals("Harbour", text(home, R.id.title));
        gone(home, R.id.subtitle);
        plays("Dab", "");
        assertEquals("DAB radio", text(home, R.id.title));
        gone(home, R.id.source, R.id.subtitle);
    }

    @Test
    public void showsAStationFromBeforeTheSleepOnlyWhileTheRadioRuns() throws Exception {
        allow();
        set(UnitSettings.FM_FAVOURITES, fm(105, "Radio Alto"));
        plays("FM", "Radio Alto");
        Activity home = home();
        assertEquals("Radio Alto", text(home, R.id.title));
        app.sendBroadcast(new Intent(Intent.ACTION_SCREEN_OFF));
        idle();
        assertEquals("Radio", text(home, R.id.title));
        gone(home, R.id.source, R.id.favourites);
        // A saved station says nothing about what plays.
        set(UnitSettings.FM_FAVOURITES, fm(105, "Radio Alto") + fm(184, ""));
        gone(home, R.id.source, R.id.favourites);

        // The radio runs, but that alone doesn't say that it plays this station.
        MediaController radio = session("com.vendor.radio", PlaybackState.STATE_NONE, 0, null, null);
        assertEquals("Radio", text(home, R.id.title));
        set(UnitSettings.RADIO_BAND, "1");
        set(UnitSettings.RADIO_STATION, "Radio Alto");
        assertEquals("FM radio", text(home, R.id.source));
        assertEquals("Radio Alto", lit(home));
        set(UnitSettings.RADIO_STATION, "105.9MHZ");
        assertEquals("Radio", text(home, R.id.title));
        set(UnitSettings.RADIO_STATION, "Radio Alto");
        set(UnitSettings.RADIO_BAND, "4");
        assertEquals("Radio", text(home, R.id.title));
        set(UnitSettings.RADIO_BAND, "1");
        assertEquals("Radio Alto", text(home, R.id.title));

        // What the session says is newer than all of these.
        shadowOf(radio).setMetadata(metadata("Harbour", null));
        shadowOf(radio).executeOnMetadataChanged(metadata("Harbour", null));
        idle();
        assertEquals("Radio", text(home, R.id.source));
        assertEquals("Harbour", text(home, R.id.title));
        gone(home, R.id.favourites);
        shadowOf(radio).setMetadata(metadata("Radio Alto", null));
        shadowOf(radio).executeOnMetadataChanged(metadata("Radio Alto", null));
        idle();
        assertEquals("FM radio", text(home, R.id.source));
        assertEquals("Radio Alto", lit(home));
    }

    @Test
    public void doesNotTakeAStationForTheOneWithItsNameOnTheOtherBand() throws Exception {
        allow();
        set(UnitSettings.FM_FAVOURITES, fm(105, "Radio Alto"));
        set(UnitSettings.DAB_FAVOURITES, dab("Radio Alto", ""));
        plays("FM", "Radio Alto");
        Activity home = home();
        app.sendBroadcast(new Intent(Intent.ACTION_SCREEN_OFF));
        set(UnitSettings.RADIO_BAND, "4");
        set(UnitSettings.DAB_STATION, "Radio Alto");
        session("com.vendor.radio", PlaybackState.STATE_PLAYING, 0, "Radio Alto", null);
        assertEquals("Radio", text(home, R.id.source));
        assertEquals("Radio Alto", text(home, R.id.title));
        gone(home, R.id.favourites);
        plays("Dab", "Radio Alto");
        assertEquals("DAB radio", text(home, R.id.source));
        assertEquals("Radio Alto", lit(home));
    }

    @Test
    public void readsTheBandThatTheRadioSelected() {
        assertEquals(Tuner.Band.FM, Tuner.selected("1"));
        assertEquals(Tuner.Band.AM, Tuner.selected("2"));
        assertEquals(Tuner.Band.AM, Tuner.selected("3"));
        assertEquals(Tuner.Band.DAB, Tuner.selected("4"));
        for (String other : new String[] {null, "", "0", "5"}) assertNull(other, Tuner.selected(other));
    }

    @Test
    public void fitsTheFavouritesIntoTheirRowWithALargeFont() throws Exception {
        for (float scale : new float[] {1.3f, 2f}) {
            RuntimeEnvironment.setFontScale(scale);
            StringBuilder saved = new StringBuilder();
            for (int i = 0; i < 10; i++) saved.append(fm(i, "Station " + i));
            set(UnitSettings.FM_FAVOURITES, saved.toString());
            plays("FM", "Station 9");
            Activity home = home();
            assertTrue(layout(home).getHeight() <= home.findViewById(R.id.favourites).getHeight());
            assertTrue(visible(home), visible(home).endsWith("Station~9"));
            plays("FM", "Station 4");
            assertTrue(layout(home).getHeight() <= home.findViewById(R.id.favourites).getHeight());
            assertTrue(visible(home), Arrays.asList(visible(home).split(" +")).contains("Station~4"));
        }
    }

    @Test
    public void keepsTheStationPlayingVisibleInALongList() throws Exception {
        allow();
        session("com.vendor.radio", PlaybackState.STATE_PLAYING, SKIP, null, null);
        StringBuilder saved = new StringBuilder();
        for (int i = 0; i < 30; i++) saved.append(fm(i, "Station " + i));
        set(UnitSettings.FM_FAVOURITES, saved.toString());
        Activity home = home();
        for (int i = 0; i < 30; i++) {
            plays("FM", "Station " + i);
            assertEquals("Station " + i, lit(home));
            assertTrue(visible(home), Arrays.asList(visible(home).split(" +")).contains("Station~" + i));
        }
        assertEquals(View.VISIBLE, home.findViewById(R.id.next).getVisibility());
        // Nothing to follow: from the start.
        plays("FM", "Elsewhere");
        assertTrue(visible(home), visible(home).startsWith("Station~0 "));
    }

    @Test
    public void showsNoStationWhileSomethingElsePlays() throws Exception {
        allow();
        session("com.vendor.radio", PlaybackState.STATE_NONE, 0, null, null);
        set(UnitSettings.FM_FAVOURITES, fm(105, "Radio Alto"));
        plays("Tel", "A caller");
        Activity home = home();
        assertEquals("Radio", text(home, R.id.title));
        assertEquals("Tap to open the radio", text(home, R.id.subtitle));
        gone(home, R.id.source, R.id.favourites);

        // The home screen that writes this setting may not be running, so an app that plays counts more.
        plays("FM", "Radio Alto");
        assertEquals("Radio Alto", text(home, R.id.title));
        install("com.vendor.music", "Music");
        MediaController music = session("com.vendor.music", PlaybackState.STATE_PLAYING, SKIP | PAUSE, "Take Five", "Dave Brubeck");
        assertEquals("Take Five", text(home, R.id.title));
        gone(home, R.id.favourites);
        PlaybackState paused = new PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0, 1).setActions(PAUSE).build();
        shadowOf(music).setPlaybackState(paused);
        shadowOf(music).executeOnPlaybackStateChanged(paused);
        idle();
        assertEquals("Radio Alto", text(home, R.id.title));
        gone(home, R.id.play_pause);
        plays("Usb", "Take Five");
        assertEquals("Music", text(home, R.id.source));
    }

    @Test
    public void leavesOutWhatItCannotRead() {
        for (String unknown : new String[] {null, "", "Type: null\n", "Title: Radio Alto", "FM"}) assertNull(unknown, Tuner.parse(unknown));
        assertNull(Tuner.parse("Type: Hologram\nTitle: Radio Alto\n").band);
        for (String none : new String[] {"", "Radio", "NULL", "87.4MHZ", "108.1MHZ"}) {
            Tuner tuner = Tuner.parse("Type: FM\nTitle: " + none + "\nPS: null\n");
            assertEquals(Tuner.Band.FM, tuner.band);
            assertNull(none, tuner.station);
        }
        assertNull(Tuner.parse("Type: Dab").station);
        // The unit adds up decimal fractions.
        assertEquals("87.8 MHz", Tuner.parse("Type: FM\nTitle: 87.80000000000001MHZ").station);

        String good = fm(105, "Radio Alto");
        assertEquals(Arrays.asList("Radio Alto"), Tuner.favourites(Tuner.Band.FM, good));
        // An empty place in the list.
        assertEquals(Arrays.asList("Radio Alto"), Tuner.favourites(Tuner.Band.FM, fm(-1, "") + good));
        String[] unreadable = {null, "", "Radio Alto", good + "0000", good.substring(0, good.length() - 1), good + "FFFFFFFF", good + "7FFFFFFF",
                good + item(item("1")), good + dab("Harbour", ""), good + item(item("1") + item("x") + item("1") + item("Lake 3") + item("1")),
                "[{\"name\":\"Radio Alto\"}]"};
        for (String list : unreadable) assertEquals(list, Collections.emptyList(), Tuner.favourites(Tuner.Band.FM, list));
    }

    @Test
    public void anUnreadableListHidesOnlyThatList() throws Exception {
        set(UnitSettings.FM_FAVOURITES, "v2:Radio Alto");
        set(UnitSettings.DAB_FAVOURITES, dab("Harbour", ""));
        plays("FM", "Radio Alto");
        Activity home = home();
        assertEquals("Radio Alto", text(home, R.id.title));
        gone(home, R.id.favourites);
        plays("Dab", "Harbour");
        assertEquals(Arrays.asList("Harbour"), favourites(home));
    }

    @Test
    public void showsOnlyASpeedThatIsAnnouncedAndFresh() throws Exception {
        // Left from the last drive: the unit slept since.
        set(UnitSettings.SPEED, "50");
        app.sendBroadcast(new Intent(Intent.ACTION_SCREEN_OFF));
        Activity home = home();
        assertFalse(dial(home).contains("km/h"));

        set(UnitSettings.SPEED, "0");
        assertTrue(dial(home), dial(home).endsWith(", 0 km/h"));
        pass(UnitSettings.SPEED_EXPIRES_MS);
        assertFalse(dial(home).contains("km/h"));

        set(UnitSettings.SPEED, "49");
        pass(UnitSettings.SPEED_EXPIRES_MS - 1);
        assertTrue(dial(home).endsWith(", 49 km/h"));
        set(UnitSettings.SPEED, "50");
        pass(UnitSettings.SPEED_EXPIRES_MS - 1);
        assertTrue(dial(home).endsWith(", 50 km/h"));
        pass(1);
        assertFalse(dial(home).contains("km/h"));

        for (String wrong : new String[] {"65535", "-1", "301", "", "null", "12.5", null}) {
            set(UnitSettings.SPEED, "51");
            assertTrue(dial(home).endsWith(", 51 km/h"));
            set(UnitSettings.SPEED, wrong);
            assertFalse(wrong, dial(home).contains("km/h"));
        }

        set(UnitSettings.SPEED, "0");
        app.sendBroadcast(new Intent(Intent.ACTION_SCREEN_OFF));
        idle();
        assertFalse(dial(home).contains("km/h"));
    }

    @Test
    public void playingMusicComesBeforeAPausedRadio() throws Exception {
        allow();
        session("com.vendor.radio", PlaybackState.STATE_PAUSED, SKIP, "SRF 3", null);
        install("com.vendor.music", "Music");
        session("com.vendor.music", PlaybackState.STATE_PLAYING, SKIP | PAUSE, "Take Five", "Dave Brubeck");
        Activity home = home();
        assertEquals("Take Five", text(home, R.id.title));
        assertEquals(View.VISIBLE, home.findViewById(R.id.play_pause).getVisibility());
        assertEquals("Pause", home.findViewById(R.id.play_pause).getContentDescription());
        screenshot(home, "music");
    }

    @Test
    public void radioComesFirstWhenBothPlay() throws Exception {
        allow();
        session("com.vendor.music", PlaybackState.STATE_PLAYING, SKIP | PAUSE, "Take Five", null);
        session("com.vendor.radio", PlaybackState.STATE_PLAYING, 0, "SRF 3", null);
        Activity home = home();
        assertEquals("SRF 3", text(home, R.id.title));
        gone(home, R.id.previous, R.id.next);
    }

    @Test
    public void hasNoPauseWhileTheRadioIsUnknown() throws Exception {
        allow();
        install("com.vendor.dab", "DAB Radio");
        session("com.vendor.radio", PlaybackState.STATE_PLAYING, SKIP | PAUSE, "SRF 3", null);
        Activity home = home();
        assertNull(Apps.get(app, Apps.Role.RADIO));
        assertEquals("SRF 3", text(home, R.id.title));
        gone(home, R.id.play_pause);
    }

    @Test
    public void survivesASessionWhoseAppDied() throws Exception {
        allow();
        session(null, PlaybackState.STATE_PLAYING, PAUSE, "Gone", null);
        assertEquals("Radio", text(home(), R.id.title));
    }

    @Test
    public void opensTheRadioButAsksWhichOfTwoPhoneLinks() throws Exception {
        Activity home = home();
        home.findViewById(R.id.radio).performClick();
        assertEquals("com.vendor.radio", shadowOf(app).getNextStartedActivity().getComponent().getPackageName());
        home.findViewById(R.id.link).performClick();
        Intent choose = shadowOf(app).getNextStartedActivity();
        assertEquals(AppsActivity.class.getName(), choose.getComponent().getClassName());

        Activity apps = Robolectric.buildActivity(AppsActivity.class, choose).setup().get();
        idle();
        GridView grid = apps.findViewById(R.id.grid);
        screenshot(apps, "choose");
        for (int i = 0; i < grid.getCount(); i++) {
            if (!((Apps.App) grid.getItemAtPosition(i)).component.getPackageName().equals("com.zjinnova.zlink2")) continue;
            grid.performItemClick(grid, i, i);
            break;
        }
        assertTrue(apps.isFinishing());
        assertEquals("com.zjinnova.zlink2", Apps.get(app, Apps.Role.LINK).getPackageName());
        assertEquals("com.zjinnova.zlink2", shadowOf(app).getNextStartedActivity().getComponent().getPackageName());
    }

    @Test
    public void opensTheTappedApp() throws Exception {
        Activity apps = Robolectric.buildActivity(AppsActivity.class).setup().get();
        idle();
        screenshot(apps, "apps");
        GridView grid = apps.findViewById(R.id.grid);
        assertEquals("Air", ((Apps.App) grid.getItemAtPosition(0)).label);
        grid.performItemClick(grid, 0, 0);
        assertEquals("com.vendor.air", shadowOf(app).getNextStartedActivity().getComponent().getPackageName());
    }

    @Test
    public void showsOnlyWhatThePhoneSends() throws Exception {
        allow();
        Activity home = home();
        gone(home, R.id.phones);
        connection(PIXEL, "Pixel 10", BluetoothProfile.STATE_CONNECTED);
        View row = ((ViewGroup) home.findViewById(R.id.phones)).getChildAt(0);
        assertEquals("Pixel 10", ((TextView) row.findViewById(R.id.name)).getText().toString());
        assertEquals(View.GONE, row.findViewById(R.id.signal).getVisibility());
        assertEquals(View.GONE, row.findViewById(R.id.battery).getVisibility());

        // Each event carries one change and must leave the other value alone.
        send(new Intent(Phones.AG_EVENT).putExtra(Phones.EXTRA_SIGNAL, 4), PIXEL);
        send(new Intent(Phones.AG_EVENT).putExtra(Phones.EXTRA_BATTERY, 3), PIXEL);
        Phones.Phone phone = BinnacleApp.of(app).phones.list().get(0);
        assertEquals(4, phone.signal());
        assertEquals(60, phone.battery);
        send(new Intent(Phones.AG_EVENT).putExtra(Phones.EXTRA_SERVICE, 0), PIXEL);
        assertEquals(0, phone.signal());
        send(new Intent(Phones.AG_EVENT).putExtra(Phones.EXTRA_SIGNAL, 3), PIXEL);
        assertEquals(0, phone.signal());
        send(new Intent(Phones.AG_EVENT).putExtra(Phones.EXTRA_SERVICE, 1), PIXEL);
        assertEquals(3, phone.signal());

        // A watch's battery doesn't make it a phone.
        send(new Intent(Phones.BATTERY_CHANGED).putExtra(Phones.EXTRA_BATTERY_PERCENT, 50), IPHONE);
        assertEquals(1, BinnacleApp.of(app).phones.list().size());

        connection(PIXEL, "Pixel 10", BluetoothProfile.STATE_DISCONNECTED);
        gone(home, R.id.phones);
    }

    @Test
    public void becomesAHomeScreenOnlyWhenTheOwnerTurnsItOn() throws Exception {
        assertNull(homeEntry());
        Activity setup = Robolectric.buildActivity(SetupActivity.class).setup().get();
        idle();
        screenshot(setup, "setup");
        View rows = setup.findViewById(R.id.rows);
        ((View) rows.getParent()).scrollTo(0, rows.getHeight());
        screenshot(setup, "setup-home-screen");
        tap(setup, R.string.setup_home);
        assertEquals("net.lipkau.binnacle.launcher.HomeScreen", homeEntry());
        tap(setup, R.string.setup_home);
        assertNull(homeEntry());
    }

    private String homeEntry() {
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).setPackage(app.getPackageName());
        ResolveInfo found = app.getPackageManager().resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY);
        return found == null ? null : found.activityInfo.name;
    }

    private void tap(Activity setup, int name) {
        ViewGroup rows = setup.findViewById(R.id.rows);
        for (int i = 0; i < rows.getChildCount(); i++) {
            View row = rows.getChildAt(i);
            if (!((TextView) row.findViewById(R.id.name)).getText().toString().equals(app.getString(name))) continue;
            row.performClick();
            return;
        }
        throw new AssertionError("No row " + app.getString(name));
    }

    private Activity home() throws Exception {
        Activity home = Robolectric.buildActivity(HomeActivity.class).setup().get();
        idle();
        return home;
    }

    /** Waits for the app list, then for everything it posted. */
    private void idle() throws Exception {
        AppsActivity.LOADER.submit(() -> { }).get();
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void allow() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT);
        shadowOf(app.getSystemService(NotificationManager.class))
                .setNotificationListenerAccessGranted(new ComponentName(app, MediaAccess.class), true);
        BinnacleApp.of(app).connect();
    }

    private MediaController session(String pkg, int state, long actions, String title, String subtitle) {
        MediaController c = new MediaController(app, new MediaSession(app, String.valueOf(pkg)).getSessionToken());
        shadowOf(c).setPackageName(pkg);
        shadowOf(c).setPlaybackState(new PlaybackState.Builder().setState(state, 0, 1).setActions(actions).build());
        shadowOf(c).setMetadata(metadata(title, subtitle));
        shadowOf(app.getSystemService(MediaSessionManager.class)).addController(c);
        return c;
    }

    private static MediaMetadata metadata(String title, String subtitle) {
        return new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle).build();
    }

    /** Writes a setting as the unit does, and tells the observers. */
    private void set(String key, String value) throws Exception {
        Settings.System.putString(app.getContentResolver(), key, value);
        app.getContentResolver().notifyChange(Settings.System.getUriFor(key), null);
        idle();
    }

    private void plays(String type, String title) throws Exception {
        set(UnitSettings.PLAYING, "Type: " + type + "\nTitle: " + title + "\nLevel: 0\n");
    }

    private void pass(long ms) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private static String item(String text) {
        return String.format("%08X", text.length()) + text;
    }

    private static String fm(int step, String name) {
        return item(item("1") + item(String.valueOf(step)) + item("4660") + item(name) + item("70"));
    }

    private static String dab(String name, String longName) {
        return item(item("7") + item("2") + item("4660") + item("5") + item("11") + item("0") + item(name) + item(longName) + item("4661") + item("Sample Mux"));
    }

    private static List<String> favourites(Activity home) {
        return Arrays.asList(visible(home).split(" +")).stream()
                .map(name -> name.replace('~', ' ')).collect(Collectors.toList());
    }

    private static Layout layout(Activity home) {
        return ((FavouritesView) home.findViewById(R.id.favourites)).layout;
    }

    /** The favourites up to where they are cut off, with ~ for the spaces inside a name. */
    private static String visible(Activity home) {
        Layout layout = layout(home);
        int last = layout.getLineCount() - 1;
        int end = layout.getEllipsisCount(last) == 0 ? layout.getText().length() : layout.getLineStart(last) + layout.getEllipsisStart(last);
        return layout.getText().subSequence(0, end).toString().replace('\u00a0', '~');
    }

    /** The favourite marked as playing, or null. */
    private static String lit(Activity home) {
        Spanned line = (Spanned) layout(home).getText();
        ForegroundColorSpan[] spans = line.getSpans(0, line.length(), ForegroundColorSpan.class);
        if (spans.length == 0) return null;
        return line.subSequence(line.getSpanStart(spans[0]), line.getSpanEnd(spans[0])).toString().replace('\u00a0', ' ');
    }

    /** What the dial shows, which it describes while it draws. */
    private static String dial(Activity home) {
        View dial = home.findViewById(R.id.dial);
        dial.draw(new Canvas(Bitmap.createBitmap(dial.getWidth(), dial.getHeight(), Bitmap.Config.ARGB_8888)));
        return dial.getContentDescription().toString();
    }

    private void phone(String address, String name, int signal, int battery) {
        connection(address, name, BluetoothProfile.STATE_CONNECTED);
        send(new Intent(Phones.AG_EVENT).putExtra(Phones.EXTRA_SIGNAL, signal).putExtra(Phones.EXTRA_BATTERY, battery), address);
    }

    private void connection(String address, String name, int state) {
        shadowOf(BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address)).setAlias(name);
        send(new Intent(Phones.CONNECTION_CHANGED).putExtra(BluetoothProfile.EXTRA_STATE, state), address);
    }

    private void send(Intent intent, String address) {
        BluetoothDevice device = BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address);
        app.sendBroadcast(intent.putExtra(BluetoothDevice.EXTRA_DEVICE, device));
        shadowOf(Looper.getMainLooper()).idle();
    }

    private void install(String pkg, String label) {
        ApplicationInfo ai = new ApplicationInfo();
        ai.packageName = pkg;
        ai.nonLocalizedLabel = label;
        ActivityInfo activity = new ActivityInfo();
        activity.packageName = pkg;
        activity.name = pkg + ".Main";
        activity.nonLocalizedLabel = label;
        activity.exported = true;
        activity.applicationInfo = ai;
        activity.icon = 1;
        shadowOf(app.getPackageManager()).addDrawableResolution(pkg, activity.icon, placeholder());
        PackageInfo pi = new PackageInfo();
        pi.packageName = pkg;
        pi.applicationInfo = ai;
        shadowOf(app.getPackageManager()).installPackage(pi);
        shadowOf(app.getPackageManager()).addOrUpdateActivity(activity);
        IntentFilter launchable = new IntentFilter(Intent.ACTION_MAIN);
        launchable.addCategory(Intent.CATEGORY_LAUNCHER);
        shadowOf(app.getPackageManager()).addIntentFilterForActivity(new ComponentName(pkg, activity.name), launchable);
    }

    /** An icon of our own for the pictures in the README, instead of Android's default with its logo. */
    private static Drawable placeholder() {
        GradientDrawable icon = new GradientDrawable();
        icon.setColor(0xFF1E3036);
        icon.setStroke(3, 0xFFFFB347);
        icon.setCornerRadius(18);
        icon.setSize(84, 84);
        return icon;
    }

    private static String text(Activity a, int id) {
        return ((TextView) a.findViewById(id)).getText().toString();
    }

    private static void gone(Activity a, int... ids) {
        for (int id : ids) assertEquals(a.getResources().getResourceEntryName(id), View.GONE, a.findViewById(id).getVisibility());
    }

    static void screenshot(Activity a, String name) throws Exception {
        String folder = System.getenv("SCREENSHOTS");
        if (folder == null) return;
        View screen = a.getWindow().getDecorView();
        Bitmap image = Bitmap.createBitmap(screen.getWidth(), screen.getHeight(), Bitmap.Config.ARGB_8888);
        screen.draw(new Canvas(image));
        try (OutputStream out = new FileOutputStream(new File(folder, name + ".png"))) {
            image.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
    }
}
