package com.bluegrain.languagevision;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import com.google.mediapipe.framework.image.ByteBufferImageBuilder;
import com.google.mediapipe.framework.image.MPImage;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.core.Delegate;
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class Vision implements AutoCloseable {
    static final String LITE = "EfficientDet-Lite0";
    static final String SSD = "SSD MobileNet V2";
    static final String YOLO = "YOLO26n";
    static final String OWL = "OWLv2 640";
    static final String ONLINE = "YOLO26n + Online Vision";
    static final String PARALLEL = "YOLO26n + OWLv2";
    static final float YOLO_THRESHOLD = .29f;
    static final float OWL_THRESHOLD = .35f;
    static final String REMOTE = "HTTP adapter";
    static final String MOTION = "Image motion";
    static final String OFF = "Off";

    record Frame(Bitmap image, long timeMs) {}
    record Detection(String label, float score, RectF box, Map<String, String> translations, String caption) {
        Detection(String label, float score, RectF box, Map<String, String> translations) {
            this(label, score, box, translations, "");
        }

        Detection positioned(RectF position, String detail) {
            return new Detection(label, score, position, translations, detail);
        }
    }
    record Action(String label, Map<String, String> translations) {}
    record Scan(List<Detection> objects, String backend, double ms, String calibration) {}
    record Run(String model, Scan scan, int target, Action action, String actionModel,
               double actionMs, String error) {}
    record Settings(String detector, String backend, String action, float threshold, String language,
                    String detectionUrl, String onlineDetectionUrl, String actionUrl, String remoteModel,
                    boolean liveHttp, String onlineConsentEndpoint) {
        Settings(String detector, String backend, String action, float threshold, String language,
                 String detectionUrl, String actionUrl, String remoteModel, boolean liveHttp) {
            this(detector, backend, action, threshold, language,
                    ONLINE.equals(detector) ? "" : detectionUrl, ONLINE.equals(detector) ? detectionUrl : "",
                    actionUrl, remoteModel, liveHttp);
        }

        Settings(String detector, String backend, String action, float threshold, String language,
                 String detectionUrl, String onlineDetectionUrl, String actionUrl, String remoteModel,
                 boolean liveHttp) {
            this(detector, backend, action, threshold, language, detectionUrl, onlineDetectionUrl, actionUrl,
                    remoteModel, liveHttp, "");
        }
    }

    interface Detector {
        Scan detect(Frame frame, float threshold) throws Exception;
    }

    interface ActionModel {
        Action describe(List<Frame> frames, Detection object, Detector detector) throws Exception;
    }

    private record EngineKey(String model, String backend) {}
    private record Choice(String backend, String timings) {}

    private final Context context;
    private final SharedPreferences gpuFailures;
    private final String runtime;
    private final Map<EngineKey, ObjectDetector> engines = new HashMap<>();
    private final Map<EngineKey, YoloDetector> yoloEngines = new HashMap<>();
    private OwlDetector owl;
    private final Map<String, Choice> choices = new HashMap<>();
    private ByteBuffer imageBuffer;
    private ByteBuffer compactBuffer;

    Vision(Context context) {
        this.context = context.getApplicationContext();
        gpuFailures = context.getSharedPreferences("gpu_failures", Context.MODE_PRIVATE);
        runtime = Build.FINGERPRINT + "\n" + context.getApplicationInfo().sourceDir;
    }

    static double elapsed(long started) {
        return (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0;
    }

    Detector detector(Settings settings, String model, String backendChoice) {
        return detector(settings, model, backendChoice, false);
    }

    private Detector detector(Settings settings, String model, String backendChoice, boolean live) {
        return detector(settings, model, backendChoice, live, false);
    }

    private Detector detector(Settings settings, String model, String backendChoice, boolean live,
                              boolean gpuFirst) {
        if (OWL.equals(model)) {
            return (frame, threshold) -> {
                if ("GPU".equals(backendChoice)) {
                    throw new IllegalArgumentException("OWLv2 640 uses CPU. Choose Auto or CPU.");
                }
                if (owl == null) {
                    long started = SystemClock.elapsedRealtimeNanos();
                    owl = new OwlDetector(context);
                    Log.d("Vision", OWL + " ready on CPU in " + Math.round(elapsed(started)) + " ms");
                }
                Scan scan = owl.detect(frame, threshold);
                Log.d("Vision", OWL + " CPU " + Math.round(scan.ms) + " ms · " + scan.objects.size() + " objects");
                return scan;
            };
        }
        closeOwl();
        if (REMOTE.equals(model)) {
            return (frame, threshold) -> {
                long started = SystemClock.elapsedRealtimeNanos();
                var objects = HttpModel.detect(settings, frame, threshold, live);
                return new Scan(objects, "HTTP", elapsed(started), "");
            };
        }
        return (frame, threshold) -> {
            boolean automatic = "Auto".equals(backendChoice);
            Choice choice = new Choice(backendChoice, "");
            if (automatic) {
                choice = gpuFirst ? new Choice(gpuFailed(model) ? "CPU" : "GPU", "") : choose(model, frame);
            }
            try {
                Scan scan = local(model, choice.backend, frame, threshold, choice.timings);
                if (!automatic && "GPU".equals(choice.backend) && gpuFailed(model)) {
                    gpuFailures.edit().remove(model).apply();
                    choices.remove(model);
                }
                return scan;
            } catch (RuntimeException | LinkageError error) {
                if (!"GPU".equals(choice.backend)) throw error;
                Choice cpu = fallback(model, "GPU failed during inference", error);
                if (!automatic) throw error;
                return local(model, cpu.backend, frame, threshold, cpu.timings);
            }
        };
    }

    private Choice choose(String model, Frame frame) {
        Choice previous = choices.get(model);
        if (previous != null) return previous;
        if (gpuFailed(model)) {
            return remember(model, new Choice("CPU", "GPU unavailable on this device"));
        }
        double cpu = benchmark(model, "CPU", frame);
        double gpu;
        try {
            gpu = benchmark(model, "GPU", frame);
        } catch (RuntimeException | LinkageError error) {
            return fallback(model, String.format(Locale.US, "CPU %.0f ms · GPU unavailable", cpu), error);
        }
        String winner = gpu < cpu ? "GPU" : "CPU";
        release(model, gpu < cpu ? "CPU" : "GPU");
        return remember(model, new Choice(winner, String.format(Locale.US,
                "CPU %.0f ms · GPU %.0f ms", cpu, gpu)));
    }

    private Choice remember(String model, Choice choice) {
        choices.put(model, choice);
        Log.d("Vision", model + " selected " + choice.backend + " · " + choice.timings);
        return choice;
    }

    private boolean gpuFailed(String model) {
        return runtime.equals(gpuFailures.getString(model, ""));
    }

    private Choice fallback(String model, String detail, Throwable error) {
        Log.w("Vision", "GPU unavailable for " + model, error);
        Choice cpu = remember(model, new Choice("CPU", detail));
        gpuFailures.edit().putString(model, runtime).apply();
        release(model, "GPU");
        return cpu;
    }

    private double benchmark(String model, String backend, Frame frame) {
        local(model, backend, frame, .25f, "");
        double[] samples = new double[5];
        for (int index = 0; index < samples.length; index++) {
            samples[index] = local(model, backend, frame, .25f, "").ms;
        }
        Arrays.sort(samples);
        return samples[samples.length / 2];
    }

    private Scan local(String model, String backend, Frame frame, float threshold, String calibration) {
        if (YOLO.equals(model)) {
            var key = new EngineKey(model, backend);
            var yolo = yoloEngines.computeIfAbsent(key, ignored -> new YoloDetector(context, backend));
            return yolo.detect(frame, threshold, calibration);
        }
        ObjectDetector engine = engine(model, backend);
        long started = SystemClock.elapsedRealtimeNanos();
        Bitmap bitmap = frame.image;
        ByteBuffer pixels = pixels(bitmap);
        var mpImage = new ByteBufferImageBuilder(pixels, bitmap.getWidth(), bitmap.getHeight(),
                MPImage.IMAGE_FORMAT_RGBA).build();
        List<Detection> objects = new ArrayList<>();
        try {
            for (var detection : engine.detect(mpImage).detections()) {
                if (detection.categories().isEmpty()) continue;
                var category = detection.categories().get(0);
                if (category.score() < threshold || category.categoryName().isBlank()
                        || category.categoryName().equals("???")) continue;
                var pixel = detection.boundingBox();
                RectF normalized = new RectF(unit(pixel.left / bitmap.getWidth()),
                        unit(pixel.top / bitmap.getHeight()), unit(pixel.right / bitmap.getWidth()),
                        unit(pixel.bottom / bitmap.getHeight()));
                if (!normalized.isEmpty()) {
                    objects.add(new Detection(category.categoryName(), category.score(), normalized, Map.of()));
                }
            }
        } finally {
            mpImage.close();
        }
        objects.sort(Comparator.comparingDouble(Detection::score).reversed());
        return new Scan(List.copyOf(objects), backend, elapsed(started), calibration);
    }

    private ByteBuffer pixels(Bitmap bitmap) {
        int rowSize = bitmap.getWidth() * 4;
        int stride = bitmap.getRowBytes();
        int height = bitmap.getHeight();
        int size = stride * height;
        if (imageBuffer == null || imageBuffer.capacity() < size) {
            imageBuffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder());
        }
        imageBuffer.clear();
        bitmap.copyPixelsToBuffer(imageBuffer);
        imageBuffer.flip();
        if (stride == rowSize) return imageBuffer.slice();
        int compactSize = rowSize * height;
        if (compactBuffer == null || compactBuffer.capacity() < compactSize) {
            compactBuffer = ByteBuffer.allocateDirect(compactSize).order(ByteOrder.nativeOrder());
        }
        compactBuffer.clear();
        for (int y = 0; y < height; y++) {
            imageBuffer.limit(y * stride + rowSize);
            imageBuffer.position(y * stride);
            compactBuffer.put(imageBuffer);
        }
        compactBuffer.flip();
        return compactBuffer.slice();
    }

    private ObjectDetector engine(String model, String backend) {
        EngineKey key = new EngineKey(model, backend);
        ObjectDetector engine = engines.get(key);
        if (engine != null) return engine;
        String asset = SSD.equals(model) ? "ssd_mobilenet_v2.tflite" : "efficientdet_lite0.tflite";
        BaseOptions base = BaseOptions.builder().setModelAssetPath(asset)
                .setDelegate("GPU".equals(backend) ? Delegate.GPU : Delegate.CPU).build();
        var options = ObjectDetector.ObjectDetectorOptions.builder().setBaseOptions(base)
                .setMaxResults(20).setScoreThreshold(.10f).build();
        engine = ObjectDetector.createFromOptions(context, options);
        engines.put(key, engine);
        return engine;
    }

    private void release(String model, String backend) {
        var key = new EngineKey(model, backend);
        closeEngine(engines.remove(key));
        closeEngine(yoloEngines.remove(key));
    }

    private static void closeEngine(AutoCloseable engine) {
        if (engine == null) return;
        try {
            engine.close();
        } catch (Exception | LinkageError error) {
            // A failed delegate can throw again during teardown.
            Log.w("Vision", "Detector failed during shutdown", error);
        }
    }

    private void closeOwl() {
        closeEngine(owl);
        owl = null;
    }

    @Override
    public void close() {
        closeOwl();
        for (ObjectDetector engine : engines.values()) closeEngine(engine);
        for (YoloDetector engine : yoloEngines.values()) closeEngine(engine);
        engines.clear();
        yoloEngines.clear();
    }

    Run run(Settings settings, String model, List<Frame> frames, Detection selected, boolean withAction) {
        return run(settings, model, frames, selected, withAction, settings.backend, settings.threshold,
                YOLO.equals(model) && !withAction);
    }

    Run runParallelPass(Settings settings, Frame frame, boolean fast) {
        return run(settings, fast ? YOLO : OWL, List.of(frame), null, false,
                fast ? settings.backend : "CPU", fast ? settings.threshold : OWL_THRESHOLD,
                fast);
    }

    private Run run(Settings settings, String model, List<Frame> frames, Detection selected, boolean withAction,
                    String backend, float threshold, boolean gpuFirst) {
        Scan scan = null;
        int target = -1;
        double actionMs = 0;
        long actionStart = 0;
        try {
            Detector detector = detector(settings, model, backend, !withAction, gpuFirst);
            scan = detector.detect(frames.get(frames.size() - 1), threshold);
            if (!scan.objects.isEmpty()) {
                target = selected == null ? 0 : corresponding(scan.objects, selected);
            }
            Action action = null;
            if (withAction && target >= 0 && !OFF.equals(settings.action) && frames.size() > 1) {
                actionStart = SystemClock.elapsedRealtimeNanos();
                ActionModel actionModel = REMOTE.equals(settings.action)
                        ? (clip, object, ignored) -> HttpModel.action(settings, clip, object)
                        : Vision::motion;
                action = actionModel.describe(frames, scan.objects.get(target), detector);
                actionMs = elapsed(actionStart);
            }
            return new Run(model, scan, target, action, settings.action, actionMs, "");
        } catch (Exception | LinkageError error) {
            android.util.Log.w("Vision", "Model run failed", error);
            if (actionStart != 0) actionMs = elapsed(actionStart);
            String message = error.getMessage();
            if (scan == null && !REMOTE.equals(model) && "GPU".equals(backend) && gpuFailed(model)) {
                message = "GPU could not run this model. Choose Auto or CPU in Configure.";
            }
            if (message == null || message.isBlank()) message = error.getClass().getSimpleName();
            return new Run(model, scan, target, null, settings.action, actionMs, message);
        }
    }

    private static int corresponding(List<Detection> candidates, Detection reference) {
        float best = .25f;
        int index = -1;
        for (int candidate = 0; candidate < candidates.size(); candidate++) {
            Detection object = candidates.get(candidate);
            if (!object.label.equalsIgnoreCase(reference.label)) continue;
            float overlap = iou(object.box, reference.box);
            if (overlap > best) {
                best = overlap;
                index = candidate;
            }
        }
        return index;
    }

    private static Action motion(List<Frame> frames, Detection selected, Detector detector) throws Exception {
        // Compare three observations over time. The label refers to screen motion only.
        if (frames.size() < 3 || frames.get(frames.size() - 1).timeMs - frames.get(0).timeMs < 600) {
            return null;
        }
        Detection previous = selected;
        float largest = 0;
        for (int index : new int[]{frames.size() / 2, 0}) {
            List<Detection> candidates = detector.detect(frames.get(index), .25f).objects;
            int match = corresponding(candidates, previous);
            if (match < 0) return null;
            Detection current = candidates.get(match);
            largest = Math.max(largest, (float) Math.hypot(current.box.centerX() - selected.box.centerX(),
                    current.box.centerY() - selected.box.centerY()));
            previous = current;
        }
        return motionLabel(largest);
    }

    static Action motionLabel(float largest) {
        if (largest >= .055f) {
            return new Action("Moves in frame", Map.of("es", "Se mueve en la imagen", "fr", "Bouge dans l’image"));
        }
        if (largest <= .025f) {
            return new Action("Steady in frame", Map.of("es", "Se mantiene en la imagen", "fr", "Reste stable dans l’image"));
        }
        return null;
    }

    static float iou(RectF a, RectF b) {
        float width = Math.max(0, Math.min(a.right, b.right) - Math.max(a.left, b.left));
        float height = Math.max(0, Math.min(a.bottom, b.bottom) - Math.max(a.top, b.top));
        float intersection = width * height;
        float union = a.width() * a.height() + b.width() * b.height() - intersection;
        return union > 0 ? intersection / union : 0;
    }

    static float unit(float value) {
        return Math.max(0, Math.min(1, value));
    }
}
