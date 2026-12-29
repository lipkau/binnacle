package net.lipkau.binnacle.shared;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;

/** How the launcher gets the credential Car Probe got from connecting the car, so that nobody has to connect it twice. */
public final class DeviceKey {
    /** The authority of Car Probe's DeviceKeyProvider, as its manifest declares it. */
    public static final Uri PROVIDER = Uri.parse("content://net.lipkau.binnacle.probe.devicekey");
    /** The provider's only method, and the name of the key in its answer. */
    public static final String METHOD = "device_key";

    private DeviceKey() {}

    /** The credential, or null without one: Car Probe is missing, too old to share it, or not connected. */
    public static String fromCarProbe(Context c) {
        try {
            Bundle answer = c.getContentResolver().call(PROVIDER, METHOD, null, null);
            return answer == null ? null : answer.getString(METHOD);
        } catch (IllegalArgumentException | SecurityException e) {
            return null;
        }
    }
}
