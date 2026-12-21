package net.lipkau.binnacle.probe;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.media.MicrophoneInfo;
import android.os.Build;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Which microphones the unit has, which one calls and voice control use, and how each one sounds, as numbers. The
 * installer added a microphone because the car's own didn't work for voice control, and call quality is in question.
 */
final class Audio {
    static final String FILE = "microphones.txt";
    private static final Pattern CONFIG = Pattern.compile(
            "(?i)(audio_policy.*|audio_effects.*|mixer_paths.*|audio_platform_info.*|audio_device.*|.*mic.*|.*aec.*)\\.(xml|conf|cfg)");
    private static final String[] CONFIG_DIRS = {
            "/vendor/etc", "/vendor/etc/audio", "/odm/etc", "/odm/etc/audio", "/system/etc", "/product/etc", "/system_ext/etc"};
    private static final int MAX_CONFIG_BYTES = 512 * 1024;
    private static final int MAX_CONFIG_TOTAL = 4 * 1024 * 1024;
    /** Per microphone: stay quiet, speak, tap the added microphone. */
    static final String[] PHASES = {"quiet", "speech", "tap"};
    static final int PHASE_SECONDS = 5;

    /** Shown live while the level test runs. */
    static volatile String testStatus = "";
    private static volatile boolean testing;

    private Audio() {}

