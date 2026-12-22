package com.bluegrain.languagevision;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.RectF;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/** Keeps a name associated with a visible object as detector results change order. */
final class ObjectNarration {
    private static final long TRACK_GAP_MS = 2200;
    private static final long STABLE_MS = 350;
    private static final int APPEARANCE_GRID = 6;
    private static final int MAX_APPEARANCE_DIFFERENCE = 20 * APPEARANCE_GRID * APPEARANCE_GRID * 3;

    enum SceneState { SEARCHING, CHECKING, NAMED }

    static final class Target {
        Vision.Detection object;
        final long firstSeen;
        long lastSeen;
        int index;
        boolean named;
        boolean focusLost;
        int[] appearance;
        boolean local = true;
        String displayedCaption = "";

        Target(Vision.Detection object, long timeMs, int index) {
            this.object = object;
            this.firstSeen = timeMs;
            this.lastSeen = timeMs;
            this.index = index;
        }
    }

    private final ArrayList<Target> targets = new ArrayList<>();
    private final HashMap<Long, Target> tracked = new HashMap<>();
    private Vision.Frame latest;
    private Target startingSpeech;
    private boolean useTracks;
    private long trackGapMs = TRACK_GAP_MS;
    private boolean parallel;
    private long lastCompleteParallelAt = -1;
    private final Set<Target> lastCompleteParallelScene = new HashSet<>();
    private boolean lastCompleteHadUnnameable;
    private long focusLostAt = -1;

    void setSlowDetector(boolean slow) {
        trackGapMs = slow ? 12_000 : TRACK_GAP_MS;
    }

    void setParallel(boolean enabled) {
        parallel = enabled;
    }

    void onParallelDetectorResults(Vision.Frame frame, Vision.Run fast, Vision.Run wide, String language) {
        if (fast == null || wide == null) return;
        finishParallelScan(frame, fast.scan() != null || wide.scan() != null, language);
    }

    void finishParallelScan(Vision.Frame frame, boolean hasUsableResult, String language) {
        clearParallelEvidence();
        if (!hasUsableResult || latest != frame || !freshAfterFocusLoss(frame.timeMs())) return;
        lastCompleteParallelAt = frame.timeMs();
        for (Target target : targets) {
            if (target.index < 0) continue;
            lastCompleteParallelScene.add(target);
            if (!nameAvailable(target, language)) lastCompleteHadUnnameable = true;
        }
    }

    void lostFocus(long timeMs) {
        focusLostAt = Math.max(focusLostAt, timeMs);
        if (parallel && lastCompleteParallelAt < focusLostAt) clearParallelEvidence();
    }

    void reserveSpeech(Target target) {
        startingSpeech = target;
    }

    void releaseSpeech() {
        startingSpeech = null;
    }

    void update(List<Vision.Detection> objects, Vision.Frame frame) {
        update(objects, frame, null, null);
    }

    void update(List<Vision.Detection> objects, Vision.Frame frame, Target spoken, RectF tracked) {
        useTracks = false;
        boolean newFrame = latest != frame;
        latest = frame;
        long timeMs = frame.timeMs();
        for (Target target : targets) {
            target.index = -1;
            if (newFrame) target.focusLost = false;
        }
        targets.removeIf(target -> target != spoken && target != startingSpeech && !target.named
                && timeMs - target.lastSeen > trackGapMs);
        if (spoken != null) {
            RectF anchor = tracked == null ? spoken.object.box() : tracked;
            float best = tracked == null ? .46f : .28f;
            int match = -1;
            for (int index = 0; index < objects.size(); index++) {
                var object = objects.get(index);
                if (!matches(spoken, object, anchor, frame)) continue;
                float overlap = Vision.iou(anchor, object.box());
                if (overlap <= best) continue;
                if (tracked == null && spoken.appearance != null
                        && appearanceDifference(spoken.appearance, appearance(frame.image(), object.box()))
                        >= MAX_APPEARANCE_DIFFERENCE) continue;
                best = overlap;
                match = index;
            }
            if (match >= 0) observe(spoken, objects.get(match), timeMs, match, true);
        }
        for (int index = 0; index < objects.size(); index++) {
            if (spoken != null && index == spoken.index) continue;
            Vision.Detection object = objects.get(index);
            Target match = null;
            float best = 0;
            for (Target target : targets) {
                if (target == spoken || target.index >= 0 || target.lastSeen < 0 || timeMs - target.lastSeen > trackGapMs
                        || !matches(target, object, target.object.box(), frame)) continue;
                float overlap = Vision.iou(target.object.box(), object.box());
                if (overlap > Math.max(best, target.named ? .16f : .25f)) {
                    match = target;
                    best = overlap;
                }
            }
            if (match == null) {
                targets.add(new Target(object, timeMs, index));
            } else {
                observe(match, object, timeMs, index, match.named);
            }
        }
    }

