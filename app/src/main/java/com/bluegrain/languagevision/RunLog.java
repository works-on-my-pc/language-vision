package com.bluegrain.languagevision;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class RunLog {
    record Entry(Vision.Settings settings, Vision.Run run) {}

    private final List<Entry> items = new ArrayList<>();
    private String expectedObject = "";
    private String expectedAction = "";

    void clear() {
        items.clear();
        expectedObject = "";
        expectedAction = "";
    }

    void add(Vision.Settings settings, Vision.Run run) {
        items.add(new Entry(settings, run));
    }

    List<Entry> entries() {
        return List.copyOf(items);
    }

    void expectations(String object, String action) {
        expectedObject = object.trim();
        expectedAction = action.trim();
    }

    String expectedObject() { return expectedObject; }
    String expectedAction() { return expectedAction; }

    private static boolean equal(String a, String b) {
        return a.trim().toLowerCase(Locale.ROOT).equals(b.trim().toLowerCase(Locale.ROOT));
    }

    String agreement(Vision.Run run) {
        var parts = new ArrayList<String>();
        if (!expectedObject.isBlank() && run.scan() != null) {
            boolean found = run.scan().objects().stream().anyMatch(object -> equal(object.label(), expectedObject));
            parts.add(found ? "Object found" : "Object missed");
        }
        if (!expectedAction.isBlank() && run.target() >= 0 && run.error().isEmpty()) {
            String actual = run.action() == null ? "" : run.action().label();
            parts.add(equal(actual, expectedAction) ? "Action matched" : "Action missed");
        }
        return String.join(" · ", parts);
    }

    String export(List<Vision.Frame> clip, String source) throws JSONException {
        JSONArray runs = new JSONArray();
        for (Entry entry : items) {
            Vision.Run run = entry.run;
            Vision.Settings settings = entry.settings;
            JSONObject item = new JSONObject().put("detector", run.model())
                    .put("backend_requested", settings.backend()).put("threshold", settings.threshold())
                    .put("language", settings.language()).put("remote_model", settings.remoteModel())
                    .put("action_model", run.actionModel()).put("action_ms", run.actionMs())
                    .put("target_index", run.target()).put("error", run.error()).put("agreement", agreement(run));
            if (run.scan() != null) {
                JSONArray detections = new JSONArray();
                for (Vision.Detection object : run.scan().objects()) detections.put(HttpModel.detection(object));
                item.put("detections", detections).put("backend_used", run.scan().backend())
                        .put("detect_ms", run.scan().ms()).put("calibration", run.scan().calibration());
            }
            if (run.action() != null) item.put("action", run.action().label());
            runs.put(item);
        }
        long duration = clip.isEmpty() ? 0 : clip.get(clip.size() - 1).timeMs() - clip.get(0).timeMs();
        return new JSONObject().put("schema_version", 1).put("input", source)
                .put("frame_count", clip.size()).put("duration_ms", duration)
                .put("expected_object", expectedObject).put("expected_action", expectedAction)
                .put("runs", runs).toString(2);
    }
}
