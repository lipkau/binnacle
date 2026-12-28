package net.lipkau.binnacle.launcher;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Gets the answers of Android's installer. Not exported, so no other app can make Binnacle open a screen with it. */
public final class InstallReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent answer) {
        BinnacleApp.of(context).updates.onAnswer(answer);
    }
}
