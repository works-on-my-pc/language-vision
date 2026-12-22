package com.bluegrain.languagevision;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageDecoder;
import android.media.MediaMetadataRetriever;
import android.net.Uri;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

final class Clips {
    private final File directory;

    Clips(Context context) {
        directory = new File(context.getFilesDir(), "clips");
    }

    static List<Vision.Frame> readMedia(Context context, Uri uri) throws IOException {
        String mime = context.getContentResolver().getType(uri);
        if (mime != null && mime.startsWith("video/")) return readVideo(context, uri);
        Bitmap image;
        if (android.os.Build.VERSION.SDK_INT >= 28) {
            image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.getContentResolver(), uri),
                    (decoder, info, source) -> {
                        var size = info.getSize();
                        float factor = Math.min(1, 640f / Math.max(size.getWidth(), size.getHeight()));
                        decoder.setTargetSize(Math.max(1, Math.round(size.getWidth() * factor)),
                                Math.max(1, Math.round(size.getHeight() * factor)));
                        decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    });
        } else {
            var bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (var stream = context.getContentResolver().openInputStream(uri)) {
                BitmapFactory.decodeStream(stream, null, bounds);
            }
            var options = new BitmapFactory.Options();
            options.inSampleSize = Math.max(1, Integer.highestOneBit(
                    Math.max(bounds.outWidth, bounds.outHeight) / 640));
            try (var stream = context.getContentResolver().openInputStream(uri)) {
                image = BitmapFactory.decodeStream(stream, null, options);
            }
        }
        if (image == null) throw new IOException("Could not read the image");
        return List.of(new Vision.Frame(scaled(image), 0));
    }

    private static List<Vision.Frame> readVideo(Context context, Uri uri) throws IOException {
        try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(context, uri);
            long duration = Long.parseLong(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            int width = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            long end = Math.max(0, duration - 40);
            long start = Math.max(0, end - 3000);
            int samples = Math.max(1, (int) ((end - start) / 270) + 1);
            float factor = Math.min(1, 640f / Math.max(width, height));
            List<Vision.Frame> frames = new ArrayList<>();
            for (int i = 0; i < samples; i++) {
                long time = samples == 1 ? end : start + (end - start) * i / (samples - 1);
                Bitmap frame = retriever.getScaledFrameAtTime(time * 1000, MediaMetadataRetriever.OPTION_CLOSEST,
                        Math.max(1, Math.round(width * factor)), Math.max(1, Math.round(height * factor)));
                if (frame != null) frames.add(new Vision.Frame(frame, time - start));
            }
            if (frames.isEmpty()) throw new IOException("Could not read frames from the video");
            return List.copyOf(frames);
        }
    }

    static Bitmap scaled(Bitmap image) {
        int longest = Math.max(image.getWidth(), image.getHeight());
        if (longest <= 640) return image;
        float factor = 640f / longest;
        return Bitmap.createScaledBitmap(image, Math.max(1, Math.round(image.getWidth() * factor)),
                Math.max(1, Math.round(image.getHeight() * factor)), true);
    }

    File[] saved() {
        File[] files = directory.listFiles(file -> file.isDirectory()
                && new File(file, "frames.json").isFile());
        if (files == null) return new File[0];
        Arrays.sort(files, Comparator.comparing(File::getName).reversed());
        return files;
    }

    String name(File file) {
        String iso = file.getName().substring(0, 19);
        return "Clip " + iso.substring(5, 10) + " at " + iso.substring(11, 19).replace('-', ':');
    }

    File save(List<Vision.Frame> frames) throws Exception {
        if (!directory.isDirectory() && !directory.mkdirs()) throw new IOException("Could not create clip storage");
        String time = new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(new Date());
        File clip = new File(directory, time + "-" + UUID.randomUUID().toString().substring(0, 8));
        if (!clip.mkdir()) throw new IOException("Could not create the clip");
        try {
            JSONArray times = new JSONArray();
            long start = frames.get(0).timeMs();
            for (int i = 0; i < frames.size(); i++) {
                try (var stream = new FileOutputStream(new File(clip, i + ".png"))) {
                    if (!frames.get(i).image().compress(Bitmap.CompressFormat.PNG, 100, stream)) {
                        throw new IOException("Could not save a frame");
                    }
                }
                times.put(frames.get(i).timeMs() - start);
            }
            Files.write(new File(clip, "frames.json").toPath(),
                    new JSONObject().put("times", times).toString().getBytes(StandardCharsets.UTF_8));
            return clip;
        } catch (Exception error) {
            File[] files = clip.listFiles();
            if (files != null) for (File file : files) file.delete();
            clip.delete();
            throw error;
        }
    }

    List<Vision.Frame> open(File clip) throws Exception {
        var metadata = new JSONObject(new String(Files.readAllBytes(new File(clip, "frames.json").toPath()),
                StandardCharsets.UTF_8));
        JSONArray times = metadata.getJSONArray("times");
        List<Vision.Frame> frames = new ArrayList<>();
        for (int i = 0; i < times.length(); i++) {
            Bitmap frame = BitmapFactory.decodeFile(new File(clip, i + ".png").getPath());
            if (frame == null) throw new IOException("A saved frame is missing");
            frames.add(new Vision.Frame(frame, times.getLong(i)));
        }
        if (frames.isEmpty()) throw new IOException("The saved clip is empty");
        return List.copyOf(frames);
    }
}
