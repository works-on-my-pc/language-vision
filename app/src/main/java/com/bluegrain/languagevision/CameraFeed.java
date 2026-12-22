package com.bluegrain.languagevision;

import android.graphics.Bitmap;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Size;

import androidx.activity.ComponentActivity;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.Preview;
import androidx.camera.core.UseCaseGroup;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.camera.view.PreviewView;

import org.opencv.android.OpenCVLoader;
import org.opencv.core.Core;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

final class CameraFeed implements AutoCloseable {
    private final ComponentActivity activity;
    private final ExecutorService capture = Executors.newSingleThreadExecutor();
    private final ExecutorService replay = Executors.newSingleThreadExecutor();
    private final Consumer<Vision.Frame> onFrame;
    private final Consumer<FocusTracker.Position> onFocus;
    private final Consumer<String> onError;
    private final Consumer<OnlineTracks.Scene> onScene;
    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private Preview preview;
    private PreviewView previewView;
    private volatile int session;
    private volatile boolean trackingAvailable;
    private volatile boolean scanFramesOnly;
    private volatile long nextBitmapTime;
    private FocusTracker tracker;
    private boolean slowDetector;
    private volatile int sceneEpoch;
    private int captureEpoch;
    private boolean onlineTracking;
    private boolean replaying;
    private boolean trackingUnavailable;
    private long lastTrackingFrame;
    private long lastFrame;
    private int[] pixels = new int[0];
    private byte[] row = new byte[0];

    CameraFeed(ComponentActivity activity, Consumer<Vision.Frame> onFrame,
               Consumer<FocusTracker.Position> onFocus, Consumer<OnlineTracks.Scene> onScene,
               Consumer<String> onError) {
        this.activity = activity;
        this.onFrame = onFrame;
        this.onFocus = onFocus;
        this.onScene = onScene;
        this.onError = onError;
    }

    void attach(PreviewView previewView) {
        this.previewView = previewView;
    }

    void start() {
        stop();
        bind();
    }