    /** The inputs Android offers apps and the microphones it describes. */
    static String inputs(Context c) {
        AudioManager audio = c.getSystemService(AudioManager.class);
        StringBuilder s = new StringBuilder("== Inputs ==\n");
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) s.append(device(d)).append('\n');
        s.append("\n== Microphones ==\n");
        try {
            for (MicrophoneInfo m : audio.getMicrophones()) {
                s.append(String.format(Locale.ROOT,
                        "id=%d type=%s address=%s description=%s location=%s group=%d index=%d directionality=%s "
                                + "sensitivity_dbfs=%s max_spl=%s min_spl=%s position=%s orientation=%s response_points=%d channels=%d%n",
                        m.getId(), typeName(m.getType()), Redact.text(String.valueOf(m.getAddress())), Redact.text(String.valueOf(m.getDescription())),
                        location(m.getLocation()), m.getGroup(), m.getIndexInTheGroup(), directionality(m.getDirectionality()),
                        number(m.getSensitivity(), MicrophoneInfo.SENSITIVITY_UNKNOWN), number(m.getMaxSpl(), MicrophoneInfo.SPL_UNKNOWN),
                        number(m.getMinSpl(), MicrophoneInfo.SPL_UNKNOWN), coordinate(m.getPosition()), coordinate(m.getOrientation()),
                        m.getFrequencyResponse().size(), m.getChannelMapping().size()));
            }
        } catch (Exception e) {
            s.append("unreadable: ").append(e).append('\n');
        }
        s.append("\n== State ==\n");
        try {
            s.append("mode=").append(audio.getMode()).append(" microphone_muted=").append(audio.isMicrophoneMute())
                    .append(" unprocessed_source=").append(audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED))
                    .append('\n');
            if (Build.VERSION.SDK_INT >= 31) {
                AudioDeviceInfo comm = audio.getCommunicationDevice();
                s.append("communication device: ").append(comm == null ? "none" : device(comm)).append('\n');
                for (AudioDeviceInfo d : audio.getAvailableCommunicationDevices()) s.append("available for calls: ").append(device(d)).append('\n');
            }
            s.append(recordings(audio.getActiveRecordingConfigurations())).append('\n');
        } catch (RuntimeException e) {
            s.append("unreadable: ").append(e).append('\n');
        }
        return s.toString();
    }

    /** Copies the audio configuration files Android and the vendor ship: they name every microphone route and gain. */
    static void configFiles() throws Exception {
        int total = 0;
        StringBuilder index = new StringBuilder();
        for (String dir : CONFIG_DIRS) {
            File[] files = new File(dir).listFiles();
            if (files == null) continue;
            for (File f : files) {
                if (!f.isFile() || !CONFIG.matcher(f.getName()).matches()) continue;
                if (f.length() > MAX_CONFIG_BYTES || total + f.length() > MAX_CONFIG_TOTAL) {
                    index.append("skipped (too large)\t").append(f).append('\t').append(f.length()).append('\n');
                    continue;
                }
                try {
                    byte[] bytes = Files.readAllBytes(f.toPath());
                    total += bytes.length;
                    Report.writeBytes("audio/" + (dir.substring(1) + "/" + f.getName()).replace('/', '_'), bytes);
                    index.append("copied\t").append(f).append('\t').append(bytes.length).append('\n');
                } catch (Exception e) {
                    index.append("unreadable\t").append(f).append('\t').append(e.getClass().getSimpleName()).append('\n');
                }
            }
        }
        Report.write("audio/index.txt", index.length() == 0 ? "no audio configuration files found\n" : index.toString());
    }

    /** Who is recording, from where: shows which input a call or Android Auto's voice control uses. */
    static String recordings(List<AudioRecordingConfiguration> configs) {
        if (configs.isEmpty()) return "recording: none";
        StringBuilder s = new StringBuilder("recording:");
        for (AudioRecordingConfiguration r : configs) {
            s.append(" [source=").append(sourceName(r.getClientAudioSource()));
            AudioDeviceInfo d = r.getAudioDevice();
            s.append(" input=").append(d == null ? "unknown" : typeName(d.getType()) + "#" + d.getId());
            s.append(" rate=").append(r.getFormat().getSampleRate()).append(" channels=").append(r.getFormat().getChannelCount());
            s.append(" silenced=").append(r.isClientSilenced()).append(']');
        }
        return s.toString();
    }

    static boolean testing() {
        return testing;
    }

    /**
     * Records each microphone in turn while the user stays quiet, speaks and taps the added microphone. Only the numbers
     * from {@link Levels} are kept; the sound is never stored.
     */
    static void startLevelTest(Context context) {
        if (testing) return;
        testing = true;
        Context c = context.getApplicationContext();
        new Thread(() -> {
            try {
                runLevelTest(c);
            } catch (Throwable t) {
                testStatus = "The test stopped: " + t.getClass().getSimpleName();
                Report.error("microphone test", t);
            } finally {
                testing = false;
            }
        }, "mictest").start();
    }

    private static void runLevelTest(Context c) throws InterruptedException {
        AudioManager audio = c.getSystemService(AudioManager.class);
        List<AudioDeviceInfo> mics = new ArrayList<>();
        for (AudioDeviceInfo d : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
            if (testable(d.getType())) mics.add(d);
        }
        Report.event("TEST", "microphone levels started, " + mics.size() + " inputs");
        Report.append(FILE, "== Level test " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new java.util.Date()) + " ==");
        if (mics.isEmpty()) {
            testStatus = "Android offers no microphone to apps.";
            Report.append(FILE, "no testable input");
            return;
        }
        boolean unprocessed = "true".equals(audio.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED));
        int source = unprocessed ? MediaRecorder.AudioSource.UNPROCESSED : MediaRecorder.AudioSource.VOICE_RECOGNITION;
        for (int i = 0; i < mics.size(); i++) {
            AudioDeviceInfo mic = mics.get(i);
            String label = "Microphone " + (i + 1) + " of " + mics.size();
            Report.append(FILE, "input " + device(mic) + " source=" + sourceName(source));
            AudioRecord record = open(source, mic);
            if (record == null) {
                Report.append(FILE, "  could not open");
                continue;
            }
            try {
                record.startRecording();
                short[] buffer = new short[record.getSampleRate() / 10];
                for (String phase : PHASES) {
                    Levels levels = new Levels(record.getSampleRate());
                    long end = System.currentTimeMillis() + PHASE_SECONDS * 1000L;
                    while (System.currentTimeMillis() < end) {
                        long left = (end - System.currentTimeMillis() + 999) / 1000;
                        testStatus = label + ": " + instruction(phase) + " (" + left + " s)";
                        int n = record.read(buffer, 0, buffer.length);
                        if (n < 0) throw new IllegalStateException("read error " + n);
                        levels.add(buffer, n);
                    }
                    AudioDeviceInfo routed = record.getRoutedDevice();
                    Report.append(FILE, "  " + phase + ": " + levels.summary() + ", routed_to "
                            + (routed == null ? "unknown" : typeName(routed.getType()) + "#" + routed.getId()));
                }
            } finally {
                record.release();
            }
        }
        testStatus = "Done. Thank you: the numbers are in the report.";
        Report.event("TEST", "microphone levels finished");
    }

    private static String instruction(String phase) {
        switch (phase) {
            case "quiet": return "stay quiet, engine running if you can";
            case "speech": return "say a sentence in your normal call voice, then keep talking";
            default: return "tap the microphone the installer added, about once a second";
        }
    }

    private static AudioRecord open(int source, AudioDeviceInfo mic) {
        for (int rate : new int[] {48000, 16000, 44100}) {
            try {
                AudioFormat format = new AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build();
                int size = Math.max(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5);
                AudioRecord r = new AudioRecord.Builder().setAudioSource(source).setAudioFormat(format).setBufferSizeInBytes(size * 2).build();
                if (r.getState() == AudioRecord.STATE_INITIALIZED) {
                    r.setPreferredDevice(mic);
                    return r;
                }
                r.release();
            } catch (SecurityException e) {
                throw e;
            } catch (Exception e) {
                // Try the next rate.
            }
        }
        return null;
    }

    /** Microphones of the unit itself; Bluetooth and the radio tuner are inputs too, but not ones a launcher speaks into. */
    static boolean testable(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC:
            case AudioDeviceInfo.TYPE_WIRED_HEADSET:
            case AudioDeviceInfo.TYPE_LINE_ANALOG:
            case AudioDeviceInfo.TYPE_LINE_DIGITAL:
            case AudioDeviceInfo.TYPE_USB_DEVICE:
            case AudioDeviceInfo.TYPE_USB_HEADSET:
            case AudioDeviceInfo.TYPE_BUS:
            case AudioDeviceInfo.TYPE_AUX_LINE:
                return true;
            default:
                return false;
        }
    }

    static String device(AudioDeviceInfo d) {
        StringBuilder s = new StringBuilder(typeName(d.getType())).append('#').append(d.getId());
        s.append(" name=").append(Redact.text(String.valueOf(d.getProductName())));
        if (!d.getAddress().isEmpty()) s.append(" address=").append(Redact.text(d.getAddress()));
        if (d.getSampleRates().length > 0) s.append(" rates=").append(java.util.Arrays.toString(d.getSampleRates()));
        if (d.getChannelCounts().length > 0) s.append(" channels=").append(java.util.Arrays.toString(d.getChannelCounts()));
        return s.toString();
    }

    static String typeName(int type) {
        switch (type) {
            case AudioDeviceInfo.TYPE_BUILTIN_MIC: return "builtin_mic";
            case AudioDeviceInfo.TYPE_BLUETOOTH_SCO: return "bluetooth_sco";
            case AudioDeviceInfo.TYPE_WIRED_HEADSET: return "wired_headset";
            case AudioDeviceInfo.TYPE_LINE_ANALOG: return "line_analog";
            case AudioDeviceInfo.TYPE_LINE_DIGITAL: return "line_digital";
            case AudioDeviceInfo.TYPE_USB_DEVICE: return "usb_device";
            case AudioDeviceInfo.TYPE_USB_HEADSET: return "usb_headset";
            case AudioDeviceInfo.TYPE_BUS: return "bus";
            case AudioDeviceInfo.TYPE_AUX_LINE: return "aux_line";
            case AudioDeviceInfo.TYPE_TELEPHONY: return "telephony";
            case AudioDeviceInfo.TYPE_FM_TUNER: return "fm_tuner";
            case AudioDeviceInfo.TYPE_TV_TUNER: return "tv_tuner";
            case AudioDeviceInfo.TYPE_REMOTE_SUBMIX: return "remote_submix";
            case AudioDeviceInfo.TYPE_BLE_HEADSET: return "ble_headset";
            case AudioDeviceInfo.TYPE_IP: return "ip";
            default: return "type" + type;
        }
    }

    static String sourceName(int source) {
        switch (source) {
            case MediaRecorder.AudioSource.MIC: return "mic";
            case MediaRecorder.AudioSource.VOICE_UPLINK: return "voice_uplink";
            case MediaRecorder.AudioSource.VOICE_DOWNLINK: return "voice_downlink";
            case MediaRecorder.AudioSource.VOICE_CALL: return "voice_call";
            case MediaRecorder.AudioSource.CAMCORDER: return "camcorder";
            case MediaRecorder.AudioSource.VOICE_RECOGNITION: return "voice_recognition";
            case MediaRecorder.AudioSource.VOICE_COMMUNICATION: return "voice_communication";
            case MediaRecorder.AudioSource.REMOTE_SUBMIX: return "remote_submix";
            case MediaRecorder.AudioSource.UNPROCESSED: return "unprocessed";
            case MediaRecorder.AudioSource.VOICE_PERFORMANCE: return "voice_performance";
            case 1999: return "hotword";
            default: return "source" + source;
        }
    }

    private static String location(int l) {
        switch (l) {
            case MicrophoneInfo.LOCATION_MAINBODY: return "unit";
            case MicrophoneInfo.LOCATION_MAINBODY_MOVABLE: return "unit_movable";
            case MicrophoneInfo.LOCATION_PERIPHERAL: return "peripheral";
            default: return "unknown";
        }
    }

    private static String directionality(int d) {
        switch (d) {
            case MicrophoneInfo.DIRECTIONALITY_OMNI: return "omni";
            case MicrophoneInfo.DIRECTIONALITY_BI_DIRECTIONAL: return "bidirectional";
            case MicrophoneInfo.DIRECTIONALITY_CARDIOID: return "cardioid";
            case MicrophoneInfo.DIRECTIONALITY_HYPER_CARDIOID: return "hypercardioid";
            case MicrophoneInfo.DIRECTIONALITY_SUPER_CARDIOID: return "supercardioid";
            default: return "unknown";
        }
    }

    private static String number(float value, float unknown) {
        return value == unknown ? "unknown" : String.format(Locale.ROOT, "%.1f", value);
    }

    private static String coordinate(MicrophoneInfo.Coordinate3F p) {
        if (p == null || p.equals(MicrophoneInfo.POSITION_UNKNOWN) || p.equals(MicrophoneInfo.ORIENTATION_UNKNOWN)) return "unknown";
        return String.format(Locale.ROOT, "%.3f/%.3f/%.3f", p.x, p.y, p.z);
    }
}
