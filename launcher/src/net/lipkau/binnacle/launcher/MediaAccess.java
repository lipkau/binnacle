package net.lipkau.binnacle.launcher;

import android.service.notification.NotificationListenerService;

/** Android shows media sessions only to an app with a notification listener. This one ignores the notifications. */
public final class MediaAccess extends NotificationListenerService {
    @Override
    public void onListenerConnected() {
        BinnacleApp.of(this).media.start();
    }

    @Override
    public void onListenerDisconnected() {
        BinnacleApp.of(this).media.stop();
    }
}
