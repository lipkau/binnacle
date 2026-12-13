package net.lipkau.binnacle.probe;

import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.os.Bundle;

import java.lang.reflect.Array;
import java.util.TreeSet;

/** Turns intents and bundles into short, redacted text. */
final class Dump {
    private static final int MAX_VALUE = 300;

    private Dump() {}

    static String intent(Intent i) {
        StringBuilder s = new StringBuilder(String.valueOf(i.getAction()));
        if (i.getDataString() != null) s.append(" data=").append(Redact.text(i.getDataString()));
        if (i.getPackage() != null) s.append(" pkg=").append(i.getPackage());
        String extras = bundle(safeExtras(i), 0);
        if (!extras.isEmpty()) s.append(" ").append(extras);
        return s.toString();
    }

    private static Bundle safeExtras(Intent i) {
        try {
            return i.getExtras();
        } catch (Throwable t) {
            return null;
        }
    }

    static String bundle(Bundle b, int depth) {
        if (b == null) return "";
        try {
            StringBuilder s = new StringBuilder("{");
            for (String key : new TreeSet<>(b.keySet())) {
                if (s.length() > 1) s.append(", ");
                s.append(key).append('=').append(valueFor(b, key, depth));
            }
            return s.append('}').toString();
        } catch (Throwable t) {
            return "{unreadable: " + t.getClass().getSimpleName() + "}";
        }
    }

    private static String valueFor(Bundle b, String key, int depth) {
        if (Redact.sensitiveKey(key) || Redact.locationKey(key)) return "<redacted>";
        try {
            return value(b.get(key), depth);
        } catch (Throwable t) {
            return "<unreadable>";
        }
    }

    static String value(Object v, int depth) {
        if (v == null) return "null";
        if (v instanceof Bundle) return depth >= 2 ? "{...}" : bundle((Bundle) v, depth + 1);
        if (v instanceof android.location.Location) return "<position>";
        if (v instanceof BluetoothDevice) return device((BluetoothDevice) v);
        String text;
        if (v.getClass().isArray()) {
            StringBuilder s = new StringBuilder("[");
            int n = Math.min(Array.getLength(v), 32);
            for (int i = 0; i < n; i++) s.append(i == 0 ? "" : ",").append(Array.get(v, i));
            text = s.append(']').toString();
        } else {
            text = String.valueOf(v);
        }
        text = Redact.text(text);
        return text.length() > MAX_VALUE ? text.substring(0, MAX_VALUE) + "..." : text;
    }

    static String device(BluetoothDevice d) {
        String name;
        try {
            name = d.getName();
        } catch (SecurityException e) {
            name = "<no permission>";
        }
        return "'" + name + "' " + Redact.mac(d.getAddress());
    }
}
