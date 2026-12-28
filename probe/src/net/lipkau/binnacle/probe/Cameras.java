package net.lipkau.binnacle.probe;

import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CameraMetadata;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;
import android.util.Range;
import android.util.Size;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The cameras Android offers apps. Reverse and front cameras on head units are often analogue inputs behind a video
 * decoder, which Android may or may not list; {@link Hardware} shows the kernel's side, so the report shows both.
 */
final class Cameras {
    static final String TEST_FILE = "hardware/camera-test.txt";
    static final int TEST_SECONDS = 4;
    /** Head units often number their inputs; ids beyond the list that still answer hint at hidden system cameras. */
    private static final int PROBE_IDS = 16;
    private static final int MAX_SIZES = 12;

    /** Shown live while the open test runs. */
    static volatile String testStatus = "";
    private static volatile boolean testing;

    private Cameras() {}

    /** Describes every camera into s, listing first, and returns them for the summary. Needs no permission. */
    static List<Hardware.Camera> describe(Context c, StringBuilder s) throws CameraAccessException {
        PackageManager pm = c.getPackageManager();
        for (String f : new String[] {PackageManager.FEATURE_CAMERA_ANY, PackageManager.FEATURE_CAMERA, PackageManager.FEATURE_CAMERA_FRONT,
                PackageManager.FEATURE_CAMERA_EXTERNAL, PackageManager.FEATURE_CAMERA_CONCURRENT}) {
            s.append(f).append(": ").append(pm.hasSystemFeature(f)).append('\n');
        }
        CameraManager manager = c.getSystemService(CameraManager.class);
        String[] ids = manager.getCameraIdList();
        s.append("listed to apps: ").append(Arrays.toString(ids)).append('\n');
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                s.append("usable at the same time: ").append(manager.getConcurrentCameraIds()).append('\n');
            } catch (RuntimeException | CameraAccessException e) {
                s.append("usable at the same time: unknown (").append(e.getClass().getSimpleName()).append(")\n");
            }
        }
        List<Hardware.Camera> out = new ArrayList<>();
        for (String id : ids) out.add(describe(manager, id, true, s));
        Set<String> listed = new HashSet<>(Arrays.asList(ids));
        for (int i = 0; i < PROBE_IDS; i++) {
            String id = String.valueOf(i);
            if (listed.contains(id)) continue;
            try {
                if (manager.getCameraCharacteristics(id) != null) out.add(describe(manager, id, false, s));
            } catch (RuntimeException | CameraAccessException e) {
                // No camera with this id, as expected for most of them.
            }
        }
        return out;
    }

    private static Hardware.Camera describe(CameraManager manager, String id, boolean listed, StringBuilder s) throws CameraAccessException {
        CameraCharacteristics ch = manager.getCameraCharacteristics(id);
        Hardware.Camera camera = new Hardware.Camera(id, facing(ch.get(CameraCharacteristics.LENS_FACING)),
                level(ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)), listed);
        s.append("\n== Camera ").append(id).append(listed ? "" : " (not listed)").append(" ==\n");
        line(s, "facing", camera.facing);
        line(s, "hardware level", camera.level);
        line(s, "sensor orientation", () -> String.valueOf(ch.get(CameraCharacteristics.SENSOR_ORIENTATION)));
        if (Build.VERSION.SDK_INT >= 33) {
            line(s, "automotive facing", () -> ints(ch.get(CameraCharacteristics.AUTOMOTIVE_LENS_FACING)));
            line(s, "automotive location", () -> String.valueOf(ch.get(CameraCharacteristics.AUTOMOTIVE_LOCATION)));
        }
        line(s, "capabilities", () -> capabilities(ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)));
        line(s, "physical cameras", () -> String.valueOf(ch.getPhysicalCameraIds()));
        line(s, "pixel array", () -> String.valueOf(ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)));
        line(s, "hal info", () -> Redact.text(String.valueOf(ch.get(CameraCharacteristics.INFO_VERSION))));
        line(s, "fps ranges", () -> {
            Range<Integer>[] fps = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES);
            return fps == null ? "none" : Arrays.toString(fps);
        });
        StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        if (map == null) {
            line(s, "outputs", "none");
        } else {
            line(s, "yuv sizes", () -> sizes(map.getOutputSizes(ImageFormat.YUV_420_888)));
            line(s, "preview sizes", () -> sizes(map.getOutputSizes(SurfaceTexture.class)));
            line(s, "jpeg sizes", () -> sizes(map.getOutputSizes(ImageFormat.JPEG)));
        }
        line(s, "keys that need the camera permission", () -> String.valueOf(ch.getKeysNeedingPermission().size()));
        return camera;
    }

    /**
     * Records in the timeline when another app opens or releases a camera: Dynavin's reverse camera app opening one
     * when reverse gear goes in tells which id is the reverse camera. Needs no permission.
     */
    static CameraManager.AvailabilityCallback watch(Context c, Handler handler) {
        CameraManager.AvailabilityCallback callback = new CameraManager.AvailabilityCallback() {
            @Override public void onCameraAvailable(String id) { Report.event("CAMERA", "camera " + id + " free"); }
            @Override public void onCameraUnavailable(String id) { Report.event("CAMERA", "camera " + id + " in use or gone"); }
            @Override public void onPhysicalCameraAvailable(String id, String physical) {
                Report.event("CAMERA", "camera " + id + " physical " + physical + " free");
            }
            @Override public void onPhysicalCameraUnavailable(String id, String physical) {
                Report.event("CAMERA", "camera " + id + " physical " + physical + " in use or gone");
            }
        };
        c.getSystemService(CameraManager.class).registerAvailabilityCallback(callback, handler);
        return callback;
    }

    static boolean testing() {
        return testing;
    }

    /**
     * Opens each camera that no other app is using, for a few seconds, and counts the pictures that arrive. Each
     * picture is closed unread: only the count, size and timing are kept. A camera in use is left alone, because
     * Android could take it away from the app using it, such as Dynavin's reverse camera or dash cam.
     */
    static void startOpenTest(Context context) {
        if (testing) return;
        testing = true;
        Context c = context.getApplicationContext();
        new Thread(() -> {
            try {
                runOpenTest(c);
            } catch (Throwable t) {
                testStatus = "The test stopped: " + t.getClass().getSimpleName();
                Report.error("camera test", t);
            } finally {
                testing = false;
            }
        }, "cameratest").start();
    }

    private static void runOpenTest(Context c) throws Exception {
        CameraManager manager = c.getSystemService(CameraManager.class);
        HandlerThread thread = new HandlerThread("camera");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        Set<String> free = ConcurrentHashMap.newKeySet();
        CameraManager.AvailabilityCallback availability = new CameraManager.AvailabilityCallback() {
            @Override public void onCameraAvailable(String id) { free.add(id); }
            @Override public void onCameraUnavailable(String id) { free.remove(id); }
        };
        manager.registerAvailabilityCallback(availability, handler);
        try {
            // Android reports every free camera right after registering.
            Thread.sleep(500);
            String[] ids = manager.getCameraIdList();
            Report.event("TEST", "camera open test started, " + ids.length + " cameras");
            Report.append(TEST_FILE, "== Open test " + new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(new java.util.Date()) + " ==");
            if (ids.length == 0) {
                testStatus = "Android offers apps no camera, so there is nothing to open.";
                Report.append(TEST_FILE, "no camera listed");
                return;
            }
            for (int i = 0; i < ids.length; i++) {
                String id = ids[i];
                testStatus = "Camera " + (i + 1) + " of " + ids.length + ": opening";
                String result;
                if (!free.contains(id)) {
                    result = "in use by another app, not opened";
                } else {
                    try {
                        result = tryCamera(manager, id, handler);
                    } catch (CameraAccessException e) {
                        result = "refused: " + accessReason(e.getReason());
                    } catch (SecurityException e) {
                        result = "refused: no camera permission";
                    }
                }
                Report.append(TEST_FILE, "camera " + id + ": " + result);
            }
            testStatus = "Done. The report says which cameras sent pictures.";
            Report.event("TEST", "camera open test finished");
        } finally {
            manager.unregisterAvailabilityCallback(availability);
            thread.quitSafely();
        }
    }

    @SuppressWarnings("deprecation")
    private static String tryCamera(CameraManager manager, String id, Handler handler) throws Exception {
        Size size = smallest(manager.getCameraCharacteristics(id));
        if (size == null) return "offers no YUV output, not opened";
        ImageReader reader = ImageReader.newInstance(size.getWidth(), size.getHeight(), ImageFormat.YUV_420_888, 4);
        AtomicReference<CameraDevice> device = new AtomicReference<>();
        AtomicReference<String> problem = new AtomicReference<>();
        CountDownLatch opened = new CountDownLatch(1);
        long start = SystemClock.elapsedRealtime();
        Hardware.Frames[] frames = {null};
        reader.setOnImageAvailableListener(r -> {
            try (Image image = r.acquireNextImage()) {
                Hardware.Frames f = frames[0];
                if (image != null && f != null) f.add(image.getWidth(), image.getHeight(), image.getTimestamp(), SystemClock.elapsedRealtime());
            } catch (RuntimeException e) {
                // The reader was closed while a picture was on its way.
            }
        }, handler);
        try {
            manager.openCamera(id, new CameraDevice.StateCallback() {
                @Override public void onOpened(CameraDevice d) {
                    device.set(d);
                    opened.countDown();
                }

                @Override public void onDisconnected(CameraDevice d) {
                    problem.compareAndSet(null, "disconnected (another app took it)");
                    d.close();
                    opened.countDown();
                }

                @Override public void onError(CameraDevice d, int error) {
                    problem.compareAndSet(null, "error " + errorName(error));
                    d.close();
                    opened.countDown();
                }
            }, handler);
            if (!opened.await(5, TimeUnit.SECONDS)) return "did not open within 5 s";
            CameraDevice d = device.get();
            if (d == null || problem.get() != null) return String.valueOf(problem.get());
            long openMillis = SystemClock.elapsedRealtime() - start;
            CountDownLatch configured = new CountDownLatch(1);
            AtomicReference<CameraCaptureSession> session = new AtomicReference<>();
            d.createCaptureSession(Collections.singletonList(reader.getSurface()), new CameraCaptureSession.StateCallback() {
                @Override public void onConfigured(CameraCaptureSession s) {
                    session.set(s);
                    configured.countDown();
                }

                @Override public void onConfigureFailed(CameraCaptureSession s) {
                    configured.countDown();
                }
            }, handler);
            String opening = "opened in " + openMillis + " ms";
            if (!configured.await(5, TimeUnit.SECONDS) || session.get() == null) {
                return opening + ", but the picture stream could not be set up" + (problem.get() == null ? "" : ", " + problem.get());
            }
            CaptureRequest.Builder request = d.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            request.addTarget(reader.getSurface());
            frames[0] = new Hardware.Frames(SystemClock.elapsedRealtime());
            session.get().setRepeatingRequest(request.build(), null, handler);
            for (int s = TEST_SECONDS; s > 0; s--) {
                testStatus = "Camera " + id + ": " + frames[0].count() + " pictures so far (" + s + " s)";
                Thread.sleep(1000);
            }
            return opening + ", " + frames[0].summary(TEST_SECONDS) + (problem.get() == null ? "" : ", then " + problem.get());
        } finally {
            CameraDevice d = device.get();
            if (d != null) d.close();
            reader.close();
            // Closing finishes in the background; give it a moment before the next camera opens.
            Thread.sleep(300);
        }
    }

    /** The smallest YUV size at least 320 wide, or the smallest at all; the test only counts pictures. */
    private static Size smallest(CameraCharacteristics ch) {
        StreamConfigurationMap map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map == null ? null : map.getOutputSizes(ImageFormat.YUV_420_888);
        if (sizes == null || sizes.length == 0) return null;
        Size best = null;
        for (Size s : sizes) {
            boolean big = s.getWidth() >= 320;
            boolean bestBig = best != null && best.getWidth() >= 320;
            if (best == null || big && !bestBig || big == bestBig && area(s) < area(best)) best = s;
        }
        return best;
    }

    private static long area(Size s) {
        return (long) s.getWidth() * s.getHeight();
    }

    private static void line(StringBuilder s, String key, String value) {
        s.append(key).append(": ").append(value).append('\n');
    }

    /** One detail; a vendor HAL that leaves a key out, or breaks on it, costs only that line. */
    private static void line(StringBuilder s, String key, java.util.function.Supplier<String> value) {
        String v;
        try {
            v = value.get();
        } catch (Throwable t) {
            v = "unreadable: " + t.getClass().getSimpleName();
        }
        line(s, key, v);
    }

    private static String sizes(Size[] sizes) {
        if (sizes == null || sizes.length == 0) return "none";
        Size[] sorted = sizes.clone();
        Arrays.sort(sorted, (a, b) -> Long.compare(area(b), area(a)));
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < Math.min(sorted.length, MAX_SIZES); i++) s.append(i == 0 ? "" : ", ").append(sorted[i]);
        if (sorted.length > MAX_SIZES) s.append(" and ").append(sorted.length - MAX_SIZES).append(" more");
        return s.toString();
    }

    private static String ints(int[] values) {
        return values == null ? "none" : Arrays.toString(values);
    }

    static String facing(Integer f) {
        if (f == null) return "unknown";
        switch (f) {
            case CameraMetadata.LENS_FACING_FRONT: return "front";
            case CameraMetadata.LENS_FACING_BACK: return "back";
            case CameraMetadata.LENS_FACING_EXTERNAL: return "external";
            default: return "facing" + f;
        }
    }

    static String level(Integer l) {
        if (l == null) return "unknown";
        switch (l) {
            case CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY: return "LEGACY";
            case CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED: return "LIMITED";
            case CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_FULL: return "FULL";
            case CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_3: return "LEVEL_3";
            case CameraMetadata.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL: return "EXTERNAL";
            default: return "level" + l;
        }
    }

    private static final String[] CAPABILITIES = {
            "backward_compatible", "manual_sensor", "manual_post_processing", "raw", "private_reprocessing", "read_sensor_settings",
            "burst_capture", "yuv_reprocessing", "depth_output", "constrained_high_speed_video", "motion_tracking",
            "logical_multi_camera", "monochrome", "secure_image_data", "system_camera", "offline_processing",
            "ultra_high_resolution_sensor", "remosaic_reprocessing", "dynamic_range_ten_bit", "stream_use_case", "color_space_profiles"};

    private static String capabilities(int[] caps) {
        if (caps == null) return "none";
        List<String> names = new ArrayList<>();
        for (int cap : caps) names.add(cap >= 0 && cap < CAPABILITIES.length ? CAPABILITIES[cap] : "capability" + cap);
        return String.join(", ", names);
    }

    private static String errorName(int error) {
        switch (error) {
            case CameraDevice.StateCallback.ERROR_CAMERA_IN_USE: return "camera in use";
            case CameraDevice.StateCallback.ERROR_MAX_CAMERAS_IN_USE: return "too many cameras open";
            case CameraDevice.StateCallback.ERROR_CAMERA_DISABLED: return "camera disabled by policy";
            case CameraDevice.StateCallback.ERROR_CAMERA_DEVICE: return "camera device failed";
            case CameraDevice.StateCallback.ERROR_CAMERA_SERVICE: return "camera service failed";
            default: return String.valueOf(error);
        }
    }

    private static String accessReason(int reason) {
        switch (reason) {
            case CameraAccessException.CAMERA_DISABLED: return "camera disabled by policy";
            case CameraAccessException.CAMERA_DISCONNECTED: return "camera disconnected";
            case CameraAccessException.CAMERA_ERROR: return "camera error";
            case CameraAccessException.CAMERA_IN_USE: return "camera in use";
            case CameraAccessException.MAX_CAMERAS_IN_USE: return "too many cameras open";
            default: return String.valueOf(reason);
        }
    }
}
