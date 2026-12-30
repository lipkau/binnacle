package net.lipkau.binnacle.probe;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Gets the answers of Android's installer. Not exported, so no other app can make Car Probe open a screen with it. */
public final class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent answer) {
        Updater updater = Updater.answered(answer);
        if (updater != null) updater.onAnswer(context, answer);
    }
}
