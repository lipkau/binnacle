package net.lipkau.binnacle.launcher;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** All apps: to open one, or to choose the one for a role. */
public final class AppsActivity extends Activity {
    static final ExecutorService LOADER = Executors.newSingleThreadExecutor();
    /** Whether to open the chosen app too: the dashboard asked because someone wanted to use it. */
    static final String EXTRA_OPEN = "open";
    private static final String EXTRA_ROLE = "role";
    private Apps.Role role;

    static Intent choose(Context context, Apps.Role role) {
        return new Intent(context, AppsActivity.class).putExtra(EXTRA_ROLE, role.name());
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        setContentView(R.layout.apps);
        String name = getIntent().getStringExtra(EXTRA_ROLE);
        role = name == null ? null : Apps.Role.valueOf(name);
        ((TextView) findViewById(R.id.heading)).setText(
                role == null ? getString(R.string.apps) : getString(R.string.choose_app, getString(role.label)));
        findViewById(R.id.close).setOnClickListener(v -> finish());
        View setup = findViewById(R.id.setup);
        setup.setVisibility(role == null ? View.VISIBLE : View.GONE);
        setup.setOnClickListener(v -> startActivity(new Intent(this, SetupActivity.class)));
        GridView grid = findViewById(R.id.grid);
        grid.setOnItemClickListener((parent, view, position, id) -> tapped((Apps.App) parent.getItemAtPosition(position)));
        Context app = getApplicationContext();
        LOADER.execute(() -> {
            List<Apps.App> apps = Apps.all(app);
            runOnUiThread(() -> grid.setAdapter(new Cells(apps)));
        });
    }

    private void tapped(Apps.App app) {
        if (role != null) Apps.set(this, role, app.component);
        if (role == null || getIntent().getBooleanExtra(EXTRA_OPEN, false)) Apps.open(this, app.component);
        finish();
    }

    private final class Cells extends ArrayAdapter<Apps.App> {
        Cells(List<Apps.App> apps) {
            super(AppsActivity.this, 0, apps);
        }

        @Override
        public View getView(int position, View reused, ViewGroup parent) {
            View cell = reused != null ? reused : getLayoutInflater().inflate(R.layout.app_cell, parent, false);
            Apps.App app = getItem(position);
            ((ImageView) cell.findViewById(R.id.icon)).setImageDrawable(app.icon);
            ((TextView) cell.findViewById(R.id.name)).setText(app.label);
            // Several apps on the unit share a name, so choosing one needs more than that.
            TextView detail = cell.findViewById(R.id.detail);
            detail.setText(app.component.flattenToShortString());
            detail.setVisibility(role == null ? View.GONE : View.VISIBLE);
            return cell;
        }
    }
}
