package net.lipkau.binnacle.probe;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.AudioRecordingConfiguration;
import android.media.session.MediaController;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiManager;
import android.net.wifi.p2p.WifiP2pManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.util.SparseArray;
import android.view.KeyEvent;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/** Records what happens on the unit while other apps are in front. It observes, and only acts on a test button. */
public final class RecorderService extends Service {
    static final String WHY_BOOT = "boot";
    static final String WHY_USER = "user";
    static final String WHY_LISTENER = "notification access came back";
    static volatile RecorderService instance;

    private static final String EXTRA_WHY = "why";
    private static final String CHANNEL = "recording";
    private static final int NOTIFICATION_ID = 1;
    private static final int STOPPED_ID = 2;
    private static final long POLL_MS = 2000;
    private static final long BOOT_LOOKBACK_MS = 10 * 60 * 1000;
    private static final int ACTIONS_PER_RECEIVER = 200;
    private static final String BUTTON_PREFIX = "dynavin.intent.action.";
    private static final String BUTTON_ACTION = BUTTON_PREFIX + "KeyEvent";
    private static final String ZLINK_STATUS = "com.zjinnova.zlink";
    /** Broadcasts seen on the unit. Listened for even before a scan. */
    private static final List<String> KNOWN_ACTIONS = java.util.Arrays.asList(BUTTON_ACTION, BUTTON_ACTION + "_Simulator",
            BUTTON_PREFIX + "REVERSE_ON", BUTTON_PREFIX + "REVERSE_OFF", ZLINK_STATUS);
    /** AOSP's BluetoothHeadsetClient, which the SDK hides. */
    private static final String CALL_CHANGED = "android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED";
    private static final int[] PROFILES = {1, 2, 4, 5, 11, 12, 16, 17, 18};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<BroadcastReceiver> receivers = new ArrayList<>();
    private final List<BroadcastReceiver> vendorReceivers = new ArrayList<>();
    private volatile Runnable pendingLaunch;
    private volatile Drive drive;
    private final Runnable driveLimit = () -> endDrive("2 hour limit");
    private final SparseArray<BluetoothProfile> proxies = new SparseArray<>();
    private final SparseArray<String> profileState = new SparseArray<>();
    private MediaWatcher media;
    private SettingsWatch settings;
    private AudioManager audio;
    private AudioManager.AudioPlaybackCallback playbackCallback;
    private AudioDeviceCallback deviceCallback;
    private AudioManager.AudioRecordingCallback recordingCallback;
    private AudioManager.OnModeChangedListener modeListener;
    private String lastRecording = "";
    private ConnectivityManager.NetworkCallback networkCallback;
    private android.hardware.camera2.CameraManager.AvailabilityCallback cameraCallback;
    private long lastUsage;
    private String lastInterfaces = "";
    private String lastUsb = "";
    private String lastPlayback = "";
    private boolean bluetoothReady;
    private long lastBeat;
    private String lastCall = "";

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            safe("usage", RecorderService.this::pollUsage);
            safe("interfaces", RecorderService.this::pollInterfaces);
            safe("usb", RecorderService.this::pollUsb);
            safe("bluetooth", RecorderService.this::pollBluetooth);
            safe("calls", RecorderService.this::pollCalls);
            safe("media", media::attach);
            if (SystemClock.elapsedRealtime() - lastBeat >= Interruption.BEAT_MS) {
                lastBeat = SystemClock.elapsedRealtime();
                Interruption.beat(RecorderService.this);
            }
            handler.postDelayed(this, POLL_MS);
        }
    };

    static void start(Context context, String why) {
        context.startForegroundService(new Intent(context, RecorderService.class).putExtra(EXTRA_WHY, why));
    }

    /** Goes on with a recording that the owner didn't stop. Android may refuse that in the background. */
    static void resume(Context context, String why) {
        if (!Prefs.get(context).getBoolean(Prefs.RECORDING, false)) return;
        try {
            start(context, why);
        } catch (RuntimeException e) {
            refused(context, why, e);
        }
    }

    /** Says in the report and on the screen that nothing is recorded until the owner opens Car Probe. */
    private static void refused(Context context, String why, RuntimeException e) {
        Report.event("REC", "Android did not let the recording go on (" + why + "): " + e);
        context.getSystemService(NotificationManager.class).notify(STOPPED_ID, notification(context, "Car Probe stopped recording", "Tap to go on")
                .setAutoCancel(true).build());
    }

    @Override
    public void onCreate() {
        super.onCreate();
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIFICATION_ID, notification());
            }
        } catch (IllegalStateException e) {
            // Android restarted the service by itself, but doesn't let it run from the background.
            refused(this, "restart", e);
            stopSelf();
            return;
        }
        instance = this;
        getSystemService(NotificationManager.class).cancel(STOPPED_ID);
        safe("interruption", () -> Interruption.check(this));
        lastBeat = SystemClock.elapsedRealtime();
        audio = getSystemService(AudioManager.class);
        media = new MediaWatcher(this, handler);
        settings = new SettingsWatch(this);
        lastUsage = System.currentTimeMillis() - 60_000;
        safe("system receiver", this::registerSystemReceivers);
        safe("vendor receiver", this::registerVendorReceivers);
        safe("settings", settings::start);
        safe("audio", this::registerAudio);
        safe("network", this::registerNetwork);
        safe("camera", () -> cameraCallback = Cameras.watch(this, handler));
        handler.post(poll);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (instance != this) return START_NOT_STICKY;
        String why = intent == null ? "restart" : intent.getStringExtra(EXTRA_WHY);
        Report.event("REC", "recording started: " + why + " uptime=" + SystemClock.elapsedRealtime() / 1000 + "s");
        if (WHY_BOOT.equals(why)) lastUsage = System.currentTimeMillis() - BOOT_LOOKBACK_MS;
        return START_STICKY;
    }

    /**
     * Starts recording a drive. Must be called while Car Probe is on screen: only then does Android allow GPS to keep
     * running behind other apps. Returns null, or why it did not start.
     */
    String startDrive(String onScreen) {
        if (drive != null && drive.running()) return "Already recording";
        boolean useGps = Drive.hasGps(this);
        if (useGps && !Perms.location(this)) return "Allow precise location first";
        if (useGps && !Drive.gpsOn(this)) return "Turn on location on the unit first";
        // From here on only numbers are recorded, until the user says the car is parked.
        if (!Prefs.get(this).edit().putBoolean(Prefs.DRIVE_OPEN, true).commit()) return "Could not save; the unit may be low on storage";
        Report.setDriving(true);
        try {
            if (useGps && Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification(),
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            } else if (useGps) {
                startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            }
            Drive d = new Drive(this);
            d.start(onScreen);
            drive = d;
            handler.postDelayed(driveLimit, Drive.MAX_MS);
            return null;
        } catch (Throwable t) {
            Prefs.get(this).edit().putBoolean(Prefs.DRIVE_OPEN, false).commit();
            Report.setDriving(false);
            Report.error("start drive", t);
            return "Could not start: " + t;
        }
    }

    boolean driveRunning() {
        Drive d = drive;
        return d != null && d.running();
    }

    boolean driveMoving() {
        Drive d = drive;
        return d != null && d.moving();
    }

    /** Stops collecting. The numbers-only mode stays on until the user says the car is parked. */
    void endDrive(String why) {
        handler.removeCallbacks(driveLimit);
        Drive d = drive;
        if (d == null || !d.running()) return;
        d.stop(why);
        if (Build.VERSION.SDK_INT >= 34) {
            safe("drop location type", () -> startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE));
        }
    }

    @Override
    public void onDestroy() {
        if (instance != this) {
            super.onDestroy();
            return;
        }
        Drive d = drive;
        if (d != null) d.stop("recording stopped");
        handler.removeCallbacksAndMessages(null);
        for (BroadcastReceiver r : receivers) safe("unregister", () -> unregisterReceiver(r));
        receivers.clear();
        unregisterVendorReceivers();
        safe("media", media::detach);
        safe("settings", settings::stop);
        if (playbackCallback != null) safe("audio", () -> audio.unregisterAudioPlaybackCallback(playbackCallback));
        if (deviceCallback != null) safe("audio", () -> audio.unregisterAudioDeviceCallback(deviceCallback));
        if (recordingCallback != null) safe("audio", () -> audio.unregisterAudioRecordingCallback(recordingCallback));
        if (modeListener != null && Build.VERSION.SDK_INT >= 31) safe("audio", () -> audio.removeOnModeChangedListener(modeListener));
        if (networkCallback != null) safe("network", () -> getSystemService(ConnectivityManager.class).unregisterNetworkCallback(networkCallback));
        if (cameraCallback != null) {
            safe("camera", () -> getSystemService(android.hardware.camera2.CameraManager.class).unregisterAvailabilityCallback(cameraCallback));
        }
        BluetoothAdapter adapter = adapter();
        for (int i = 0; adapter != null && i < proxies.size(); i++) {
            int key = proxies.keyAt(i);
            BluetoothProfile proxy = proxies.valueAt(i);
            safe("bluetooth", () -> adapter.closeProfileProxy(key, proxy));
        }
        InternetTest.stop("recording stopped");
        Report.event("REC", "recording stopped");
        instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    void onNotificationAccess() {
        handler.post(() -> safe("media", media::attach));
    }

    boolean watchingMedia() {
        return media.isAttached();
    }

    String mediaSnapshot() {
        return media.snapshot();
    }

    RadioSample radioSample(String radioPackage) {
        if (radioPackage == null) return new RadioSample("Pick the radio app in step 2.", null);
        if (!Perms.notificationAccess(this)) return new RadioSample("Allow notification access in step 1.", null);
        if (!media.isAttached()) return new RadioSample("Waiting for media access. Try again shortly.", null);
        try {
            MediaController radio = media.pick(radioPackage);
            if (radio == null) return new RadioSample("No active session for the selected radio app.", null);
            return RadioSample.read(radio.getMetadata());
        } catch (RuntimeException e) {
            return new RadioSample("Could not read the radio session.", null);
        }
    }

    String sessionSummary(String radioPackage) {
        MediaController c = media.pick(radioPackage);
        return c == null ? null : c.getPackageName();
    }

    String setting(String key) {
        return settings.value(key);
    }

    String otherSessions() {
        return media.activePackages();
    }

    /** Sends one radio command for the control tests and returns what was attempted. */
    String runTransport(String command, String radioPackage) {
        Report.event("TEST", "radio command: " + command);
        try {
            String result = transport(command, radioPackage);
            Report.event("TEST", "radio command " + command + ": " + result);
            return result;
        } catch (Throwable t) {
            Report.error("radio command " + command, t);
            return "Failed: " + t;
        }
    }

    private String transport(String command, String radioPackage) {
        switch (command) {
            case "key_next":
                return mediaKey(KeyEvent.KEYCODE_MEDIA_NEXT);
            case "key_prev":
                return mediaKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS);
            default:
                break;
        }
        // Without notification access Android hides every media session, so "no session" would be wrong.
        if (!Perms.notificationAccess(this)) return "Not sent: notification access is missing (step 1)";
        MediaController c = media.pick(radioPackage);
        if (c == null) return "Not sent: the radio app has no media session (active: " + media.activePackages() + ")";
        MediaController.TransportControls controls = c.getTransportControls();
        switch (command) {
            case "session_next":
                controls.skipToNext();
                return "Sent to " + c.getPackageName();
            case "session_prev":
                controls.skipToPrevious();
                return "Sent to " + c.getPackageName();
            default:
                return directTune(c, controls);
        }
    }

    private String directTune(MediaController c, MediaController.TransportControls controls) {
        List<MediaSession.QueueItem> queue = c.getQueue();
        PlaybackState state = c.getPlaybackState();
        long active = state == null ? -1 : state.getActiveQueueItemId();
        if (queue != null) {
            for (MediaSession.QueueItem item : queue) {
                if (item.getQueueId() == active) continue;
                controls.skipToQueueItem(item.getQueueId());
                return "Asked for: " + item.getDescription().getTitle();
            }
        }
        String mediaId = MediaBrowse.playableFor(c.getPackageName());
        if (mediaId != null) {
            controls.playFromMediaId(mediaId, null);
            return "Asked for station ID " + mediaId;
        }
        return "The radio did not offer a station list";
    }

    private String mediaKey(int code) {
        long now = SystemClock.uptimeMillis();
        audio.dispatchMediaKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0));
        audio.dispatchMediaKeyEvent(new KeyEvent(now, now + 50, KeyEvent.ACTION_UP, code, 0));
        return "Media key sent";
    }

    /** Exported services of a package that this app may reach. */
    /** Opens an app after a delay, unless cancelled because Car Probe came back to the front first. */
    void launchLater(String pkg, long delayMs) {
        cancelLaunch();
        Report.event("TEST", "background launch of " + pkg + " in " + delayMs + "ms (Car Probe is hidden now)");
        pendingLaunch = () -> safe("background launch", () -> {
            pendingLaunch = null;
            Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
            if (intent == null) {
                Report.event("TEST", "background launch: no launch intent for " + pkg);
                return;
            }
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            Report.event("TEST", "background launch requested for " + pkg + "; whether it appeared shows in the next foreground change");
        });
        handler.postDelayed(pendingLaunch, delayMs);
    }

    /** Returns true if a launch was still waiting. */
    boolean cancelLaunch() {
        Runnable pending = pendingLaunch;
        if (pending == null) return false;
        handler.removeCallbacks(pending);
        pendingLaunch = null;
        Report.event("TEST", "background launch cancelled: Car Probe came back first");
        return true;
    }

    private void registerSystemReceivers() {
        IntentFilter f = new IntentFilter();
        String[] actions = {
                Intent.ACTION_SCREEN_ON, Intent.ACTION_SCREEN_OFF, Intent.ACTION_USER_PRESENT, Intent.ACTION_SHUTDOWN,
                Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_CONFIGURATION_CHANGED,
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_HEADSET_PLUG,
                AudioManager.ACTION_AUDIO_BECOMING_NOISY, "android.media.VOLUME_CHANGED_ACTION", "android.media.STREAM_MUTE_CHANGED_ACTION",
                BluetoothAdapter.ACTION_STATE_CHANGED, BluetoothAdapter.ACTION_CONNECTION_STATE_CHANGED,
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECT_REQUESTED,
                BluetoothDevice.ACTION_BOND_STATE_CHANGED, BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED, BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED,
                BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED, BluetoothHeadset.ACTION_AUDIO_STATE_CHANGED,
                "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED",
                "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED",
                // The phone's signal bars and battery as the unit gets them over Bluetooth, for the launcher's top bar.
                "android.bluetooth.headsetclient.profile.action.AG_EVENT",
                "android.bluetooth.device.action.BATTERY_LEVEL_CHANGED",
                // Call audio: whether a call uses wideband speech, and when the microphone is muted.
                "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED",
                AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED, AudioManager.ACTION_MICROPHONE_MUTE_CHANGED,
                "android.bluetooth.avrcp-controller.profile.action.CONNECTION_STATE_CHANGED",
                UsbManager.ACTION_USB_DEVICE_ATTACHED, UsbManager.ACTION_USB_DEVICE_DETACHED,
                UsbManager.ACTION_USB_ACCESSORY_ATTACHED, UsbManager.ACTION_USB_ACCESSORY_DETACHED, "android.hardware.usb.action.USB_STATE",
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION, WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION,
                WifiManager.WIFI_STATE_CHANGED_ACTION, "android.net.wifi.WIFI_AP_STATE_CHANGED",
        };
        for (String action : actions) f.addAction(action);
        receivers.add(register("SYSTEM", f));

        // The moment a call changes, to match it with the last button. The polled audio mode is up to a few seconds late.
        IntentFilter calls = new IntentFilter(CALL_CHANGED);
        calls.addAction(android.telephony.TelephonyManager.ACTION_PHONE_STATE_CHANGED);
        receivers.add(register("CALL", calls));

        IntentFilter storage = new IntentFilter();
        storage.addAction(Intent.ACTION_MEDIA_MOUNTED);
        storage.addAction(Intent.ACTION_MEDIA_UNMOUNTED);
        storage.addAction(Intent.ACTION_MEDIA_REMOVED);
        storage.addDataScheme("file");
        receivers.add(register("STORAGE", storage));
    }

    /** Listens for the vendor broadcast names found in the system scan. */
    private void registerVendorReceivers() throws Exception {
        unregisterVendorReceivers();
        File file = new File(Report.dir(), Scan.ACTIONS_FILE);
        TreeSet<String> actions = new TreeSet<>(KNOWN_ACTIONS);
        if (file.exists()) actions.addAll(Files.readAllLines(file.toPath(), StandardCharsets.UTF_8));
        IntentFilter filter = new IntentFilter();
        int inFilter = 0;
        for (String action : actions) {
            if (action.isEmpty()) continue;
            filter.addAction(action);
            if (++inFilter == ACTIONS_PER_RECEIVER) {
                vendorReceivers.add(register("VENDOR", filter));
                filter = new IntentFilter();
                inFilter = 0;
            }
        }
        if (inFilter > 0) vendorReceivers.add(register("VENDOR", filter));
        Report.event("REC", "listening for " + actions.size() + " vendor broadcast names");
    }

    /** Picks up vendor broadcast names from a scan that finished after recording began. */
    void reloadVendorReceivers() {
        handler.post(() -> safe("vendor receiver", this::registerVendorReceivers));
    }

    private void unregisterVendorReceivers() {
        for (BroadcastReceiver r : vendorReceivers) safe("unregister", () -> unregisterReceiver(r));
        vendorReceivers.clear();
    }

    private BroadcastReceiver register(String category, IntentFilter filter) {
        BroadcastReceiver receiver = new BroadcastReceiver() {
            /** Other apps decide what is in a broadcast, and one that can't be read must not end the recording. */
            @Override public void onReceive(Context context, Intent intent) {
                safe("broadcast " + intent.getAction(), () -> received(intent));
            }

            private void received(Intent intent) {
                if (ZLINK_STATUS.equals(intent.getAction())) safe("z-link status", () -> InternetTest.zlink(intent.getStringExtra("status")));
                if (Report.driving()) {
                    Drive d = drive;
                    if (d != null && "VENDOR".equals(category)) d.broadcast(intent);
                    return;
                }
                String action = String.valueOf(intent.getAction());
                if (CALL_CHANGED.equals(action)) {
                    // The call itself is of a class that only Android's Bluetooth app has, so reading it throws.
                    Report.event(category, "bluetooth call changed, " + Buttons.justBefore());
                    pollCalls();
                    return;
                }
                String text = Dump.intent(intent);
                Report.event(category, text);
                if (action.startsWith(BUTTON_ACTION)) Buttons.heard(text.substring(BUTTON_PREFIX.length()));
            }
        };
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(receiver, filter);
        }
        return receiver;
    }

    private void registerAudio() {
        playbackCallback = new AudioManager.AudioPlaybackCallback() {
            @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs) {
                StringBuilder s = new StringBuilder();
                for (AudioPlaybackConfiguration c : configs) {
                    s.append("[usage=").append(c.getAudioAttributes().getUsage()).append(" content=")
                            .append(c.getAudioAttributes().getContentType());
                    AudioDeviceInfo device = Build.VERSION.SDK_INT >= 33 ? c.getAudioDeviceInfo() : null;
                    if (device != null) s.append(" output=").append(device.getType());
                    s.append("] ");
                }
                String now = s.toString();
                if (now.equals(lastPlayback)) return;
                lastPlayback = now;
                Report.event("AUDIO", "android playback: " + (now.isEmpty() ? "none" : now));
            }
        };
        audio.registerAudioPlaybackCallback(playbackCallback, handler);
        deviceCallback = new AudioDeviceCallback() {
            @Override public void onAudioDevicesAdded(AudioDeviceInfo[] devices) { logDevices("added", devices); }
            @Override public void onAudioDevicesRemoved(AudioDeviceInfo[] devices) { logDevices("removed", devices); }
        };
        audio.registerAudioDeviceCallback(deviceCallback, handler);
        // Which microphone a call or Android Auto's voice control records from. If a call shows no recording at all,
        // the Bluetooth chip handles call audio outside Android, and no app can change how calls sound.
        recordingCallback = new AudioManager.AudioRecordingCallback() {
            @Override public void onRecordingConfigChanged(List<AudioRecordingConfiguration> configs) {
                String now = Audio.recordings(configs);
                if (now.equals(lastRecording)) return;
                lastRecording = now;
                Report.event("AUDIO", now);
            }
        };
        audio.registerAudioRecordingCallback(recordingCallback, handler);
        if (Build.VERSION.SDK_INT >= 31) {
            modeListener = mode -> {
                AudioDeviceInfo comm = audio.getCommunicationDevice();
                Report.event("AUDIO", "mode " + mode + ", communication device " + (comm == null ? "none" : Audio.device(comm)));
            };
            audio.addOnModeChangedListener(command -> handler.post(command), modeListener);
        }
    }

    private void logDevices(String what, AudioDeviceInfo[] devices) {
        for (AudioDeviceInfo d : devices) {
            Report.event("AUDIO", "device " + what + " type=" + d.getType() + " name=" + d.getProductName() + " sink=" + d.isSink());
        }
    }

    private void registerNetwork() {
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override public void onAvailable(Network network) { Report.event("NET", "available " + network); }
            @Override public void onLost(Network network) { Report.event("NET", "lost " + network); }
            @Override public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                Report.event("NET", network + " wifi=" + caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                        + " usb=" + caps.hasTransport(NetworkCapabilities.TRANSPORT_USB)
                        + " bluetooth=" + caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH)
                        + " ethernet=" + caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
            }
            @Override public void onLinkPropertiesChanged(Network network, LinkProperties link) {
                Report.event("NET", network + " interface=" + link.getInterfaceName());
            }
        };
        getSystemService(ConnectivityManager.class)
                .registerNetworkCallback(new NetworkRequest.Builder().clearCapabilities().build(), networkCallback);
    }

    private void pollUsage() {
        if (!Perms.usageAccess(this)) return;
        long now = System.currentTimeMillis();
        UsageEvents events = getSystemService(UsageStatsManager.class).queryEvents(lastUsage, now);
        UsageEvents.Event e = new UsageEvents.Event();
        long newest = lastUsage;
        while (events.getNextEvent(e)) {
            if (e.getTimeStamp() <= lastUsage) continue;
            String name = usageName(e.getEventType());
            if (name != null) Report.eventAt(e.getTimeStamp(), "APP", name + " " + e.getPackageName() + "/" + e.getClassName());
            newest = Math.max(newest, e.getTimeStamp());
        }
        lastUsage = newest;
    }

    private static String usageName(int type) {
        switch (type) {
            case UsageEvents.Event.ACTIVITY_RESUMED: return "resumed";
            case UsageEvents.Event.ACTIVITY_PAUSED: return "paused";
            case UsageEvents.Event.FOREGROUND_SERVICE_START: return "service-start";
            case UsageEvents.Event.FOREGROUND_SERVICE_STOP: return "service-stop";
            case UsageEvents.Event.SCREEN_INTERACTIVE: return "screen-on";
            case UsageEvents.Event.SCREEN_NON_INTERACTIVE: return "screen-off";
            case UsageEvents.Event.DEVICE_SHUTDOWN: return "device-shutdown";
            case UsageEvents.Event.DEVICE_STARTUP: return "device-startup";
            default: return null;
        }
    }

    private void pollInterfaces() {
        String now = Scan.interfaces();
        if (now.equals(lastInterfaces)) return;
        lastInterfaces = now;
        Report.event("NET", "interfaces " + now);
    }

    private void pollUsb() {
        TreeSet<String> devices = new TreeSet<>();
        for (UsbDevice d : getSystemService(UsbManager.class).getDeviceList().values()) devices.add(Scan.usb(d));
        String now = devices.toString();
        if (now.equals(lastUsb)) return;
        lastUsb = now;
        Report.event("USB", "devices " + now);
    }

    private BluetoothAdapter adapter() {
        BluetoothManager manager = getSystemService(BluetoothManager.class);
        return manager == null ? null : manager.getAdapter();
    }

    /** Audio mode shows a call without any permission; Telecom shows whether Android's own call system knows about it. */
    private void pollCalls() {
        int mode = audio.getMode();
        String now = "audio mode " + (mode == AudioManager.MODE_RINGTONE ? "RINGING" : mode == AudioManager.MODE_IN_CALL ? "IN_CALL"
                : mode == AudioManager.MODE_IN_COMMUNICATION ? "IN_COMMUNICATION" : mode == AudioManager.MODE_NORMAL ? "NORMAL" : String.valueOf(mode));
        if (!Perms.phoneState(this)) {
            now += ", android call system: no phone permission";
        } else {
            try {
                android.telecom.TelecomManager telecom = getSystemService(android.telecom.TelecomManager.class);
                // isInManagedCall is the one that matters: only managed calls are handed to a replacement phone app.
                now += telecom == null ? ", no android call system"
                        : ", android call system in call=" + telecom.isInCall() + " managed=" + telecom.isInManagedCall();
            } catch (RuntimeException e) {
                now += ", android call system unreadable: " + e.getClass().getSimpleName();
            }
        }
        if (now.equals(lastCall)) return;
        lastCall = now;
        Report.event("CALL", now);
    }

    private void pollBluetooth() {
        if (!Perms.bluetooth(this)) return;
        BluetoothAdapter adapter = adapter();
        if (adapter == null) return;
        if (!bluetoothReady) {
            bluetoothReady = true;
            for (int profile : PROFILES) {
                boolean supported = adapter.getProfileProxy(this, new BluetoothProfile.ServiceListener() {
                    @Override public void onServiceConnected(int p, BluetoothProfile proxy) { proxies.put(p, proxy); }
                    @Override public void onServiceDisconnected(int p) { proxies.remove(p); }
                }, profile);
                Report.event("BT", "profile " + profile + " available=" + supported);
            }
        }
        for (int i = 0; i < proxies.size(); i++) {
            int profile = proxies.keyAt(i);
            StringBuilder s = new StringBuilder();
            for (BluetoothDevice d : proxies.valueAt(i).getConnectedDevices()) s.append(Dump.device(d)).append(' ');
            String now = s.toString();
            if (now.equals(profileState.get(profile, ""))) continue;
            profileState.put(profile, now);
            Report.event("BT", "profile " + profile + " connected: " + (now.isEmpty() ? "none" : now));
        }
    }

    private Notification notification() {
        return notification(this, "Car Probe is recording", "Tap to return to the test").setOngoing(true).build();
    }

    private static Notification.Builder notification(Context context, String title, String text) {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW);
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
        PendingIntent open = PendingIntent.getActivity(context, 0, new Intent(context, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_probe)
                .setContentTitle(title)
                .setContentText(text)
                .setContentIntent(open);
    }

    private interface Action {
        void run() throws Exception;
    }

    private static void safe(String where, Action action) {
        try {
            action.run();
        } catch (Throwable t) {
            Report.error("recorder: " + where, t);
        }
    }
}
