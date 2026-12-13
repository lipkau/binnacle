package net.lipkau.binnacle.probe;

import android.app.Notification;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** Grants access to media sessions. Notification titles and texts are deliberately not recorded. */
public final class ProbeNotificationListener extends NotificationListenerService {
    @Override
    public void onListenerConnected() {
        Report.event("NOTIFY", "listener connected");
        RecorderService service = RecorderService.instance;
        if (service != null) service.onNotificationAccess();
    }

    @Override
    public void onNotificationPosted(StatusBarNotification sbn) {
        if (getPackageName().equals(sbn.getPackageName())) return;
        Notification n = sbn.getNotification();
        int actions = n.actions == null ? 0 : n.actions.length;
        Report.event("NOTIFY", "posted " + sbn.getPackageName() + " id=" + sbn.getId() + " category=" + n.category
                + " channel=" + n.getChannelId() + " ongoing=" + sbn.isOngoing()
                + " mediaSession=" + n.extras.containsKey(Notification.EXTRA_MEDIA_SESSION)
                + " actions=" + actions);
    }

    @Override
    public void onNotificationRemoved(StatusBarNotification sbn) {
        if (getPackageName().equals(sbn.getPackageName())) return;
        Report.event("NOTIFY", "removed " + sbn.getPackageName() + " id=" + sbn.getId());
    }
}
