package net.lipkau.binnacle.probe;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Packs the report into one zip and copies it to every location the unit allows. */
final class Exporter {
    private static final int MAX_APPS = 10;
    private static final long MAX_APK = 60L * 1024 * 1024;
    /** All app files together, so a report stays small enough to upload and to fit on the stick. */
    static final long MAX_APKS = 200L * 1024 * 1024;
    private static final java.util.regex.Pattern VEHICLE_APP = java.util.regex.Pattern.compile(
            // Air (climate) and TestFrame were seen on the unit; climate data there means the unit already reads the CAN bus.
            "vehicle|\\bobd|can_?(bus|box|log)|\\bhud\\b|car_?info|carservice|\\bmcu|\\bair\\b|climate|hvac|testframe");
    private static final java.util.regex.Pattern PHONE_APP = java.util.regex.Pattern.compile(
            "[._](bt_?)?(phone|dialer) |\\b(bt|bluetooth) phone$");

    private Exporter() {}

    /** Finished reports live here, outside the cache, so a save can be retried even after the app was closed. */
    static File folder(Context c) {
        File dir = new File(c.getFilesDir(), "exports");
        dir.mkdirs();
        return dir;
    }

    static File build(Context c, boolean includeApks) throws Exception {
        Report.event("MARK", "export");
        RecorderService service = RecorderService.instance;
        // Each collector is optional: a failure is written into the report instead of stopping the save.
        StringBuilder state = new StringBuilder();
        collect(state, "Connections", () -> Scan.connections(c));
        collect(state, "Media sessions", () -> service == null ? "not recording\n" : service.mediaSnapshot());
        collect(state, "Calls", () -> Scan.calls(c));
        collect(state, "Home", () -> Scan.homeState(c));
        collect(state, "Network", () -> Scan.network(c));
        state.append("\n== Report health ==\nevents=").append(Report.eventCount()).append(" dropped after timeline limit=")
                .append(Report.droppedCount()).append(" file write failures=").append(Report.writeFailures()).append('\n');
        Report.write("final-state.txt", state.toString());
        Report.write("logcat.txt", logcat());
        if (!Report.flush()) Report.append("errors.txt", "export: report files were still being written");

        // A save that was interrupted leaves a partial file that nothing would ever finish.
        File[] parts = folder(c).listFiles((dir, name) -> name.endsWith(".part"));
        if (parts != null) for (File part : parts) part.delete();
        // Keep only the newest older report as a fallback, so storage does not fill up over repeated saves.
        File[] old = folder(c).listFiles((dir, name) -> name.endsWith(".zip"));
        if (old != null && old.length > 1) {
            java.util.Arrays.sort(old, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (int i = 1; i < old.length; i++) old[i].delete();
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date());
        File partial = new File(folder(c), "binnacle-probe-report-" + stamp + ".zip.part");
        // On the writer thread: events that arrive while zipping wait, instead of changing a file half-way through.
        Report.exclusive(() -> {
            cleanOldFiles(c);
            try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(partial))) {
                addTree(out, Report.dir(), "");
                if (includeApks) addApks(c, out);
            }
            return null;
        });
        File zip = new File(folder(c), "binnacle-probe-report-" + stamp + ".zip");
        if (!partial.renameTo(zip)) throw new IOException("Could not finish " + zip.getName());
        return zip;
    }

    /**
     * Files from earlier versions stay in the report. Up to 2.6 they could have the phones' full Bluetooth addresses, and
     * up to 2.8 the caller of a call during a scan or a drive. Up to 2.8, answers had no date.
     */
    private static void cleanOldFiles(Context c) throws IOException {
        rewrite(c, new File(Report.dir(), MediaBrowse.FILE), Redact::mac);
        // The caller's name could be any text there, over several lines, so an old file can't be cleaned, only replaced.
        rewrite(c, new File(Report.dir(), Scan.SETTINGS_FILE), old -> old.startsWith(Scan.WITHOUT_CALLER) ? old : Scan.settings(c));
        File[] drives = new File(Report.dir(), Drive.FOLDER).listFiles();
        if (drives != null) for (File drive : drives) rewrite(c, drive, Redact::oldCaller);
        rewrite(c, new File(Report.dir(), Answers.FILE), Answers::markOld);
    }

    /**
     * Replaces the file in one step, because it may be the only copy: the unit can end the app or lose power at any time.
     * A failure ends the save, so that nothing leaves the unit uncleaned.
     */
    private static void rewrite(Context c, File file, java.util.function.UnaryOperator<String> change) throws IOException {
        if (!file.exists()) return;
        java.nio.charset.Charset utf8 = java.nio.charset.StandardCharsets.UTF_8;
        String text = new String(java.nio.file.Files.readAllBytes(file.toPath()), utf8);
        String changed = change.apply(text);
        if (changed.equals(text)) return;
        // Next to the report folder, so that a leftover never gets into a report.
        File cleaned = new File(c.getFilesDir(), "cleaned.tmp");
        try (FileOutputStream out = new FileOutputStream(cleaned)) {
            out.write(changed.getBytes(utf8));
            out.getFD().sync();
        }
        java.nio.file.Files.move(cleaned.toPath(), file.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    private interface Collector {
        String run() throws Exception;
    }

    private static void collect(StringBuilder s, String title, Collector collector) {
        s.append("== ").append(title).append(" ==\n");
        try {
            s.append(collector.run());
        } catch (Throwable t) {
            s.append("unavailable: ").append(t).append('\n');
        }
    }

    private static String logcat() {
        try {
            StringBuilder s = new StringBuilder();
            for (String line : Scan.exec(15, "logcat", "-d", "--pid=" + android.os.Process.myPid(), "-v", "threadtime", "-t", "20000").split("\n")) {
                s.append(Redact.text(line)).append('\n');
            }
            return s.toString();
        } catch (Throwable t) {
            return "unavailable: " + t + "\n";
        }
    }

    private static void addTree(ZipOutputStream out, File dir, String prefix) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) addTree(out, f, prefix + f.getName() + "/");
            else addFile(out, f, prefix + f.getName());
        }
    }

    /**
     * Adds the chosen apps' files, then the Bluetooth Phone app's and the vehicle apps', up to {@link #MAX_APKS} in
     * total. What was left out and why goes into apks/MISSING.txt inside the zip: errors.txt can't change while the zip is being written.
     */
    private static void addApks(Context c, ZipOutputStream out) throws IOException {
        SharedPreferences prefs = Prefs.get(c);
        java.util.Set<String> packages = new java.util.LinkedHashSet<>(java.util.Arrays.asList(
                prefs.getString(Prefs.RADIO_APP, null), prefs.getString(Prefs.PHONE_APP, null), prefs.getString(Prefs.HOME_APP, null)));
        packages.remove(null);
        List<String> missing = new ArrayList<>();
        packages.addAll(systemPackages(c, PHONE_APP, missing));
        packages.addAll(systemPackages(c, VEHICLE_APP, missing));
        long total = 0;
        for (String pkg : packages) {
            try {
                ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
                List<File> files = new ArrayList<>();
                files.add(new File(ai.sourceDir));
                if (ai.splitSourceDirs != null) for (String split : ai.splitSourceDirs) files.add(new File(split));
                long size = 0;
                for (File f : files) size += f.length();
                if (total + size > MAX_APKS) {
                    missing.add(pkg + ": left out, " + size / (1024 * 1024) + " MB would pass the " + MAX_APKS / (1024 * 1024) + " MB limit");
                    continue;
                }
                for (File f : files) {
                    addFile(out, f, "apks/" + pkg + "/" + (f.getPath().equals(ai.sourceDir) ? "base.apk" : f.getName()));
                }
                total += size;
            } catch (PackageManager.NameNotFoundException | IOException | RuntimeException e) {
                missing.add(pkg + ": " + e);
            }
        }
        if (missing.isEmpty()) return;
        out.putNextEntry(new ZipEntry("apks/MISSING.txt"));
        out.write((String.join("\n", missing) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        out.closeEntry();
    }

    /** The preinstalled apps whose package name and label match. Large ones are skipped and listed in {@code missing}. */
    private static List<String> systemPackages(Context c, java.util.regex.Pattern wanted, List<String> missing) {
        List<String> found = new ArrayList<>();
        PackageManager pm = c.getPackageManager();
        for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0 || found.size() >= MAX_APPS) continue;
            if (ai.packageName.startsWith("com.android.") || ai.packageName.startsWith("com.google.")) continue;
            if (!wanted.matcher((ai.packageName + " " + ai.loadLabel(pm)).toLowerCase(Locale.ROOT)).find()) continue;
            long size = ai.sourceDir == null ? 0 : new File(ai.sourceDir).length();
            if (size > MAX_APK) missing.add(ai.packageName + ": left out, " + size / (1024 * 1024) + " MB is too large");
            else if (ai.sourceDir != null) found.add(ai.packageName);
        }
        return found;
    }

    private static void addFile(ZipOutputStream out, File file, String name) throws IOException {
        out.putNextEntry(new ZipEntry(name));
        try (InputStream in = new FileInputStream(file)) {
            copy(in, out);
        }
        out.closeEntry();
    }

    /** Copies to Downloads and to any USB location reachable without a file picker. Returns where it landed. */
    static List<String> saveEverywhere(Context c, File zip) {
        List<String> saved = new ArrayList<>();
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.Downloads.DISPLAY_NAME, zip.getName());
            values.put(MediaStore.Downloads.MIME_TYPE, "application/zip");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            Uri uri = c.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri != null) {
                try {
                    copyToUri(c, zip, uri);
                    ContentValues done = new ContentValues();
                    done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                    c.getContentResolver().update(uri, done, null, null);
                    saved.add("Download folder on the unit");
                } catch (Throwable t) {
                    c.getContentResolver().delete(uri, null, null);
                    throw t;
                }
            }
        } catch (Throwable t) {
            Report.error("save to downloads", t);
        }
        try {
            File[] appDirs = c.getExternalFilesDirs(null);
            for (int i = 1; i < appDirs.length; i++) {
                if (appDirs[i] != null && copyToFile(zip, new File(appDirs[i], zip.getName()))) saved.add(appDirs[i].getPath());
            }
        } catch (Throwable t) {
            Report.error("save to app folders", t);
        }
        try {
            if (Perms.allFiles()) {
                for (StorageVolume v : c.getSystemService(StorageManager.class).getStorageVolumes()) {
                    File dir = v.getDirectory();
                    if (v.isRemovable() && dir != null && copyToFile(zip, new File(dir, zip.getName()))) saved.add(dir.getPath());
                }
            }
        } catch (Throwable t) {
            Report.error("save to removable storage", t);
        }
        return saved;
    }

    /** Copies and checks the size, so a stick that silently fails a write is not reported as saved. */
    static void copyToUri(Context c, File zip, Uri uri) throws IOException {
        long written;
        try (InputStream in = new FileInputStream(zip); OutputStream out = open(c, uri)) {
            if (out == null) throw new IOException("Could not open " + uri);
            written = copy(in, out);
        }
        if (written != zip.length()) throw new IOException("Only " + written + " of " + zip.length() + " bytes were written");
    }

    private static OutputStream open(Context c, Uri uri) throws IOException {
        try {
            return c.getContentResolver().openOutputStream(uri, "wt");
        } catch (IllegalArgumentException | IOException e) {
            // Some storage providers do not know "wt"; a new file needs no truncation anyway.
            return c.getContentResolver().openOutputStream(uri);
        }
    }

    private static boolean copyToFile(File zip, File target) {
        try (InputStream in = new FileInputStream(zip); OutputStream out = new FileOutputStream(target)) {
            copy(in, out);
        } catch (IOException e) {
            Report.error("save to " + target, e);
            target.delete();
            return false;
        }
        if (target.length() == zip.length()) return true;
        target.delete();
        return false;
    }

    private static long copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int n;
        while ((n = in.read(buffer)) > 0) {
            out.write(buffer, 0, n);
            total += n;
        }
        return total;
    }
}
