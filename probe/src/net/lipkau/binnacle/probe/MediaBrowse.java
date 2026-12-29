package net.lipkau.binnacle.probe;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.browse.MediaBrowser;
import android.os.Handler;
import android.os.Looper;
import android.service.media.MediaBrowserService;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Asks each media app for its station or track list, which is the standard way to tune directly. */
final class MediaBrowse {
    static final String FILE = "media-browse.txt";
    private static final long WINDOW_MS = 7000;
    private static final int MAX_ITEMS = 100;
    private static final int MAX_FOLDERS = 8;
    private static final Map<String, String> PLAYABLE = new ConcurrentHashMap<>();

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<ResolveInfo> services = new ArrayList<>();
    private final Runnable done;
    private int index;

    private MediaBrowse(Context context, Runnable done) {
        this.context = context.getApplicationContext();
        this.done = done;
    }

    static void run(Context context, Runnable done) {
        MediaBrowse browse = new MediaBrowse(context, done);
        Intent intent = new Intent(MediaBrowserService.SERVICE_INTERFACE);
        for (ResolveInfo r : context.getPackageManager().queryIntentServices(intent, PackageManager.MATCH_ALL)) {
            if (!context.getPackageName().equals(r.serviceInfo.packageName)) browse.services.add(r);
        }
        log("== Scan: " + browse.services.size() + " media browser services ==");
        browse.next();
    }

    /** The Bluetooth player's folder IDs contain the phone's address. */
    private static void log(String line) {
        Report.append(FILE, Redact.mac(line));
    }

    /** A station ID the app offered, for the direct-tuning test. */
    static String playableFor(String pkg) {
        return pkg == null ? null : PLAYABLE.get(pkg);
    }

    private void next() {
        if (index >= services.size()) {
            handler.post(done);
            return;
        }
        ResolveInfo r = services.get(index++);
        String pkg = r.serviceInfo.packageName;
        ComponentName component = new ComponentName(pkg, r.serviceInfo.name);
        log("\n" + component.flattenToShortString());
        MediaBrowser[] holder = new MediaBrowser[1];
        MediaBrowser.ConnectionCallback callback = new MediaBrowser.ConnectionCallback() {
            @Override public void onConnected() {
                String root = holder[0].getRoot();
                log("connected, root=" + root);
                try {
                    load(holder[0], pkg, root, 0);
                } catch (Throwable t) {
                    log("browse failed: " + t);
                }
            }
            @Override public void onConnectionFailed() {
                log("connection refused");
            }
            @Override public void onConnectionSuspended() {
                log("connection suspended");
            }
        };
        holder[0] = new MediaBrowser(context, component, callback, null);
        try {
            holder[0].connect();
        } catch (Throwable t) {
            log("connect failed: " + t);
        }
        handler.postDelayed(() -> {
            try {
                holder[0].disconnect();
            } catch (Throwable ignored) {
                // Already disconnected.
            }
            next();
        }, WINDOW_MS);
    }

    private void load(MediaBrowser browser, String pkg, String parent, int depth) {
        browser.subscribe(parent, new MediaBrowser.SubscriptionCallback() {
            @Override public void onChildrenLoaded(String id, List<MediaBrowser.MediaItem> children) {
                log("children of " + id + ": " + children.size());
                int folders = 0;
                for (int i = 0; i < Math.min(children.size(), MAX_ITEMS); i++) {
                    MediaBrowser.MediaItem item = children.get(i);
                    log("  " + item.getMediaId() + " title=" + item.getDescription().getTitle()
                            + " subtitle=" + item.getDescription().getSubtitle() + " playable=" + item.isPlayable()
                            + " browsable=" + item.isBrowsable());
                    if (item.isPlayable()) PLAYABLE.put(pkg, item.getMediaId());
                    if (item.isBrowsable() && depth < 2 && folders++ < MAX_FOLDERS) {
                        try {
                            load(browser, pkg, item.getMediaId(), depth + 1);
                        } catch (Throwable t) {
                            log("browse failed: " + t);
                        }
                    }
                }
            }
            @Override public void onError(String id) {
                log("error loading " + id);
            }
        });
    }
}