    private void bind() {
        int current = session;
        var future = ProcessCameraProvider.getInstance(activity);
        future.addListener(() -> previewView.post(() -> {
            if (current != session) return;
            try {
                provider = future.get();
                var resolution = new ResolutionSelector.Builder().setResolutionStrategy(new ResolutionStrategy(
                        new Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build();
                int rotation = previewView.getDisplay().getRotation();
                preview = new Preview.Builder().setTargetRotation(rotation).build();
                preview.setSurfaceProvider(previewView.getSurfaceProvider());
                analysis = new ImageAnalysis.Builder().setResolutionSelector(resolution)
                        .setTargetRotation(rotation)
                        .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                        .setOutputImageRotationEnabled(true)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build();
                analysis.setAnalyzer(capture, image -> analyze(image, current));
                var group = new UseCaseGroup.Builder().addUseCase(preview).addUseCase(analysis);
                var viewport = previewView.getViewPort(rotation);
                if (viewport != null) group.setViewPort(viewport);
                provider.bindToLifecycle(activity, CameraSelector.DEFAULT_BACK_CAMERA, group.build());
            } catch (Exception error) {
                onError.accept("Camera could not start. Close other camera apps and try again.");
                android.util.Log.w("CameraFeed", "Camera setup failed", error);
            }
        }), activity.getMainExecutor());
    }

    void rebindAfterLayout() {
        // Invalidate the old analyzer before the activity starts a new scene.
        stop();
        int current = session;
        previewView.post(() -> {
            if (current == session) bind();
        });
    }

    boolean hasTracking() {
        return trackingAvailable;
    }

    void setSlowDetector(boolean slow) {
        capture.execute(() -> {
            slowDetector = slow;
            if (tracker != null) tracker.setSlowDetector(slow);
        });
    }

    void setScanFramesOnly(boolean enabled) {
        scanFramesOnly = enabled;
    }

    void scheduleBitmap(long timeMs) {
        nextBitmapTime = timeMs;
    }

    void setScene(int epoch, boolean online) {
        sceneEpoch = epoch;
        capture.execute(() -> {
            onlineTracking = online;
            if (tracker != null) tracker.setOnline(online);
            captureEpoch = epoch;
        });
    }

    void trackDetections(int epoch, long sourceTime, List<Vision.Detection> objects, boolean local) {
        int current = session;
        capture.execute(() -> {
            if (current != session || epoch != sceneEpoch || !onlineTracking || tracker == null) return;
            try {
                if (local) {
                    tracker.onlineTracks().observeLocal(sourceTime, objects);
                    publishScene(current, epoch, tracker.onlineTracks().scene());
                } else {
                    replayDetections(current, epoch, sourceTime, objects);
                }
            } catch (RuntimeException | LinkageError failure) {
                disableTracking(failure);
                publishScene(current, epoch, null);
            }
        });
    }

    private void replayDetections(int current, int epoch, long sourceTime, List<Vision.Detection> objects) {
        long deadline = sourceTime + OnlineTracks.MAX_AGE_MS;
        if (replaying || objects.isEmpty() || SystemClock.elapsedRealtime() > deadline) return;
        // Submat headers retain the underlying pixels until the replay worker releases them.
        var frames = new ArrayList<FocusTracker.Sample>();
        try {
            for (var frame : tracker.onlineTracks().framesFrom(sourceTime)) {
                frames.add(new FocusTracker.Sample(frame.timeMs,
                        frame.gray.submat(0, frame.gray.rows(), 0, frame.gray.cols())));
            }
            if (frames.isEmpty()) return;
            replay.execute(() -> runReplay(current, epoch, sourceTime, deadline, frames, objects));
            replaying = true;
        } catch (RuntimeException | LinkageError failure) {
            for (var frame : frames) frame.gray.release();
            throw failure;
        }
    }

    private void runReplay(int current, int epoch, long sourceTime, long deadline,
                           List<FocusTracker.Sample> frames, List<Vision.Detection> objects) {
        List<OnlineTracks.Projected> result = List.of();
        long projectedAt = frames.get(frames.size() - 1).timeMs;
        try (var opticalFlow = new FocusTracker()) {
            if (current == session && epoch == sceneEpoch && SystemClock.elapsedRealtime() <= deadline) {
                result = OnlineTracks.project(opticalFlow, frames, objects);
            }
        } catch (RuntimeException | LinkageError failure) {
            android.util.Log.w("OnlineVision", "Could not replay the adapter boxes", failure);
        } finally {
            for (var frame : frames) frame.gray.release();
        }
        var projected = result;
        try {
            capture.execute(() -> {
                replaying = false;
                if (projected.isEmpty() || current != session || epoch != sceneEpoch || tracker == null) return;
                try {
                    var tracks = tracker.onlineTracks();
                    int accepted = tracks.observeOnline(projectedAt, projected, deadline);
                    if (accepted > 0) {
                        android.util.Log.d("OnlineVision", "Snapshot usable after "
                                + (SystemClock.elapsedRealtime() - sourceTime) + " ms · " + accepted + " objects");
                        publishScene(current, epoch, tracks.scene());
                    }
                } catch (RuntimeException | LinkageError failure) {
                    android.util.Log.w("OnlineVision", "Could not align the adapter boxes", failure);
                }
            });
        } catch (RejectedExecutionException closed) {
            // CameraFeed was closed during replay.
        }
    }

    private void publishScene(int current, int epoch, OnlineTracks.Scene scene) {
        activity.runOnUiThread(() -> {
            if (current == session && epoch == sceneEpoch) onScene.accept(scene);
        });
    }

    void focus(int id, long frameTime, RectF box) {
        int current = session;
        capture.execute(() -> {
            if (current == session && tracker != null) {
                try {
                    publishFocus(current, tracker.anchor(id, frameTime, box));
                } catch (RuntimeException | LinkageError failure) {
                    disableTracking(failure);
                }
            }
        });
    }

    void clearFocus() {
        capture.execute(() -> {
            if (tracker != null) tracker.clearFocus();
        });
    }

    private void publishFocus(int current, FocusTracker.Position position) {
        if (position != null) activity.runOnUiThread(() -> {
            if (current == session) onFocus.accept(position);
        });
    }

    private void disableTracking(Throwable failure) {
        trackingUnavailable = true;
        trackingAvailable = false;
        if (tracker != null) tracker.close();
        tracker = null;
        android.util.Log.w("CameraFeed", "Could not track the highlighted object", failure);
    }

    private void analyze(ImageProxy image, int current) {
        int epoch = sceneEpoch;
        try {
            long now = SystemClock.elapsedRealtime();
            if (current != session || epoch != captureEpoch || now - lastTrackingFrame < 24) return;
            lastTrackingFrame = now;
            int width = image.getWidth();
            int height = image.getHeight();
            var plane = image.getPlanes()[0];
            ByteBuffer bytes = plane.getBuffer();
            int rotation = image.getImageInfo().getRotationDegrees();
            var crop = image.getCropRect();
            if (!crop.intersect(0, 0, width, height)) crop.set(0, 0, width, height);
            if (!trackingUnavailable && plane.getPixelStride() == 4 && bytes.isDirect()
                    && bytes.remaining() >= (height - 1) * plane.getRowStride() + width * 4) {
                try {
                    if (tracker == null) {
                        if (!OpenCVLoader.initLocal()) throw new IllegalStateException("OpenCV did not load");
                        Core.setNumThreads(1);
                        tracker = new FocusTracker();
                        tracker.setSlowDetector(slowDetector);
                        tracker.setOnline(onlineTracking);
                        trackingAvailable = true;
                    }
                    var position = tracker.frame(bytes, width, height, plane.getRowStride(), crop, rotation, now);
                    if (onlineTracking) publishScene(current, epoch, tracker.onlineTracks().scene());
                    else publishFocus(current, position);
                } catch (RuntimeException | LinkageError failure) {
                    disableTracking(failure);
                    if (onlineTracking) publishScene(current, epoch, null);
                }
            }
            if (now - lastFrame < 56 || (scanFramesOnly && now < nextBitmapTime)) return;
            lastFrame = now;
            Bitmap bitmap;
            if (plane.getPixelStride() == 4 && plane.getRowStride() == width * 4
                    && bytes.remaining() >= width * height * 4) {
                bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
                bitmap.copyPixelsFromBuffer(bytes);
            } else {
                bitmap = paddedBitmap(bytes, width, height, plane.getRowStride(), plane.getPixelStride());
            }
            if (rotation != 0 || crop.width() != width || crop.height() != height) {
                Matrix matrix = new Matrix();
                matrix.postRotate(rotation);
                Bitmap rotated = Bitmap.createBitmap(bitmap, crop.left, crop.top,
                        crop.width(), crop.height(), matrix, false);
                if (rotated != bitmap) bitmap.recycle();
                bitmap = rotated;
            }
            Vision.Frame frame = new Vision.Frame(bitmap, now);
            activity.runOnUiThread(() -> {
                if (current == session && epoch == sceneEpoch) onFrame.accept(frame);
            });
        } catch (RuntimeException error) {
            android.util.Log.w("CameraFeed", "Could not decode camera frame", error);
        } finally {
            image.close();
        }
    }

    private Bitmap paddedBitmap(ByteBuffer bytes, int width, int height, int rowStride, int pixelStride) {
        int length = (width - 1) * pixelStride + 4;
        if (row.length < length) row = new byte[length];
        if (pixels.length < width * height) pixels = new int[width * height];
        int offset = bytes.position();
        for (int y = 0; y < height; y++) {
            bytes.position(offset + y * rowStride);
            bytes.get(row, 0, length);
            for (int x = 0; x < width; x++) {
                int start = x * pixelStride;
                pixels[y * width + x] = 0xff000000 | ((row[start] & 255) << 16)
                        | ((row[start + 1] & 255) << 8) | (row[start + 2] & 255);
            }
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888);
    }

    void stop() {
        session++;
        capture.execute(() -> {
            if (tracker != null) tracker.reset();
            lastFrame = 0;
            lastTrackingFrame = 0;
        });
        if (analysis != null) {
            analysis.clearAnalyzer();
            if (provider != null) provider.unbind(analysis, preview);
            analysis = null;
            preview = null;
        }
    }

    @Override
    public void close() {
        stop();
        capture.execute(() -> {
            if (tracker != null) tracker.close();
        });
        capture.shutdown();
        replay.shutdown();
    }
}
