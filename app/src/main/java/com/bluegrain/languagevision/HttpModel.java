package com.bluegrain.languagevision;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class HttpModel {
    static final String ONLINE_ENDPOINT = "http://127.0.0.1:8767/detect";
    private static final String ONLINE_MODEL = "gemini-3.1-flash-lite";

    private HttpModel() {}

    static List<Vision.Detection> detect(Vision.Settings settings, Vision.Frame frame, float threshold, boolean live)
            throws Exception {
        JSONObject request = base(settings, "detect")
                .put("threshold", threshold).put("frames", new JSONArray().put(frame(frame, frame.timeMs())));
        return detections(post(settings.detectionUrl(), request, live ? 4000 : 12000),
                threshold, 20, false);
    }

    static String onlineEndpoint(String standaloneDetection, String standaloneAction, String online) {
        if (!online.isBlank()) return online;
        return standaloneDetection.isBlank() && standaloneAction.isBlank() ? ONLINE_ENDPOINT : "";
    }

    static String onlineEndpoint(Vision.Settings settings) {
        return onlineEndpoint(settings.detectionUrl(), settings.actionUrl(), settings.onlineDetectionUrl());
    }

    static boolean canUploadOnline(Vision.Settings settings) {
        if (!Vision.ONLINE.equals(settings.detector())) return false;
        String endpoint = onlineEndpoint(settings);
        return !endpoint.isBlank() && endpoint.equals(settings.onlineConsentEndpoint());
    }

    static Optional<List<Vision.Detection>> onlineDetect(Vision.Settings settings, Vision.Frame snapshot,
                                                         OnlineRequests.Upload upload) throws Exception {
        return onlineDetect(settings, snapshot, upload, () -> {});
    }

    static Optional<List<Vision.Detection>> onlineDetect(Vision.Settings settings, Vision.Frame snapshot,
                                                         OnlineRequests.Upload upload, Runnable beforeBody) throws Exception {
        if (!canUploadOnline(settings) || !upload.canPrepare()) return Optional.empty();
        Bitmap original = snapshot.image();
        int longest = Math.max(original.getWidth(), original.getHeight());
        Bitmap image = original;
        if (longest > 640) {
            image = Bitmap.createScaledBitmap(original, Math.max(1, Math.round(original.getWidth() * 640f / longest)),
                    Math.max(1, Math.round(original.getHeight() * 640f / longest)), true);
        }
        JSONObject request;
        try {
            request = base(settings, "detect").put("model", ONLINE_MODEL).put("threshold", 0)
                    .put("frames", new JSONArray().put(frame(new Vision.Frame(image, snapshot.timeMs()), snapshot.timeMs())));
        } finally {
            if (image != original) image.recycle();
        }
        String endpoint = onlineEndpoint(settings);
        JSONObject response = post(endpoint, request, 4000, upload, beforeBody);
        return response == null ? Optional.empty() : Optional.of(detections(response, 0, 6, true));
    }

    private static List<Vision.Detection> detections(JSONObject response, float threshold, int limit, boolean captions)
            throws JSONException {
        JSONArray result = response.getJSONArray("detections");
        var detections = new ArrayList<Vision.Detection>();
        for (int i = 0; i < result.length(); i++) {
            JSONObject item = result.getJSONObject(i);
            String label = normalizedText(item.getString("label"), 120);
            double score = item.getDouble("score");
            if (!Double.isFinite(score) || score < 0 || score > 1) {
                throw new JSONException("Detection score must be between zero and one");
            }
            JSONArray box = item.getJSONArray("box");
            RectF bounds = new RectF(coordinate(box, 0), coordinate(box, 1),
                    coordinate(box, 2), coordinate(box, 3));
            if (bounds.isEmpty()) throw new JSONException("Detection box must have positive area");
            if (score >= threshold && !label.isEmpty()) {
                String caption = captions ? normalizedText(item.optString("caption", ""), 160) : "";
                detections.add(new Vision.Detection(label, (float) score, bounds, translations(item), caption));
            }
        }
        detections.sort(Comparator.comparingDouble(Vision.Detection::score).reversed());
        return List.copyOf(detections.subList(0, Math.min(limit, detections.size())));
    }

    static Vision.Action action(Vision.Settings settings, List<Vision.Frame> frames, Vision.Detection target)
            throws Exception {
        return action(settings, frames, target, 30000);
    }

    static Vision.Action liveAction(Vision.Settings settings, List<Vision.Frame> frames, Vision.Detection target)
            throws Exception {
        return action(settings, frames, target, 4000);
    }

    private static Vision.Action action(Vision.Settings settings, List<Vision.Frame> frames, Vision.Detection target,
                                        int timeoutMs) throws Exception {
        JSONArray input = new JSONArray();
        int count = Math.min(frames.size(), 8);
        for (int i = 0; i < count; i++) {
            int index = count == 1 ? 0 : Math.round(i * (frames.size() - 1f) / (count - 1));
            input.put(frame(frames.get(index), frames.get(0).timeMs()));
        }
        JSONObject request = base(settings, "action").put("frames", input).put("target", detection(target));
        JSONObject response = post(settings.actionUrl(), request, timeoutMs);
        if (response.isNull("action")) return null;
        JSONObject action = response.getJSONObject("action");
        String label = normalizedText(action.getString("label"), 160);
        return label.isEmpty() ? null : new Vision.Action(label, translations(action));
    }

    private static JSONObject base(Vision.Settings settings, String task) throws JSONException {
        return new JSONObject().put("schema_version", 1).put("task", task)
                .put("model", settings.remoteModel()).put("language", settings.language());
    }

    static JSONObject detection(Vision.Detection detection) throws JSONException {
        RectF box = detection.box();
        return new JSONObject().put("label", detection.label()).put("score", detection.score())
                .put("box", new JSONArray().put(box.left).put(box.top).put(box.right).put(box.bottom))
                .put("translations", new JSONObject(detection.translations()));
    }

    private static JSONObject frame(Vision.Frame frame, long start) throws JSONException {
        Bitmap image = frame.image();
        var data = new ByteArrayOutputStream();
        if (!image.compress(Bitmap.CompressFormat.JPEG, 76, data)) {
            throw new JSONException("Could not encode frame as JPEG");
        }
        return new JSONObject().put("time_ms", frame.timeMs() - start)
                .put("width", image.getWidth()).put("height", image.getHeight())
                .put("jpeg", Base64.encodeToString(data.toByteArray(), Base64.NO_WRAP));
    }

    static URI endpointUri(String endpoint) {
        try {
            URI uri = URI.create(endpoint);
            int port = uri.getPort();
            if (("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && (port == -1 || (port > 0 && port <= 65535))) return uri;
        } catch (IllegalArgumentException ignored) {
            // The caller reports the invalid endpoint.
        }
        return null;
    }

    private static JSONObject post(String endpoint, JSONObject payload, int timeoutMs) throws Exception {
        return post(endpoint, payload, timeoutMs, null, () -> {});
    }

    private static JSONObject post(String endpoint, JSONObject payload, int timeoutMs,
                                   OnlineRequests.Upload upload, Runnable beforeBody) throws Exception {
        if (endpoint.isBlank()) throw new IOException("Set the adapter URL in Configure");
        URI uri = endpointUri(endpoint);
        if (uri == null) throw new IOException("Use an HTTP or HTTPS adapter URL");
        HttpURLConnection request = (HttpURLConnection) uri.toURL().openConnection();
        try {
            if (upload != null && !upload.attach(request)) return null;
            request.setInstanceFollowRedirects(false);
            request.setConnectTimeout(3500);
            request.setReadTimeout(timeoutMs);
            request.setRequestMethod("POST");
            request.setRequestProperty("Content-Type", "application/json");
            request.setRequestProperty("Accept", "application/json");
            request.setDoOutput(true);
            byte[] encoded = payload.toString().getBytes(StandardCharsets.UTF_8);
            request.setFixedLengthStreamingMode(encoded.length);
            if (upload != null && !upload.canPrepare()) return null;
            var output = request.getOutputStream();
            beforeBody.run();
            if (upload != null && !upload.commitBody()) return null;
            try (output) {
                output.write(encoded);
            }
            int status = request.getResponseCode();
            if (status < 200 || status >= 300) throw new IOException("Adapter returned HTTP " + status);
            try (var stream = request.getInputStream(); var buffer = new ByteArrayOutputStream()) {
                byte[] chunk = new byte[8192];
                int length;
                while ((length = stream.read(chunk)) != -1) {
                    if (upload != null && upload.cancelled()) return null;
                    if (buffer.size() + length > 256_000) throw new IOException("Adapter response is too large");
                    buffer.write(chunk, 0, length);
                }
                return new JSONObject(buffer.toString(StandardCharsets.UTF_8.name()));
            }
        } finally {
            request.disconnect();
        }
    }

    private static float coordinate(JSONArray box, int index) throws JSONException {
        double value = box.getDouble(index);
        if (!Double.isFinite(value) || value < 0 || value > 1) {
            throw new JSONException("Box coordinates must be between zero and one");
        }
        return (float) value;
    }

    private static String normalizedText(String value, int length) {
        String text = value.replaceAll("\\s+", " ").trim();
        return text.substring(0, Math.min(text.length(), length));
    }

    private static Map<String, String> translations(JSONObject source) {
        JSONObject translations = source.optJSONObject("translations");
        if (translations == null) return Map.of();
        Map<String, String> result = new HashMap<>();
        for (var keys = translations.keys(); keys.hasNext();) {
            String language = keys.next();
            String value = normalizedText(translations.optString(language, ""), 180);
            if (!value.isEmpty()) result.put(language, value);
        }
        return Map.copyOf(result);
    }
}
