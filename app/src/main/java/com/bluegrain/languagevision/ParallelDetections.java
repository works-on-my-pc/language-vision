package com.bluegrain.languagevision;

import android.graphics.RectF;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class ParallelDetections {
    private ParallelDetections() {}

    static List<Vision.Detection> merge(List<Vision.Detection> fast, List<Vision.Detection> wide) {
        var merged = new ArrayList<>(fast);
        for (var candidate : wide) {
            boolean alreadyFound = fast.stream().anyMatch(object ->
                    Vision.iou(object.box(), candidate.box()) >=
                            (sameLabel(object, candidate) ? .35f : .72f));
            if (!alreadyFound) merged.add(candidate);
        }
        return List.copyOf(merged);
    }

    static boolean sameLabel(Vision.Detection first, Vision.Detection second) {
        return canonical(first.label()).equals(canonical(second.label()));
    }

    static boolean samePosition(RectF first, RectF second) {
        return Vision.iou(first, second) >= .72f;
    }

    private static String canonical(String label) {
        return switch (label.toLowerCase(Locale.ROOT)) {
            case "mug", "coffee mug", "coffee cup", "teacup" -> "cup";
            case "alarm clock" -> "clock";
            case "dining table" -> "table";
            case "computer monitor", "monitor", "television", "tvmonitor" -> "tv";
            case "mobile phone", "phone", "smartphone" -> "cell phone";
            case "sofa" -> "couch";
            case "houseplant" -> "potted plant";
            case "remote control" -> "remote";
            default -> label.toLowerCase(Locale.ROOT);
        };
    }
}
