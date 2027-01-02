package net.lipkau.binnacle.probe;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;

import net.lipkau.binnacle.shared.Crash;
import net.lipkau.binnacle.shared.DeviceKey;

/**
 * Hands this car's credential to the launcher and takes the launcher's crash reports. It answers no app that isn't signed
 * with Car Probe's own certificate. It checks that itself instead of declaring a signature permission: Android grants one only if the app declaring it was
 * installed first, and the launcher may be there before the Car Probe that has this provider.
 */
public final class DeviceKeyProvider extends ContentProvider {
    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        PackageManager packages = getContext().getPackageManager();
        // Usually one app. Android lets several share a user ID only if they have the same signature.
        String[] callers = packages.getPackagesForUid(Binder.getCallingUid());
        if (callers == null || packages.checkSignatures(callers[0], getContext().getPackageName()) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException("Only for apps signed with Car Probe's key");
        }
        Bundle answer = new Bundle();
        if (Crash.METHOD.equals(method) && extras != null) {
            answer.putBoolean(Crash.TAKEN, Crashes.take(getContext(), extras.getString(Crash.ID), extras.getString(Crash.TEXT)));
            return answer;
        }
        if (!DeviceKey.METHOD.equals(method)) return null;
        answer.putString(DeviceKey.METHOD, Prefs.get(getContext()).getString(Prefs.DEVICE_KEY, null));
        return answer;
    }

    @Override public boolean onCreate() { return true; }
    @Override public Cursor query(Uri uri, String[] columns, String where, String[] args, String order) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { return null; }
    @Override public int delete(Uri uri, String where, String[] args) { return 0; }
    @Override public int update(Uri uri, ContentValues values, String where, String[] args) { return 0; }
}
