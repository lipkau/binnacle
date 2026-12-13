package net.lipkau.binnacle.probe;

import android.content.Context;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Bundle;
import android.os.Handler;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** Records what media apps tell Android about themselves. This is how the launcher would read the radio. */
final class MediaWatcher {
    private final Context context;
    private final Handler handler;
    private final MediaSessionManager manager;
    private final Map<MediaSession.Token, MediaController.Callback> callbacks = new HashMap<>();
    private final Map<MediaSession.Token, MediaController> controllers = new HashMap<>();
    private final Map<MediaSession.Token, String> lastState = new HashMap<>();
    private final MediaSessionManager.OnActiveSessionsChangedListener listener = this::update;
    private boolean attached;

    MediaWatcher(Context context, Handler handler) {
        this.context = context;
        this.handler = handler;
        this.manager = context.getSystemService(MediaSessionManager.class);
    }

    /** Safe to call repeatedly; does nothing until notification access has been granted. */
    void attach() {
        if (attached || !Perms.notificationAccess(context)) return;
        try {
            manager.addOnActiveSessionsChangedListener(listener, Scan.listenerComponent(context), handler);
            attached = true;
            Report.event("MEDIA", "watching media sessions");
            update(manager.getActiveSessions(Scan.listenerComponent(context)));
        } catch (SecurityException e) {
            Report.error("media attach", e);
        }
    }

    void detach() {
        if (attached) manager.removeOnActiveSessionsChangedListener(listener);
        attached = false;
        for (Map.Entry<MediaSession.Token, MediaController> e : controllers.entrySet()) {
            e.getValue().unregisterCallback(callbacks.get(e.getKey()));
        }
        controllers.clear();
        callbacks.clear();
    }

    boolean isAttached() {
        return attached;
    }

    private void update(List<MediaController> active) {
        List<MediaSession.Token> seen = new ArrayList<>();
        StringBuilder names = new StringBuilder();
        if (active != null) {
            for (MediaController c : active) {
                seen.add(c.getSessionToken());
                names.append(c.getPackageName()).append(' ');
                if (!controllers.containsKey(c.getSessionToken())) add(c);
            }
        }
        Report.event("MEDIA", "active sessions: " + names);
        for (MediaSession.Token token : new ArrayList<>(controllers.keySet())) {
            if (seen.contains(token)) continue;
            controllers.remove(token).unregisterCallback(callbacks.remove(token));
            lastState.remove(token);
        }
    }

    private void add(MediaController c) {
        MediaSession.Token token = c.getSessionToken();
        String pkg = c.getPackageName();
        MediaController.Callback callback = new MediaController.Callback() {
            @Override public void onPlaybackStateChanged(PlaybackState state) { logState(c); }
            @Override public void onMetadataChanged(MediaMetadata metadata) { Report.event("MEDIA", pkg + " metadata " + metadata(metadata)); }
            @Override public void onQueueChanged(List<MediaSession.QueueItem> queue) { Report.event("MEDIA", pkg + " queue " + queue(queue)); }
            @Override public void onQueueTitleChanged(CharSequence title) { Report.event("MEDIA", pkg + " queue title " + title); }
            @Override public void onExtrasChanged(Bundle extras) { Report.event("MEDIA", pkg + " extras " + Dump.bundle(extras, 0)); }
            @Override public void onSessionEvent(String event, Bundle extras) { Report.event("MEDIA", pkg + " event " + event + " " + Dump.bundle(extras, 0)); }
            @Override public void onSessionDestroyed() { Report.event("MEDIA", pkg + " session destroyed"); }
        };
        controllers.put(token, c);
        callbacks.put(token, callback);
        c.registerCallback(callback, handler);
        Report.event("MEDIA", "session " + describe(c));
        logState(c);
    }

    private void logState(MediaController c) {
        String state = state(c.getPlaybackState());
        if (state.equals(lastState.put(c.getSessionToken(), state))) return;
        Report.event("MEDIA", c.getPackageName() + " state " + state);
    }

