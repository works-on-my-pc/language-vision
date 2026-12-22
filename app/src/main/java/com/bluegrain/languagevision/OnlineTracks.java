package com.bluegrain.languagevision;

import android.graphics.RectF;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;

/** Associates detections after projecting their boxes into the same live frame. */
final class OnlineTracks {
    static final long MAX_AGE_MS = 4000;
    private static final long LOCAL_HOLD_MS = 250;
    private static final long LOCAL_REFRESH_MS = 750;
    private static final long ONLINE_REFRESH_MS = 5500;
    private static final int MAX_TRACKS = 12;

    record Visible(long id, Vision.Detection object, boolean local) {}
    record Scene(long timeMs, float aspect, List<Visible> objects, boolean localScanned) {}
    record Projected(Vision.Detection object, FocusTracker.Flow flow) {}
    private record Observation(Vision.Detection object, FocusTracker.Flow flow, RectF box) {}

    private static final class Track {
        final long id;
        Vision.Detection object;
        FocusTracker.Flow flow;
        long observedAt;
        boolean local;
        boolean visible = true;

        Track(long id, Observation observation, long timeMs, boolean local) {
            this.id = id;
            this.local = local;
            observe(observation, timeMs, observation.object.caption());
        }

        void observe(Observation observation, long timeMs, String caption) {
            object = observation.object.positioned(observation.box, caption);
            flow = observation.flow;
            observedAt = timeMs;
            visible = true;
        }
    }

    private final FocusTracker tracker;
    private final ArrayList<Track> tracks = new ArrayList<>();
    private long nextId;
    private boolean localScanned;

    OnlineTracks(FocusTracker tracker) {
        this.tracker = tracker;
    }

    void advance(FocusTracker.Sample prior, FocusTracker.Sample current) {
        if (prior == null) return;
        for (Track track : tracks) {
            long age = current.timeMs - track.observedAt;
            boolean untextured = track.flow != null && track.flow.features().length < FocusTracker.MIN_POINTS;
            if (track.flow != null) track.flow = tracker.move(prior, current, track.flow);
            if (track.flow != null) {
                track.object = track.object.positioned(
                        FocusTracker.normalized(current, track.flow.box()), track.object.caption());
            }
            track.visible = track.flow != null && age <= (track.local ? LOCAL_REFRESH_MS : ONLINE_REFRESH_MS)
                    || track.local && untextured && age <= LOCAL_HOLD_MS;
            if (track.visible && track.flow == null) {
                // Recent YOLO observations can cover a textureless object until the next scan.
                track.flow = tracker.start(current, track.object.box());
            }
        }
        tracks.removeIf(track -> !track.visible && (!track.local || current.timeMs - track.observedAt > LOCAL_REFRESH_MS));
    }

    void observeLocal(long sourceTime, List<Vision.Detection> objects) {
        localScanned = true;
        var current = tracker.history().peekLast();
        var frames = framesFrom(sourceTime);
        if (frames.isEmpty()) return;
        var projected = new ArrayList<Projected>();
        for (Vision.Detection object : objects.subList(0, Math.min(MAX_TRACKS, objects.size()))) {
            var seed = tracker.start(frames.get(0), object.box());
            var flow = align(tracker, frames, seed);
            if (flow == null && seed.features().length < FocusTracker.MIN_POINTS
                    && current.timeMs - sourceTime <= LOCAL_HOLD_MS) {
                flow = tracker.start(current, object.box());
            }
            if (flow != null) projected.add(new Projected(object, flow));
        }
        associate(projected, current, true);
    }

    List<FocusTracker.Sample> framesFrom(long timeMs) {
        List<FocusTracker.Sample> frames = tracker.history().stream()
                .filter(sample -> sample.timeMs >= timeMs).collect(Collectors.toList());
        return frames.isEmpty() || frames.get(0).timeMs != timeMs ? List.of() : frames;
    }

