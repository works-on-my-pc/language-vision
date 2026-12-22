package com.bluegrain.languagevision;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.util.Log;

import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;

final class OwlDetector implements Vision.Detector, AutoCloseable {
    private static final int SIZE = 640;
    private static final int PATCH_SIZE = 16;
    private static final int PATCHES_PER_EDGE = SIZE / PATCH_SIZE;
    private static final int PIXELS = SIZE * SIZE;
    private static final int MAX_OBJECTS = 20;
    private static final int CPU_THREADS = 6;
    private static final float NMS_OVERLAP = .45f;
    private static final String MODEL = "owlv2_640.onnx";
    private static final String PROFILE_TAG = "OwlProfile";
    private static final float[][] NORMALIZED = normalization();

    private record Word(String label, Map<String, String> translations) {}

    private final List<Word> vocabulary;
    private final OrtEnvironment environment;
    private final OrtSession session;
    private final OnnxTensor imageTensor;
    private OnnxTensor patchTensor;
    private Map<String, OnnxTensor> inputs;
    private int patchRows;
    private int patchColumns;
    private int profileScans;
    private final FloatBuffer input;
    private final Bitmap padded = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888);
    private final Canvas canvas = new Canvas(padded);
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect destination = new Rect();
    private final int[] pixels = new int[PIXELS];
    private final float[] channels = new float[PIXELS * 3];

    OwlDetector(Context context) throws IOException, OrtException {
        vocabulary = readVocabulary(context);
        environment = OrtEnvironment.getEnvironment();
        input = ByteBuffer.allocateDirect(channels.length * Float.BYTES).order(ByteOrder.nativeOrder()).asFloatBuffer();
        try (var options = new OrtSession.SessionOptions();
             var asset = context.getAssets().openFd(MODEL);
             var stream = new FileInputStream(asset.getFileDescriptor())) {
            options.setIntraOpNumThreads(CPU_THREADS);
            options.addConfigEntry("session.intra_op.allow_spinning", "0");
            if ((context.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0
                    && Log.isLoggable(PROFILE_TAG, Log.DEBUG)) {
                options.enableProfiling(new File(context.getCacheDir(), "owlv2-profile").getPath());
                profileScans = 4;
            }
            var model = stream.getChannel().map(FileChannel.MapMode.READ_ONLY, asset.getStartOffset(), asset.getDeclaredLength());
            session = environment.createSession(model, options);
        }
        try {
            imageTensor = OnnxTensor.createTensor(environment, input, new long[]{1, 3, SIZE, SIZE});
        } catch (OrtException failure) {
            session.close();
            throw failure;
        }
    }

    private void selectPatches(int width, int height) throws OrtException {
        int columns = (width + PATCH_SIZE - 1) / PATCH_SIZE;
        int rows = (height + PATCH_SIZE - 1) / PATCH_SIZE;
        if (columns == patchColumns && rows == patchRows) return;

        // Index zero is the class token. Keep original square-grid positions for image patches.
        long[] selected = new long[1 + rows * columns];
        int next = 1;
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                selected[next++] = 1 + row * PATCHES_PER_EDGE + column;
            }
        }
        var updated = OnnxTensor.createTensor(environment, selected);
        if (patchTensor != null) patchTensor.close();
        patchTensor = updated;
        inputs = Map.of("image", imageTensor, "patches", updated);
        patchRows = rows;
        patchColumns = columns;
    }

    private static List<Word> readVocabulary(Context context) throws IOException {
        try (var source = new BufferedReader(new InputStreamReader(
                context.getAssets().open("owlv2_vocabulary.txt"), StandardCharsets.UTF_8))) {
            var words = new ArrayList<Word>();
            String line;
            while ((line = source.readLine()) != null) {
                String[] fields = line.split("\\|", -1);
                if (fields.length != 4) throw new IOException("Invalid OWLv2 vocabulary.");
                words.add(new Word(fields[0], Map.of("es", fields[2], "fr", fields[3])));
            }
            return List.copyOf(words);
        }
    }

    @Override
    public Vision.Scan detect(Vision.Frame frame, float threshold) throws OrtException {
        long start = SystemClock.elapsedRealtimeNanos();
        Bitmap bitmap = frame.image();
        float scale = SIZE / (float) Math.max(bitmap.getWidth(), bitmap.getHeight());
        int width = Math.max(1, Math.round(bitmap.getWidth() * scale));
        int height = Math.max(1, Math.round(bitmap.getHeight() * scale));
        selectPatches(width, height);
        destination.set(0, 0, width, height);
        canvas.drawColor(Color.BLACK);
        canvas.drawBitmap(bitmap, null, destination, paint);
        padded.getPixels(pixels, 0, SIZE, 0, 0, SIZE, SIZE);
        for (int index = 0; index < PIXELS; index++) {
            int color = pixels[index];
            channels[index] = NORMALIZED[0][color >> 16 & 255];
            channels[PIXELS + index] = NORMALIZED[1][color >> 8 & 255];
            channels[2 * PIXELS + index] = NORMALIZED[2][color & 255];
        }
        input.rewind();
        input.put(channels).rewind();
        long prepared = SystemClock.elapsedRealtimeNanos();

        List<Vision.Detection> candidates = new ArrayList<>();
        long inferred;
        try (var prediction = session.run(inputs)) {
            inferred = SystemClock.elapsedRealtimeNanos();
            float[][] boxes = ((float[][][]) prediction.get(0).getValue())[0];
            float[][] scores = ((float[][][]) prediction.get(1).getValue())[0];
            if (boxes.length != patchRows * patchColumns || scores.length != boxes.length
                    || scores[0].length != vocabulary.size()) {
                throw new IllegalStateException("OWLv2 output and app vocabulary do not match.");
            }
            for (int index = 0; index < boxes.length; index++) {
                float confidence = -1;
                int label = 0;
                for (int category = 0; category < vocabulary.size(); category++) {
                    float score = scores[index][category];
                    if (score > confidence) {
                        confidence = score;
                        label = category;
                    }
                }
                if (confidence < threshold) continue;
                float[] box = boxes[index];
                float halfWidth = box[2] / 2;
                float halfHeight = box[3] / 2;
                RectF bounds = new RectF(
                        unit((box[0] - halfWidth) * SIZE / width), unit((box[1] - halfHeight) * SIZE / height),
                        unit((box[0] + halfWidth) * SIZE / width), unit((box[1] + halfHeight) * SIZE / height));
                if (bounds.isEmpty()) continue;
                Word word = vocabulary.get(label);
                candidates.add(new Vision.Detection(word.label(), confidence, bounds, word.translations()));
            }
        }
        candidates.sort(Comparator.comparingDouble(Vision.Detection::score).reversed());
        var objects = new ArrayList<Vision.Detection>();
        next: for (var candidate : candidates) {
            for (var previous : objects) {
                if (previous.label().equals(candidate.label()) && Vision.iou(previous.box(), candidate.box()) > NMS_OVERLAP) {
                    continue next;
                }
            }
            objects.add(candidate);
            if (objects.size() == MAX_OBJECTS) break;
        }
        long finished = SystemClock.elapsedRealtimeNanos();
        Log.d("OwlTiming", String.format(Locale.US, "Preprocess %.1f ms, inference %.1f ms, postprocess %.1f ms, %d patches",
                (prepared - start) / 1_000_000.0, (inferred - prepared) / 1_000_000.0,
                (finished - inferred) / 1_000_000.0, patchRows * patchColumns));
        if (profileScans > 0 && --profileScans == 0) {
            try {
                Log.d(PROFILE_TAG, "Saved " + session.endProfiling());
            } catch (OrtException failure) {
                Log.w(PROFILE_TAG, "Could not save inference profile", failure);
            }
        }
        return new Vision.Scan(List.copyOf(objects), "CPU", (finished - start) / 1_000_000.0, "");
    }

    private static float unit(float value) {
        return Math.max(0, Math.min(1, value));
    }

    private static float[][] normalization() {
        float[] means = {.48145466f, .4578275f, .40821073f};
        float[] deviations = {.26862954f, .26130258f, .27577711f};
        float[][] table = new float[3][256];
        for (int channel = 0; channel < table.length; channel++) {
            for (int value = 0; value < table[channel].length; value++) {
                table[channel][value] = (value / 255f - means[channel]) / deviations[channel];
            }
        }
        return table;
    }

    @Override
    public void close() throws OrtException {
        try {
            if (patchTensor != null) patchTensor.close();
            imageTensor.close();
            session.close();
        } finally {
            padded.recycle();
        }
    }
}
