package net.lipkau.binnacle.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInstaller;
import android.net.ConnectivityManager;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.widget.Toast;

import net.lipkau.binnacle.shared.Checks;
import net.lipkau.binnacle.shared.DeviceKey;
import net.lipkau.binnacle.shared.Installer;
import net.lipkau.binnacle.shared.Server;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Finds a newer Binnacle and installs it. Looking for one happens by itself while the dashboard is on the screen and
 * the unit is on Wi-Fi; downloading and installing start only with a tap that says the car is parked, and Android
 * asks again. Its fields belong to the main thread; the network runs on {@link #WORKER}.
 */
final class Updates {
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    /** The server blocks an address after ten refused keys in an hour, and Car Probe shares this one. */
    private static final long CHECK_EVERY_MS = 60 * 60_000;
    private static final long RETRY_AFTER_MS = 5 * 60_000;
    /** A copy of Car Probe's credential, so updates go on without Car Probe. Never in a log. */
    private static final String KEY = "device_key";

    /** The version to install, or null. */
    Checks.Update offered;
    /** What the last check or installation came to, or null before the first. */
    String status;
    /** A check or an installation is running. */
    boolean busy;
    /** The new version is being downloaded and checked. */
    boolean installing;

    private final Context context;
    private final Handler main = new Handler(Looper.getMainLooper());
    private long nextCheck;
    private Activity screen;
    private Runnable onChange;

    Updates(Context context) {
        this.context = context;
    }

    /** Tells which screen is visible and shows changes. */
    void attach(Activity screen, Runnable onChange) {
        this.screen = screen;
        this.onChange = onChange;
    }

    /** The next screen starts before the previous one stops, so only the current one may detach. */
    void detach(Activity screen) {
        if (this.screen != screen) return;
        this.screen = null;
        onChange = null;
    }

    /** Checks if it is time to and the unit is on Wi-Fi. Cheap enough to call every minute. */
    void checkIfDue() {
        if (busy || SystemClock.elapsedRealtime() < nextCheck || !onFreeWifi()) return;
        check();
    }

    /**
     * Whether requests now go over an unmetered Wi-Fi with internet. The network's name would need the location
     * permission and adds nothing, because the server identifies itself and asks for this car's credential. The link to a
     * phone for wireless Android Auto or CarPlay doesn't count, as long as Android finds no internet on it.
     */
    private boolean onFreeWifi() {
        ConnectivityManager networks = context.getSystemService(ConnectivityManager.class);
        NetworkCapabilities n = networks.getNetworkCapabilities(networks.getActiveNetwork());
        return n != null && n.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                && n.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
    }

    void check() {
        if (busy) return;
        busy = true;
        show(context.getString(R.string.update_asking));
        WORKER.execute(() -> {
            try {
                Checks.Update u = ask();
                boolean newer = Checks.isUpdate(u, context.getPackageName(), Installer.installedVersion(context));
                main.post(() -> {
                    offered = newer ? u : null;
                    finish(newer ? context.getString(R.string.update_found, u.versionName) : context.getString(R.string.update_none), CHECK_EVERY_MS);
                });
            } catch (Server.Failure f) {
                finishLater(f.getMessage(), f.retry ? RETRY_AFTER_MS : CHECK_EVERY_MS);
            } catch (IOException | RuntimeException e) {
                finishLater(context.getString(R.string.update_offline), RETRY_AFTER_MS);
            }
        });
    }

    /** Asks with the stored key, and with Car Probe's if there is none or the server refuses it. */
    private Checks.Update ask() throws IOException {
        SharedPreferences prefs = prefs();
        String key = prefs.getString(KEY, null);
        if (key != null) {
            try {
                return Server.update(Server.LAUNCHER, key);
            } catch (Server.KeyRefused e) {
                // Car Probe may have a newer one.
            }
        }
        String current = DeviceKey.fromCarProbe(context);
        if (current == null) throw new Server.Failure(context.getString(R.string.update_no_key), false);
        if (current.equals(key)) throw new Server.Failure(context.getString(R.string.update_key_refused), false);
        Checks.Update u = Server.update(Server.LAUNCHER, current);
        prefs.edit().putString(KEY, current).apply();
        return u;
    }

    /** Asks whether to install the offered version now. */
    void offer(Activity from) {
        if (offered == null || busy) return;
        Checks.Update u = offered;
        boolean allowed = context.getPackageManager().canRequestPackageInstalls();
        new AlertDialog.Builder(from, android.R.style.Theme_Material_Dialog_Alert)
                .setTitle(context.getString(R.string.update_title, u.versionName))
                .setMessage(allowed ? u.notes : context.getString(R.string.update_allow_why))
                .setPositiveButton(allowed ? R.string.update_install : R.string.update_allow, (dialog, which) -> {
                    if (allowed) {
                        install(u);
                    } else {
                        Screens.open(from, new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.fromParts("package", context.getPackageName(), null)));
                    }
                })
                .setNegativeButton(R.string.update_later, null)
                .show();
    }

    private void install(Checks.Update u) {
        if (busy) return;
        busy = true;
        installing = true;
        show(context.getString(R.string.update_downloading));
        WORKER.execute(() -> {
            File apk = new File(context.getCacheDir(), "update.apk");
            try {
                Server.download(Server.LAUNCHER, u, apk, prefs().getString(KEY, null));
                String problem = Installer.problem(context, context.getPackageName(), u, apk);
                if (problem != null) throw new Server.Failure(problem, false);
                Installer.commit(context, context.getPackageName(), apk, this::answer);
                finishLater(context.getString(R.string.update_confirm), CHECK_EVERY_MS);
            } catch (Server.Failure f) {
                failed(f.getMessage());
            } catch (IOException | RuntimeException e) {
                failed(context.getString(R.string.update_failed));
            } finally {
                apk.delete();
            }
        });
    }

    /** Where Android's installer reports to. It fills in the result, so the intent must stay mutable. */
    private PendingIntent answer(int session) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 31 ? PendingIntent.FLAG_MUTABLE : 0);
        return PendingIntent.getBroadcast(context, session, new Intent(context, InstallReceiver.class), flags);
    }

    /** Shows Android's question, but only over Binnacle: whoever left it for another app may be driving by now. */
    void onAnswer(Intent answer) {
        int code = answer.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (code == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (screen != null) {
                screen.startActivity(answer.getParcelableExtra(Intent.EXTRA_INTENT));
            } else {
                context.getPackageManager().getPackageInstaller()
                        .abandonSession(answer.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0));
                show(context.getString(R.string.update_left));
            }
        } else if (code != PackageInstaller.STATUS_SUCCESS) {
            show(context.getString(R.string.update_not_installed));
        }
    }

    /** The offer may be out of date by now, so the next check comes soon. */
    private void failed(String why) {
        main.post(() -> Toast.makeText(context, why, Toast.LENGTH_LONG).show());
        finishLater(why, 0);
    }

    private void finishLater(String result, long untilNextCheck) {
        main.post(() -> finish(result, untilNextCheck));
    }

    private void finish(String result, long untilNextCheck) {
        busy = false;
        installing = false;
        nextCheck = SystemClock.elapsedRealtime() + untilNextCheck;
        show(result);
    }

    private void show(String result) {
        status = result;
        if (onChange != null) onChange.run();
    }

    private SharedPreferences prefs() {
        return context.getSharedPreferences("updates", Context.MODE_PRIVATE);
    }
}