    static List<Projected> project(FocusTracker opticalFlow, List<FocusTracker.Sample> frames,
                                   List<Vision.Detection> objects) {
        var results = new ArrayList<Projected>();
        for (var object : objects) {
            var flow = align(opticalFlow, frames, opticalFlow.start(frames.get(0), object.box()));
            if (flow != null && flow.features().length >= FocusTracker.MIN_POINTS) {
                results.add(new Projected(object, flow));
            }
        }
        return results;
    }

    int observeOnline(long projectedAt, List<Projected> objects, long deadline) {
        var frames = framesFrom(projectedAt);
        if (frames.isEmpty() || android.os.SystemClock.elapsedRealtime() > deadline) return 0;
        var caughtUp = new ArrayList<Projected>();
        for (var object : objects) {
            var flow = align(tracker, frames, object.flow);
            if (flow != null && flow.features().length >= FocusTracker.MIN_POINTS) {
                caughtUp.add(new Projected(object.object, flow));
            }
        }
        if (android.os.SystemClock.elapsedRealtime() > deadline) return 0;
        return associate(caughtUp, frames.get(frames.size() - 1), false);
    }

    private int associate(List<Projected> objects, FocusTracker.Sample current, boolean local) {
        var used = new HashSet<Track>();
        int accepted = 0;
        for (var projected : objects) {
            Vision.Detection object = projected.object;
            var flow = projected.flow;
            RectF box = FocusTracker.normalized(current, flow.box());
            Track track = match(object, box, used, local);
            var observation = new Observation(object, flow, box);
            if (track == null) {
                if (tracks.size() >= MAX_TRACKS) {
                    if (!local) continue;
                    Track obsolete = tracks.stream().filter(item -> !used.contains(item))
                            .filter(item -> !item.visible || !item.local).findFirst().orElse(null);
                    if (obsolete == null) continue;
                    tracks.remove(obsolete);
                }
                track = new Track(++nextId, observation, current.timeMs, local);
                tracks.add(track);
            } else if (local) {
                track.observe(observation, current.timeMs, track.object.caption());
                track.local = true;
            } else if (track.local) {
                track.object = track.object.positioned(track.object.box(), object.caption());
            } else {
                track.observe(observation, current.timeMs, object.caption());
            }
            used.add(track);
            accepted++;
        }
        return accepted;
    }

    private static FocusTracker.Flow align(FocusTracker opticalFlow, List<FocusTracker.Sample> frames,
                                           FocusTracker.Flow flow) {
        var current = frames.get(frames.size() - 1);
        var previous = frames.get(0);
        var step = previous;
        for (int i = 1; i < frames.size(); i++) {
            var sample = frames.get(i);
            if (sample.timeMs - previous.timeMs > 150) return null;
            previous = sample;
            // Replay at a lower rate than the preview, while bridging every contiguous section.
            if (sample != current && sample.timeMs - step.timeMs < 75) continue;
            flow = opticalFlow.move(step, sample, flow);
            if (flow == null) return null;
            step = sample;
        }
        return flow;
    }

    private Track match(Vision.Detection object, RectF box, HashSet<Track> used, boolean local) {
        Track best = null;
        float bestScore = 0;
        for (Track track : tracks) {
            if (used.contains(track) || !local && !track.visible) continue;
            boolean sameLabel = ParallelDetections.sameLabel(track.object, object);
            float cutoff = sameLabel ? .35f : track.local == local ? 1f : .72f;
            float overlap = Vision.iou(track.object.box(), box);
            float score = overlap + (sameLabel ? 1 : 0);
            if (overlap >= cutoff && score > bestScore) {
                best = track;
                bestScore = score;
            }
        }
        return best;
    }

    Scene scene() {
        var last = tracker.history().peekLast();
        if (last == null) return null;
        List<Visible> visible = tracks.stream().filter(track -> track.visible)
                .map(track -> new Visible(track.id, track.object, track.local)).collect(Collectors.toList());
        return new Scene(last.timeMs, last.gray.cols() / (float) last.gray.rows(), visible, localScanned);
    }

    void clear() {
        tracks.clear();
        localScanned = false;
    }
}