    /** The session of exactly this app, so a command can never reach another media app by mistake. */
    MediaController pick(String radioPackage) {
        if (!attached || radioPackage == null) return null;
        for (MediaController c : active()) if (c.getPackageName().equals(radioPackage)) return c;
        return null;
    }

    /** Package names of all active sessions, for explaining why the radio was not found. */
    String activePackages() {
        StringBuilder s = new StringBuilder();
        for (MediaController c : active()) s.append(s.length() == 0 ? "" : ", ").append(c.getPackageName());
        return s.length() == 0 ? "none" : s.toString();
    }

    private List<MediaController> active() {
        try {
            List<MediaController> list = manager.getActiveSessions(Scan.listenerComponent(context));
            return list == null ? new ArrayList<>() : list;
        } catch (RuntimeException e) {
            Report.error("media sessions", e);
            return new ArrayList<>();
        }
    }

    String snapshot() {
        if (!attached) return "not watching (notification access missing)\n";
        StringBuilder s = new StringBuilder();
        for (MediaController c : active()) {
            try {
                s.append(describe(c)).append('\n');
            } catch (RuntimeException e) {
                s.append(c.getPackageName()).append(" unreadable: ").append(e).append('\n');
            }
        }
        return s.length() == 0 ? "no active sessions\n" : s.toString();
    }

    static String describe(MediaController c) {
        StringBuilder s = new StringBuilder(c.getPackageName());
        s.append(" tag=").append(c.getTag()).append(" flags=").append(c.getFlags()).append(" rating=").append(c.getRatingType());
        MediaController.PlaybackInfo info = c.getPlaybackInfo();
        if (info != null) {
            s.append(" playback=").append(info.getPlaybackType()).append(" volume=").append(info.getCurrentVolume()).append('/').append(info.getMaxVolume())
                    .append(" attrs=").append(info.getAudioAttributes());
        }
        if (c.getSessionActivity() != null) s.append(" activity=").append(c.getSessionActivity().getCreatorPackage());
        s.append(" state=").append(state(c.getPlaybackState()));
        s.append(" metadata=").append(metadata(c.getMetadata()));
        s.append(" queueTitle=").append(c.getQueueTitle()).append(" queue=").append(queue(c.getQueue()));
        s.append(" extras=").append(Dump.bundle(c.getExtras(), 0));
        return s.toString();
    }

    private static String state(PlaybackState p) {
        if (p == null) return "null";
        StringBuilder s = new StringBuilder("state=").append(p.getState()).append(" actions=0x").append(Long.toHexString(p.getActions()))
                .append(" activeQueueItem=").append(p.getActiveQueueItemId()).append(" error=").append(p.getErrorMessage());
        for (PlaybackState.CustomAction a : p.getCustomActions()) s.append(" custom=").append(a.getAction()).append('(').append(a.getName()).append(')');
        s.append(" extras=").append(Dump.bundle(p.getExtras(), 0));
        return s.toString();
    }

    private static String metadata(MediaMetadata m) {
        if (m == null) return "null";
        StringBuilder s = new StringBuilder("{");
        for (String key : new TreeSet<>(m.keySet())) {
            Object value;
            try {
                if (m.getBitmap(key) != null) {
                    value = "<image " + m.getBitmap(key).getWidth() + "x" + m.getBitmap(key).getHeight() + ">";
                } else if (m.getText(key) != null) {
                    value = Redact.text(m.getText(key).toString());
                } else {
                    value = m.getLong(key);
                }
            } catch (Throwable t) {
                value = "<unreadable>";
            }
            s.append(key).append('=').append(value).append("; ");
        }
        return s.append('}').toString();
    }

    private static String queue(List<MediaSession.QueueItem> queue) {
        if (queue == null) return "null";
        StringBuilder s = new StringBuilder(queue.size() + " items: ");
        for (int i = 0; i < Math.min(queue.size(), 40); i++) {
            MediaSession.QueueItem item = queue.get(i);
            s.append(item.getQueueId()).append('=').append(item.getDescription().getTitle()).append("; ");
        }
        return s.toString();
    }
}
