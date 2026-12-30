package net.lipkau.binnacle.launcher;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.pm.PackageManager;
import android.media.MediaDescription;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;

/** The dashboard: the time, the speed, what is playing, the connected phones, and the way into the other apps. */
public final class HomeActivity extends Activity {
    private BinnacleApp app;
    private MediaController playing;
    private final BroadcastReceiver clock = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            findViewById(R.id.dial).invalidate();
            app.updates.checkIfDue();
        }
    };

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        app = BinnacleApp.of(this);
        setContentView(R.layout.home);
        onClick(R.id.finish_setup, () -> startActivity(new Intent(this, SetupActivity.class)));
        onClick(R.id.wifi, () -> Screens.wifi(this));
        onClick(R.id.update, () -> app.updates.offer(this));
        onClick(R.id.now, this::openPlaying);
        onClick(R.id.previous, () -> { if (playing != null) playing.getTransportControls().skipToPrevious(); });
        onClick(R.id.next, () -> { if (playing != null) playing.getTransportControls().skipToNext(); });
        onClick(R.id.play_pause, this::playPause);
        onClick(R.id.radio, () -> Apps.open(this, Apps.Role.RADIO));
        onClick(R.id.link, () -> Apps.open(this, Apps.Role.LINK));
        onClick(R.id.phone, () -> Apps.open(this, Apps.Role.PHONE));
        onClick(R.id.apps, () -> startActivity(new Intent(this, AppsActivity.class)));
        AppsActivity.LOADER.execute(() -> {
            List<Apps.App> apps = Apps.all(app);
            runOnUiThread(() -> {
                Apps.guess(app, apps);
                showPlaying();
            });
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        IntentFilter filter = new IntentFilter(Intent.ACTION_TIME_TICK);
        filter.addAction(Intent.ACTION_TIME_CHANGED);
        filter.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        registerReceiver(clock, filter);
        app.connect();
        app.media.onChange = this::showPlaying;
        app.phones.onChange = this::showPhones;
        app.unit.onRadio = this::showPlaying;
        app.unit.onSpeed = this::showSpeed;
        app.updates.attach(this, this::showUpdate);
        boolean ready = app.media.allowed() && app.phones.allowed();
        findViewById(R.id.finish_setup).setVisibility(ready ? View.GONE : View.VISIBLE);
        showSpeed();
        showPlaying();
        showPhones();
        showUpdate();
        app.updates.checkIfDue();
    }

    @Override
    protected void onStop() {
        unregisterReceiver(clock);
        app.media.onChange = () -> { };
        app.phones.onChange = () -> { };
        app.unit.onRadio = () -> { };
        app.unit.onSpeed = () -> { };
        app.updates.detach(this);
        super.onStop();
    }

    private void showSpeed() {
        ((DialView) findViewById(R.id.dial)).showSpeed(app.unit.speed);
    }

    private void showPlaying() {
        ComponentName radio = Apps.get(this, Apps.Role.RADIO);
        String radioPackage = radio == null ? null : radio.getPackageName();
        Tuner tuner = app.unit.tuner();
        playing = app.media.current(radioPackage, tuner);
        boolean isRadio = playing == null || playing.getPackageName().equals(radioPackage);
        MediaMetadata metadata = playing == null ? null : playing.getMetadata();
        MediaDescription about = metadata == null ? null : metadata.getDescription();
        Tuner.Band band = isRadio && tuner != null ? tuner.band : null;
        CharSequence source = band != null ? getString(R.string.radio_band, band.name())
                : isRadio ? getString(R.string.radio) : label(playing.getPackageName());
        CharSequence title = about == null ? null : about.getTitle();
        CharSequence subtitle = about == null ? null : about.getSubtitle();
        if (band != null && TextUtils.isEmpty(title)) title = tuner.station;
        else if (playing == null && band == null) subtitle = getString(R.string.open_radio);

        // Without a title the source takes its place, instead of standing above an empty line.
        text(R.id.source, TextUtils.isEmpty(title) ? null : source);
        text(R.id.title, TextUtils.isEmpty(title) ? source : title);
        text(R.id.subtitle, subtitle);
        text(R.id.favourites, favourites(band == null ? Collections.emptyList() : app.unit.favourites(band), title));

        show(R.id.previous, playing != null && Media.can(playing, PlaybackState.ACTION_SKIP_TO_PREVIOUS));
        show(R.id.next, playing != null && Media.can(playing, PlaybackState.ACTION_SKIP_TO_NEXT));
        // Pausing live radio makes no sense, so the radio never gets this button. Until the radio app is known, any
        // session could be the radio.
        ImageButton playPause = findViewById(R.id.play_pause);
        boolean pause = playing != null && Media.isPlaying(playing);
        long action = pause ? PlaybackState.ACTION_PAUSE : PlaybackState.ACTION_PLAY;
        show(R.id.play_pause, radio != null && !isRadio && Media.can(playing, action | PlaybackState.ACTION_PLAY_PAUSE));
        playPause.setImageResource(pause ? R.drawable.ic_pause : R.drawable.ic_play);
        playPause.setContentDescription(getString(pause ? R.string.pause : R.string.play));
    }

    /** One line of text that wraps between the stations. The one playing is lit, unless two have its name. */
    private CharSequence favourites(List<String> stations, CharSequence playing) {
        SpannableStringBuilder line = new SpannableStringBuilder();
        for (String station : stations) {
            if (line.length() > 0) line.append("   ");
            int start = line.length();
            line.append(station.replace(' ', '\u00a0'));
            if (!station.contentEquals(playing == null ? "" : playing) || Collections.frequency(stations, station) > 1) continue;
            line.setSpan(new ForegroundColorSpan(getColor(R.color.brass)), start, line.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return line;
    }

    private void showPhones() {
        List<Phones.Phone> phones = app.phones.list();
        ViewGroup rows = findViewById(R.id.phones);
        rows.removeAllViews();
        for (Phones.Phone phone : phones) {
            View row = getLayoutInflater().inflate(R.layout.phone_row, rows, false);
            ((TextView) row.findViewById(R.id.name)).setText(phone.name == null ? getString(R.string.phone) : phone.name);
            LevelView signal = row.findViewById(R.id.signal);
            signal.show(false, phone.signal());
            signal.setContentDescription(getString(R.string.signal, phone.signal()));
            LevelView battery = row.findViewById(R.id.battery);
            battery.show(true, phone.battery);
            battery.setContentDescription(getString(R.string.battery, phone.battery));
            rows.addView(row);
        }
        show(R.id.phones, !phones.isEmpty());
        show(R.id.phone_label, phones.isEmpty());
    }

    private void showUpdate() {
        Updates updates = app.updates;
        text(R.id.update, updates.installing ? updates.status : updates.offered != null ? getString(R.string.update_available) : null);
    }

    private void playPause() {
        if (playing == null) return;
        MediaController.TransportControls controls = playing.getTransportControls();
        if (Media.isPlaying(playing)) controls.pause(); else controls.play();
    }

    private void openPlaying() {
        ComponentName radio = Apps.get(this, Apps.Role.RADIO);
        boolean isRadio = playing == null || radio != null && playing.getPackageName().equals(radio.getPackageName());
        if (isRadio) {
            Apps.open(this, Apps.Role.RADIO);
            return;
        }
        PendingIntent screen = playing.getSessionActivity();
        if (screen != null) {
            try {
                // Android 14 opens another app's screen from the background only if this one says so.
                Bundle options = Build.VERSION.SDK_INT < 34 ? null : ActivityOptions.makeBasic()
                        .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
                startIntentSender(screen.getIntentSender(), null, 0, 0, 0, options);
                return;
            } catch (IntentSender.SendIntentException e) {
                // The app withdrew it; open the app itself.
            }
        }
        Intent launch = getPackageManager().getLaunchIntentForPackage(playing.getPackageName());
        if (launch != null) Apps.open(this, launch.getComponent());
    }

    private CharSequence label(String pkg) {
        PackageManager packages = getPackageManager();
        try {
            return packages.getApplicationLabel(packages.getApplicationInfo(pkg, 0));
        } catch (PackageManager.NameNotFoundException e) {
            return pkg;
        }
    }

    private void onClick(int id, Runnable action) {
        findViewById(id).setOnClickListener(v -> action.run());
    }

    private void text(int id, CharSequence text) {
        ((TextView) findViewById(id)).setText(text);
        show(id, !TextUtils.isEmpty(text));
    }

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }
}