    void updateTracked(OnlineTracks.Scene scene, Vision.Frame frame) {
        useTracks = true;
        latest = frame;
        var visible = scene.objects();
        for (Target target : targets) target.index = -1;
        for (int index = 0; index < visible.size(); index++) {
            var item = visible.get(index);
            Target target = tracked.get(item.id());
            if (target == null) {
                target = new Target(item.object(), scene.timeMs(), index);
                targets.add(target);
                tracked.put(item.id(), target);
            }
            target.object = item.object();
            target.local = item.local();
            target.lastSeen = scene.timeMs();
            target.index = index;
        }
        tracked.values().removeIf(target -> target.index < 0 && scene.timeMs() - target.lastSeen > TRACK_GAP_MS);
        // Retain named appearances for camera restarts, independent of the on-device tracks.
        targets.removeIf(target -> target != startingSpeech && !target.named && target.index < 0
                && !tracked.containsValue(target));
    }

    private boolean sameLabel(Vision.Detection first, Vision.Detection second) {
        return parallel || useTracks ? ParallelDetections.sameLabel(first, second)
                : first.label().equalsIgnoreCase(second.label());
    }

    private boolean matches(Target target, Vision.Detection object, RectF anchor, Vision.Frame frame) {
        if (sameLabel(target.object, object)) return true;
        if (!parallel || !ParallelDetections.samePosition(anchor, object.box())) return false;
        return target.appearance != null
                && appearanceDifference(target.appearance, appearance(frame.image(), object.box()))
                < MAX_APPEARANCE_DIFFERENCE;
    }

    private static void observe(Target target, Vision.Detection object, long timeMs, int index,
                                boolean keepName) {
        target.object = keepName && !target.object.label().equalsIgnoreCase(object.label())
                ? new Vision.Detection(target.object.label(), object.score(), object.box(), target.object.translations())
                : object;
        target.lastSeen = timeMs;
        target.index = index;
    }

    Target next(String language) {
        return next(language, true);
    }

    Target next(String language, boolean waitForAnotherDetection) {
        return next(language, waitForAnotherDetection, false);
    }

    Target next(String language, boolean waitForAnotherDetection, boolean localOnly) {
        if (latest == null && !useTracks) return null;
        var pending = targets.stream()
                .filter(target -> !target.named && canName(target, language))
                .filter(target -> !localOnly || target.local)
                .filter(target -> !waitForAnotherDetection || latest.timeMs() - target.firstSeen >= STABLE_MS)
                .sorted(Comparator.comparingDouble((Target target) -> target.object.box().centerX())
                        .thenComparingDouble(target -> target.object.box().centerY()))
                .collect(Collectors.toList());
        for (Target target : pending) {
            if (latest == null || !reconnectNamedAppearance(target)) return target;
        }
        return null;
    }

    private boolean reconnectNamedAppearance(Target target) {
        target.appearance = appearance(latest.image(), target.object.box());
        Target prior = findNamed(target);
        if (prior == null) return false;
        if (useTracks) {
            // Continue the named identity after its old track expires or the camera restarts.
            tracked.replaceAll((id, value) -> value == target ? prior : value);
            prior.local = target.local;
            prior.appearance = target.appearance;
            prior.displayedCaption = "";
        }
        observe(prior, target.object, target.lastSeen, target.index, !useTracks);
        if (lastCompleteParallelScene.remove(target)) lastCompleteParallelScene.add(prior);
        targets.remove(target);
        return true;
    }

    Target pendingCaption() {
        for (Target target : targets) {
            String detail = target.object.caption();
            if (target.index >= 0 && target.named && !detail.isBlank()
                    && !detail.equals(target.displayedCaption)) return target;
        }
        return null;
    }

    SceneState sceneState(String language) {
        return sceneState(language, null);
    }

