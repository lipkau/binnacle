package net.lipkau.binnacle.launcher;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The phones connected for calls, with the signal and battery they send over Bluetooth hands-free. The names below are
 * from AOSP's BluetoothHeadsetClient, which the SDK hides. Whether the Dynavin sends them is still unknown.
 */
final class Phones {
    private static final int HEADSET_CLIENT = 16;
    private static final String PREFIX = "android.bluetooth.headsetclient.";
    static final String CONNECTION_CHANGED = PREFIX + "profile.action.CONNECTION_STATE_CHANGED";
    static final String AG_EVENT = PREFIX + "profile.action.AG_EVENT";
    static final String EXTRA_SERVICE = PREFIX + "extra.NETWORK_STATUS";
    static final String EXTRA_SIGNAL = PREFIX + "extra.NETWORK_SIGNAL_STRENGTH";
    static final String EXTRA_BATTERY = PREFIX + "extra.BATTERY_LEVEL";
    static final String BATTERY_CHANGED = "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED";
    static final String EXTRA_BATTERY_PERCENT = "android.bluetooth.device.extra.BATTERY_LEVEL";
    static final int STEPS = 5;
    static final int UNKNOWN = -1;

    static final class Phone {
        String name;
        private boolean service = true;
        private int strength = UNKNOWN;
        /** 0 to 100 in steps of 20 or finer, or UNKNOWN. */
        int battery = UNKNOWN;

        /** 0 to 5, or UNKNOWN. */
        int signal() {
            return service ? strength : 0;
        }
    }

    private final Context context;
    private final Map<String, Phone> connected = new LinkedHashMap<>();
    private boolean started;
    Runnable onChange = () -> { };

    private final BluetoothProfile.ServiceListener alreadyConnected = new BluetoothProfile.ServiceListener() {
        @Override public void onServiceConnected(int profile, BluetoothProfile proxy) {
            for (BluetoothDevice device : proxy.getConnectedDevices()) phone(device);
            onChange.run();
        }

        @Override public void onServiceDisconnected(int profile) {
            connected.clear();
            onChange.run();
        }
    };

    Phones(Context context) {
        this.context = context;
    }

    boolean allowed() {
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
    }

    List<Phone> list() {
        return new ArrayList<>(connected.values());
    }

    void start() {
        BluetoothAdapter adapter = context.getSystemService(BluetoothManager.class).getAdapter();
        if (started || adapter == null || !allowed()) return;
        started = true;
        IntentFilter filter = new IntentFilter(CONNECTION_CHANGED);
        filter.addAction(AG_EVENT);
        filter.addAction(BATTERY_CHANGED);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent intent) { receive(intent); }
        };
        // Exported, because the Bluetooth app sends these and it isn't part of the system process.
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
        try {
            adapter.getProfileProxy(context, alreadyConnected, HEADSET_CLIENT);
        } catch (SecurityException e) {
            // Android throws this too when it can't reach the profile. Phones then appear with their next event.
        }
    }

    private void receive(Intent intent) {
        BluetoothDevice device = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
        if (device == null) return;
        switch (String.valueOf(intent.getAction())) {
            case CONNECTION_CHANGED:
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED);
                if (state == BluetoothProfile.STATE_CONNECTED) phone(device);
                if (state == BluetoothProfile.STATE_DISCONNECTED) connected.remove(device.getAddress());
                break;
            case AG_EVENT:
                // An event carries only what changed.
                Phone phone = phone(device);
                phone.strength = within(intent.getIntExtra(EXTRA_SIGNAL, phone.strength), STEPS);
                phone.service = intent.getIntExtra(EXTRA_SERVICE, phone.service ? 1 : 0) != 0;
                int steps = within(intent.getIntExtra(EXTRA_BATTERY, UNKNOWN), STEPS);
                if (steps != UNKNOWN) phone.battery = steps * 100 / STEPS;
                break;
            case BATTERY_CHANGED:
                // Headphones and watches send this too.
                Phone known = connected.get(device.getAddress());
                if (known != null) known.battery = within(intent.getIntExtra(EXTRA_BATTERY_PERCENT, UNKNOWN), 100);
                break;
            default:
                return;
        }
        onChange.run();
    }

    private Phone phone(BluetoothDevice device) {
        Phone phone = connected.get(device.getAddress());
        if (phone == null) connected.put(device.getAddress(), phone = new Phone());
        phone.name = device.getAlias();
        return phone;
    }

    private static int within(int value, int max) {
        return value < 0 || value > max ? UNKNOWN : value;
    }
}
