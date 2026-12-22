package com.bluegrain.languagevision;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;

import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.gpu.GpuDelegate;

import java.io.BufferedReader;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

final class YoloDetector implements AutoCloseable {
    private static final int MAX_OBJECTS = 20;
    private static final float NMS_OVERLAP = .45f;
    private static final float TO_UNIT = 1f / 255;

    private final Interpreter interpreter;
    private final GpuDelegate delegate;
    private final String backend;
    private final List<String> labels;
    private final ByteBuffer input;
    private final float[][][] result;
    private final int size;
    private final Bitmap padded;
    private final Canvas canvas;
    private final int[] pixels;
    private final float[] rgb;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);

    YoloDetector(Context context, String backend) {
        this.backend = backend;
        try (var data = new BufferedReader(new InputStreamReader(context.getAssets().open("yolo_coco.txt"), StandardCharsets.UTF_8))) {
            var names = new ArrayList<String>();
            String line;
            while ((line = data.readLine()) != null) names.add(line);
            labels = List.copyOf(names);
        } catch (IOException error) {
            throw new IllegalStateException("Could not read YOLO26n labels.", error);
        }
        var options = new Interpreter.Options().setNumThreads(4).setUseXNNPACK(true);
        delegate = "GPU".equals(backend) ? new GpuDelegate(new GpuDelegate.Options()
                .setPrecisionLossAllowed(true)) : null;
        if (delegate != null) options.addDelegate(delegate);
        try {
            interpreter = new Interpreter(loadModel(context), options);
        } catch (RuntimeException | LinkageError error) {
            if (delegate != null) delegate.close();
            throw error;
        }
        size = interpreter.getInputTensor(0).shape()[2];
        int[] shape = interpreter.getOutputTensor(0).shape();
        result = new float[1][shape[1]][shape[2]];
        input = ByteBuffer.allocateDirect(size * size * 3 * Float.BYTES).order(ByteOrder.nativeOrder());
        padded = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        canvas = new Canvas(padded);
        pixels = new int[size * size];
        rgb = new float[pixels.length * 3];
    }

    private static ByteBuffer loadModel(Context context) {
        try (var asset = context.getAssets().openFd("yolo26n.tflite");
             var stream = new FileInputStream(asset.getFileDescriptor())) {
            return stream.getChannel().map(FileChannel.MapMode.READ_ONLY, asset.getStartOffset(), asset.getDeclaredLength());
        } catch (IOException error) {
            throw new IllegalStateException("Could not open YOLO26n.", error);
        }
    }

    Vision.Scan detect(Vision.Frame frame, float threshold, String calibration) {
        long start = SystemClock.elapsedRealtimeNanos();
        Bitmap image = frame.image();
        float scale = Math.min(size / (float) image.getWidth(), size / (float) image.getHeight());
        int width = Math.round(image.getWidth() * scale);
        int height = Math.round(image.getHeight() * scale);
        int left = (size - width) / 2;
        int top = (size - height) / 2;
        canvas.drawColor(0xff727272);
        canvas.drawBitmap(image, null, new Rect(left, top, left + width, top + height), paint);
        padded.getPixels(pixels, 0, size, 0, 0, size, size);
        int area = pixels.length;
        for (int index = 0; index < area; index++) {
            int pixel = pixels[index];
            rgb[index] = (pixel >> 16 & 255) * TO_UNIT;
            rgb[area + index] = (pixel >> 8 & 255) * TO_UNIT;
            rgb[2 * area + index] = (pixel & 255) * TO_UNIT;
        }
        input.rewind();
        input.asFloatBuffer().put(rgb);
        interpreter.run(input, result);
        List<Vision.Detection> candidates = new ArrayList<>();
        float[][] rows = result[0];
        for (int index = 0; index < rows[0].length; index++) {
            int category = -1;
            float score = threshold;
            for (int label = 0; label < labels.size(); label++) {
                float value = rows[label + 4][index];
                if (value > score) {
                    score = value;
                    category = label;
                }
            }
            if (category < 0) continue;
            float x = rows[0][index] * size - left;
            float y = rows[1][index] * size - top;
            float w = rows[2][index] * size * .5f;
            float h = rows[3][index] * size * .5f;
            var box = new RectF(unit((x - w) / width), unit((y - h) / height),
                    unit((x + w) / width), unit((y + h) / height));
            if (!box.isEmpty()) candidates.add(new Vision.Detection(labels.get(category), score, box, Map.of()));
        }
        candidates.sort(Comparator.comparingDouble(Vision.Detection::score).reversed());
        var objects = new ArrayList<Vision.Detection>();
        candidate: for (var detection : candidates) {
            for (var prior : objects) {
                if (prior.label().equals(detection.label()) && Vision.iou(prior.box(), detection.box()) > NMS_OVERLAP) {
                    continue candidate;
                }
            }
            objects.add(detection);
            if (objects.size() == MAX_OBJECTS) break;
        }
        return new Vision.Scan(List.copyOf(objects), backend, Vision.elapsed(start), calibration);
    }

    private static float unit(float value) {
        return Math.max(0, Math.min(value, 1));
    }

    @Override
    public void close() {
        try {
            interpreter.close();
        } finally {
            if (delegate != null) delegate.close();
            padded.recycle();
        }
    }
}
