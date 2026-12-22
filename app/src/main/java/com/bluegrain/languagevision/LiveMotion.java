package com.bluegrain.languagevision;

import java.util.ArrayDeque;

/** Image-relative motion for one selected track, based on existing detector results. */
final class LiveMotion {
    private static final long WINDOW_MS = 1500;
    private static final long MINIMUM_SAMPLE_SPACING_MS = 160;
    private record Position(long timeMs, float x, float y) {}
    private final ArrayDeque<Position> positions = new ArrayDeque<>();

    void reset() {
        positions.clear();
    }

    Vision.Action observe(Vision.Detection object, long timeMs) {
        Position latest = new Position(timeMs, object.box().centerX(), object.box().centerY());
        while (!positions.isEmpty() && timeMs - positions.peekFirst().timeMs > WINDOW_MS) {
            positions.removeFirst();
        }
        if (positions.isEmpty() || timeMs - positions.peekLast().timeMs >= MINIMUM_SAMPLE_SPACING_MS) {
            positions.addLast(latest);
        }
        if (positions.size() < 3 || timeMs - positions.peekFirst().timeMs < 600) return null;

        float largest = 0;
        for (Position previous : positions) {
            largest = Math.max(largest, (float) Math.hypot(latest.x - previous.x, latest.y - previous.y));
        }
        return Vision.motionLabel(largest);
    }
}
