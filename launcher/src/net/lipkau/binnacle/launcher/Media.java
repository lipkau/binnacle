package net.lipkau.binnacle.launcher;

import android.app.NotificationManager;
import android.content.ComponentName;
import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** What the radio and the other media apps report about themselves. */
final class Media {
    private final Context context;
    private final MediaSessionManager manager;
    private final ComponentName access;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final MediaSessionManager.OnActiveSessionsChangedListener listener = this::watch;
    private final MediaController.Callback callback = new MediaController.Callback() {
        @Override public void onPlaybackStateChanged(PlaybackState state) { onChange.run(); }
        @Override public void onMetadataChanged(MediaMetadata metadata) { onChange.run(); }
    };
    private List<MediaController> sessions = Collections.emptyList();
    private boolean started;
    Runnable onChange = () -> { };

    Media(Context context) {
        this.context = context;
        manager = context.getSystemService(MediaSessionManager.class);
        access = new ComponentName(context, MediaAccess.class);
    }

    boolean allowed() {
        return context.getSystemService(NotificationManager.class).isNotificationListenerAccessGranted(access);
    }

    void start() {
        if (started || !allowed()) return;
        try {
            manager.addOnActiveSessionsChangedListener(listener, access, handler);
            started = true;
            watch(manager.getActiveSessions(access));
        } catch (SecurityException e) {
            // Access was withdrawn in between. MediaAccess calls again once it is back.
            stop();
        }
    }

    void stop() {
        manager.removeOnActiveSessionsChangedListener(listener);
        started = false;
        watch(null);
    }

    private void watch(List<MediaController> active) {
        for (MediaController c : sessions) c.unregisterCallback(callback);
        sessions = new ArrayList<>();
        if (active != null) {
            for (MediaController c : active) {
                // Null when the app died just now. Android remembers the name once it is known, so later calls are safe.
                if (c.getPackageName() == null) continue;
                c.registerCallback(callback, handler);
                sessions.add(c);
            }
        }
        onChange.run();
    }

    /**
     * What to show, or null: whatever plays, the radio first, and otherwise the radio before a paused app. The Dynavin's
     * radio never tells Android that it plays, so what the unit says about it decides between apps that don't play. An app
     * that does play comes before it: the Dynavin home screen writes that text, and it can be old when that isn't running.
     */
    MediaController current(String radioPackage, Tuner tuner) {
        MediaController radio = null;
        MediaController playing = null;
        for (MediaController c : sessions) {
            if (radio == null && c.getPackageName().equals(radioPackage)) radio = c;
            if (playing == null && isPlaying(c)) playing = c;
        }
        if (radio != null && isPlaying(radio)) return radio;
        if (playing != null) return playing;
        if (tuner != null && tuner.band != null) return radio;
        if (radio != null && tuner == null) return radio;
        for (MediaController c : sessions) if (c != radio) return c;
        return null;
    }

    /** The media session of this app, or null. */
    MediaController session(String pkg) {
        for (MediaController c : sessions) if (c.getPackageName().equals(pkg)) return c;
        return null;
    }

    /** Null without one. */
    static CharSequence title(MediaController c) {
        MediaMetadata metadata = c.getMetadata();
        return metadata == null ? null : metadata.getDescription().getTitle();
    }

    static boolean isPlaying(MediaController c) {
        PlaybackState state = c.getPlaybackState();
        if (state == null) return false;
        switch (state.getState()) {
            case PlaybackState.STATE_PLAYING:
            case PlaybackState.STATE_BUFFERING:
            case PlaybackState.STATE_CONNECTING:
            case PlaybackState.STATE_SKIPPING_TO_NEXT:
            case PlaybackState.STATE_SKIPPING_TO_PREVIOUS:
            case PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM:
                return true;
            default:
                return false;
        }
    }

    static boolean can(MediaController c, long action) {
        PlaybackState state = c.getPlaybackState();
        return state != null && (state.getActions() & action) != 0;
    }
}
