package net.lipkau.binnacle.launcher;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.drawable.Drawable;
import android.widget.Toast;

import java.text.Collator;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** The apps on the unit, and which of them is the radio, the phone link and the phone app. */
final class Apps {
    enum Role {
        RADIO(R.string.radio, "radio|tuner|\\bdab\\b"),
        LINK(R.string.link, "z-?link|carlink|carplay|android ?auto|autokit|zjinnova"),
        PHONE(R.string.phone, "^(bt |bluetooth )?phone ");

        final int label;
        private final Pattern pattern;

        Role(int label, String pattern) {
            this.label = label;
            this.pattern = Pattern.compile(pattern);
        }
    }

    static final class App {
        final ComponentName component;
        final String label;
        final Drawable icon;

        App(ComponentName component, String label, Drawable icon) {
            this.component = component;
            this.label = label;
            this.icon = icon;
        }
    }

    private Apps() {}

    /** Every app that can be opened, by name. Reads each app's files, so not for the main thread. */
    static List<App> all(Context context) {
        PackageManager packages = context.getPackageManager();
        List<App> apps = new ArrayList<>();
        for (ResolveInfo info : packages.queryIntentActivities(launch(null), 0)) {
            if (info.activityInfo.packageName.equals(context.getPackageName())) continue;
            apps.add(new App(new ComponentName(info.activityInfo.packageName, info.activityInfo.name),
                    info.loadLabel(packages).toString(), info.loadIcon(packages)));
        }
        Collator byName = Collator.getInstance();
        apps.sort((a, b) -> byName.compare(a.label, b.label));
        return apps;
    }

    /** Fills roles nobody has chosen yet, but only where a single app fits: the unit has two ZLINK5, for example. */
    static void guess(Context context, List<App> apps) {
        for (Role role : Role.values()) {
            if (get(context, role) != null) continue;
            App match = null;
            int matches = 0;
            for (App app : apps) {
                if (!role.pattern.matcher((app.label + " " + app.component.getPackageName()).toLowerCase()).find()) continue;
                match = app;
                matches++;
            }
            if (matches == 1) set(context, role, match.component);
        }
    }

    static ComponentName get(Context context, Role role) {
        String saved = prefs(context).getString(role.name(), null);
        return saved == null ? null : ComponentName.unflattenFromString(saved);
    }

    static void set(Context context, Role role, ComponentName app) {
        prefs(context).edit().putString(role.name(), app.flattenToString()).apply();
    }

    static void open(Activity from, Role role) {
        ComponentName app = get(from, role);
        if (app == null) {
            from.startActivity(AppsActivity.choose(from, role).putExtra(AppsActivity.EXTRA_OPEN, true));
        } else {
            open(from, app);
        }
    }

    static void open(Activity from, ComponentName app) {
        try {
            from.startActivity(launch(app));
        } catch (ActivityNotFoundException | SecurityException e) {
            Toast.makeText(from, R.string.cannot_open, Toast.LENGTH_LONG).show();
        }
    }

    private static Intent launch(ComponentName app) {
        return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(app)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("apps", Context.MODE_PRIVATE);
    }
}