    SceneState sceneState(String language, Target verifying) {
        if (latest != null && !freshAfterFocusLoss(latest.timeMs())) return SceneState.SEARCHING;
        if (verifying != null) {
            return freshAfterFocusLoss(verifying.lastSeen) ? SceneState.CHECKING : SceneState.SEARCHING;
        }
        boolean partial = parallel && (latest == null || latest.timeMs() != lastCompleteParallelAt);
        boolean namedVisible = false;
        boolean unconfirmedVisible = false;
        boolean newInPartialScene = false;
        for (Target target : targets) {
            if (target.index < 0) continue;
            if (!canName(target, language)) {
                unconfirmedVisible = true;
            } else if (!target.named) {
                return SceneState.CHECKING;
            } else {
                namedVisible = true;
                if (partial && !lastCompleteParallelScene.contains(target)) newInPartialScene = true;
            }
        }
        if (!namedVisible || unconfirmedVisible) return SceneState.SEARCHING;
        if (newInPartialScene) return SceneState.CHECKING;
        if (partial) {
            if (lastCompleteHadUnnameable) return SceneState.SEARCHING;
            // One detector may omit subjects that only its partner confirmed.
            for (Target target : lastCompleteParallelScene) {
                if (!nameAvailable(target, language)) return SceneState.SEARCHING;
                if (!target.named) return SceneState.CHECKING;
            }
        }
        return SceneState.NAMED;
    }

    private boolean freshAfterFocusLoss(long timeMs) {
        // The camera timestamps detections and tracking samples from the same image together.
        return timeMs >= 0 && timeMs >= focusLostAt;
    }

    private static boolean canName(Target target, String language) {
        return target.index >= 0 && nameAvailable(target, language);
    }

    private static boolean nameAvailable(Target target, String language) {
        return !target.focusLost && !Words.noun(target.object, language).isBlank();
    }

    private Target findNamed(Target candidate) {
        Target match = null;
        int best = MAX_APPEARANCE_DIFFERENCE;
        for (Target prior : targets) {
            if (!prior.named || prior.index >= 0 || prior.appearance == null
                    || useTracks && prior.lastSeen >= 0 && (tracked.containsValue(prior)
                    || Vision.iou(prior.object.box(), candidate.object.box()) < .35f)
                    || !sameLabel(prior.object, candidate.object)) continue;
            int difference = appearanceDifference(candidate.appearance, prior.appearance);
            if (difference < best) {
                best = difference;
                match = prior;
            }
        }
        return match;
    }

    private static int appearanceDifference(int[] first, int[] second) {
        int difference = 0;
        for (int i = 0; i < first.length; i++) difference += Math.abs(first[i] - second[i]);
        return difference;
    }

    private static int[] appearance(Bitmap image, RectF box) {
        int[] result = new int[APPEARANCE_GRID * APPEARANCE_GRID * 3];
        int i = 0;
        for (int row = 0; row < APPEARANCE_GRID; row++) {
            float y = box.top + box.height() * (.15f + .70f * (row + .5f) / APPEARANCE_GRID);
            for (int col = 0; col < APPEARANCE_GRID; col++) {
                float x = box.left + box.width() * (.15f + .70f * (col + .5f) / APPEARANCE_GRID);
                int pixel = image.getPixel(pixelIndex(x, image.getWidth()), pixelIndex(y, image.getHeight()));
                result[i++] = Color.red(pixel);
                result[i++] = Color.green(pixel);
                result[i++] = Color.blue(pixel);
            }
        }
        return result;
    }

    private static int pixelIndex(float coordinate, int size) {
        return Math.max(0, Math.min(size - 1, (int) (coordinate * size)));
    }

    void retainNamed() {
        latest = null;
        tracked.clear();
        useTracks = false;
        clearSceneEvidence();
        targets.removeIf(target -> target != startingSpeech && !target.named);
        for (Target target : targets) {
            target.index = -1;
            target.lastSeen = -1;
            target.object = target.object.positioned(target.object.box(), "");
        }
    }

    void clear() {
        latest = null;
        releaseSpeech();
        tracked.clear();
        useTracks = false;
        targets.clear();
        clearSceneEvidence();
    }

    private void clearSceneEvidence() {
        clearParallelEvidence();
        focusLostAt = -1;
    }

    private void clearParallelEvidence() {
        lastCompleteParallelAt = -1;
        lastCompleteParallelScene.clear();
        lastCompleteHadUnnameable = false;
    }
}
