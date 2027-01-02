package net.lipkau.binnacle.launcher;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;

import net.lipkau.binnacle.shared.Crash;
import net.lipkau.binnacle.shared.DeviceKey;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.List;

/** What is left of a crash, and how Car Probe gets it. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = BinnacleApp.class)
public class CrashTest {
    private final List<Throwable> android = new ArrayList<>();
    private Thread.UncaughtExceptionHandler before;
    private Application app;

    @Before
    public void setUp() {
        app = RuntimeEnvironment.getApplication();
        before = Thread.getDefaultUncaughtExceptionHandler();
        CarProbe.reports.clear();
    }

    @After
    public void tearDown() {
        Thread.setDefaultUncaughtExceptionHandler(before);
    }

    @Test
    public void aCrashIsKeptWithoutPrivateTextAndAndroidHearsOfIt() throws Exception {
        newProcess();
        Throwable error = new IllegalStateException("No station for Anna Muster, +49 170 1234567 at 50.110922,8.682127",
                new NullPointerException("Attempt to invoke virtual method 'int java.lang.String.length()' on 'annas iphone', index=7, length=3"));
        crash(error);
        assertEquals(1, android.size());
        assertSame(error, android.get(0));
        assertEquals(1, Crash.kept(app).length);
        String text = Crash.read(Crash.kept(app)[0]);
        for (String part : new String[] {"App: net.lipkau.binnacle.launcher", "Version: 0.", "Time: 20", "Thread: ",
                "java.lang.IllegalStateException: …\n", "\tat net.lipkau.binnacle.launcher.CrashTest.aCrashIsKept",
                "Caused by: java.lang.NullPointerException: … java.lang.String.length() … index=7 … length=3\n"}) {
            assertTrue(part + " in " + text, text.contains(part));
        }
        for (String secret : new String[] {"Anna", "Muster", "annas", "170", "50.1", "8.6"}) assertFalse(text, text.contains(secret));
    }

    @Test
    public void aCrashLoopKeepsFewSmallFiles() throws Exception {
        newProcess();
        for (int i = 0; i < 20; i++) crash(new IllegalStateException("number " + i));
        assertEquals("the same crash once", 1, Crash.kept(app).length);

        String first = Crash.id(Crash.kept(app)[0]);
        for (int i = 0; i < 20; i++) crash(differs(i));
        assertEquals(Crash.MAX_KEPT, Crash.kept(app).length);
        assertEquals("the first stays", first, Crash.id(Crash.kept(app)[0]));
        assertEquals(40, android.size());

        for (java.io.File f : Crash.kept(app)) f.delete();
        StackOverflowError deep = new StackOverflowError();
        StackTraceElement[] frames = new StackTraceElement[5_000];
        java.util.Arrays.fill(frames, new StackTraceElement("net.lipkau.Deep", "call", "Deep.java", 1));
        deep.setStackTrace(frames);
        crash(deep);
        assertTrue("" + Crash.kept(app)[0].length(), Crash.kept(app)[0].length() < 10_000);
    }

    @Test
    public void carProbeGetsTheReportAtTheNextStartEvenIfThatCrashesToo() throws Exception {
        newProcess();
        crash(differs(1));
        String id = Crash.id(Crash.kept(app)[0]);
        String text = Crash.read(Crash.kept(app)[0]);

        // Without Car Probe, or with one that doesn't know the method.
        start();
        assertEquals("kept", 1, Crash.kept(app).length);
        Robolectric.setupContentProvider(CarProbe.class, DeviceKey.PROVIDER.getAuthority());
        CarProbe.takes = false;
        start();
        assertEquals("kept", 1, Crash.kept(app).length);

        CarProbe.takes = true;
        CarProbe.delayMs = 300;
        newProcess();
        crash(differs(1));
        assertEquals("handed over before Android ends the app", 1, CarProbe.reports.size());
        assertEquals(id, CarProbe.reports.get(0).getString(Crash.ID));
        assertEquals(text, CarProbe.reports.get(0).getString(Crash.TEXT));
        assertEquals("not kept any longer", 0, Crash.kept(app).length);
        assertEquals(2, android.size());
    }

    /** In a new process, Android's own handler is the only one. */
    private void newProcess() {
        Thread.setDefaultUncaughtExceptionHandler((thread, error) -> android.add(error));
        CrashReports.start(app);
    }

    private void start() throws Exception {
        newProcess();
        for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals("crash-handover")) t.join(5_000);
    }

    private static void crash(Throwable error) {
        Thread.getDefaultUncaughtExceptionHandler().uncaughtException(Thread.currentThread(), error);
    }

    private static Throwable differs(int line) {
        Throwable t = new IllegalStateException();
        t.setStackTrace(new StackTraceElement[] {new StackTraceElement("net.lipkau.Test", "run", "Test.java", line)});
        return t;
    }

    /** Car Probe's DeviceKeyProvider, which has its own test there. */
    public static final class CarProbe extends ContentProvider {
        static final List<Bundle> reports = new ArrayList<>();
        static boolean takes;
        static long delayMs;

        @Override public Bundle call(String method, String arg, Bundle extras) {
            if (!takes || !method.equals(Crash.METHOD)) return null;
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            reports.add(extras);
            Bundle answer = new Bundle();
            answer.putBoolean(Crash.TAKEN, true);
            return answer;
        }

        @Override public boolean onCreate() { return true; }
        @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) { return null; }
        @Override public String getType(Uri uri) { return null; }
        @Override public Uri insert(Uri uri, ContentValues values) { return null; }
        @Override public int delete(Uri uri, String where, String[] args) { return 0; }
        @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
    }
}
