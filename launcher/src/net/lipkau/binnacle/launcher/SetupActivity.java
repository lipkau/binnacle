package net.lipkau.binnacle.launcher;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/** Permissions, which app is which, whether Binnacle may be the home screen, Wi-Fi and updates. */
public final class SetupActivity extends Activity {
    private ComponentName homeScreen;

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        homeScreen = new ComponentName(this, getPackageName() + ".HomeScreen");
        setContentView(R.layout.setup);
        ((TextView) findViewById(R.id.heading)).setText(R.string.setup);
        findViewById(R.id.close).setOnClickListener(v -> finish());
    }

    @Override
    protected void onStart() {
        super.onStart();
        BinnacleApp.of(this).updates.attach(this, this::show);
    }

    @Override
    protected void onStop() {
        BinnacleApp.of(this).updates.detach(this);
        super.onStop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        BinnacleApp.of(this).connect();
        show();
    }

    private void show() {
        BinnacleApp app = BinnacleApp.of(this);
        ((ViewGroup) findViewById(R.id.rows)).removeAllViews();
        row(R.string.setup_media, R.string.setup_media_why, allowed(app.media.allowed()),
                () -> Screens.open(this, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        row(R.string.setup_app_info, R.string.setup_app_info_why, getString(R.string.open), this::openAppInfo);
        row(R.string.setup_bluetooth, R.string.setup_bluetooth_why, allowed(app.phones.allowed()), () -> {
            if (app.phones.allowed()) {
                openAppInfo();
            } else {
                requestPermissions(new String[] {Manifest.permission.BLUETOOTH_CONNECT}, 0);
            }
        });
        for (Apps.Role role : Apps.Role.values()) {
            row(role.label, 0, chosen(role), () -> startActivity(AppsActivity.choose(this, role)));
        }
        row(R.string.setup_home, R.string.setup_home_why, getString(offeredAsHome() ? R.string.on : R.string.off), () -> {
            getPackageManager().setComponentEnabledSetting(homeScreen,
                    offeredAsHome() ? PackageManager.COMPONENT_ENABLED_STATE_DISABLED : PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    PackageManager.DONT_KILL_APP);
            show();
        });
        row(R.string.setup_home_choose, R.string.setup_home_choose_why, getString(R.string.open),
                () -> Screens.open(this, new Intent(Settings.ACTION_HOME_SETTINGS)));
        row(R.string.wifi, R.string.setup_wifi_why, getString(R.string.open), () -> Screens.wifi(this));
        Updates updates = app.updates;
        View update = row(R.string.setup_updates, R.string.setup_updates_why,
                getString(updates.offered == null ? R.string.update_check : R.string.update_show), () -> {
                    if (updates.offered == null) updates.check(); else updates.offer(this);
                });
        if (updates.status != null) ((TextView) update.findViewById(R.id.why)).setText(updates.status);
    }

    @Override
    public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        // After two refusals Android stops asking, and only the app info can still allow it.
        if (!BinnacleApp.of(this).phones.allowed() && !shouldShowRequestPermissionRationale(Manifest.permission.BLUETOOTH_CONNECT)) {
            openAppInfo();
        }
    }

    private boolean offeredAsHome() {
        return getPackageManager().getComponentEnabledSetting(homeScreen) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED;
    }

    private String allowed(boolean yes) {
        return getString(yes ? R.string.allowed : R.string.not_allowed);
    }

    private CharSequence chosen(Apps.Role role) {
        ComponentName app = Apps.get(this, role);
        if (app == null) return getString(R.string.not_chosen);
        try {
            return getPackageManager().getActivityInfo(app, 0).loadLabel(getPackageManager());
        } catch (PackageManager.NameNotFoundException e) {
            return getString(R.string.not_chosen);
        }
    }

    private View row(int name, int why, CharSequence value, Runnable action) {
        ViewGroup rows = findViewById(R.id.rows);
        View row = getLayoutInflater().inflate(R.layout.setup_row, rows, false);
        ((TextView) row.findViewById(R.id.name)).setText(name);
        TextView reason = row.findViewById(R.id.why);
        if (why == 0) reason.setVisibility(View.GONE); else reason.setText(why);
        ((TextView) row.findViewById(R.id.value)).setText(value);
        row.setOnClickListener(v -> action.run());
        rows.addView(row);
        return row;
    }

    private void openAppInfo() {
        Screens.open(this, new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null)));
    }
}
