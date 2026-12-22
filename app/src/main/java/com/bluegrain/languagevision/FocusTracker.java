package com.bluegrain.languagevision;

import android.graphics.Rect;
import android.graphics.RectF;

import org.opencv.calib3d.Calib3d;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfByte;
import org.opencv.core.MatOfFloat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.MatOfPoint2f;
import org.opencv.core.Point;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;
import org.opencv.video.Video;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.Arrays;

/** Camera-thread grayscale history and optical flow for live object positions. */
final class FocusTracker implements AutoCloseable {
    private static final int TRACKING_EDGE = 288;
    private static final long HISTORY_MS = 1400;
    private static final long HOLD_MS = 100;
    private static final long CONFIRMATION_MS = 650;
    static final int MIN_POINTS = 4;
    private static final int MAX_POINTS = 32;
    private static final Size FLOW_WINDOW = new Size(17, 17);

    record Position(int id, long timeMs, float aspect, RectF box) {}

    static final class Sample {
        final long timeMs;
        final Mat gray;
        RectF box;

        Sample(long timeMs, Mat gray) {
            this.timeMs = timeMs;
            this.gray = gray;
        }
    }

    record Flow(RectF box, Point[] features) {}

    private final OnlineTracks onlineTracks = new OnlineTracks(this);
    private boolean online;
    private Point[] focusFeatures = new Point[0];

    private final ArrayDeque<Sample> history = new ArrayDeque<>();
    private final Mat resized = new Mat();
    private final Mat unrotated = new Mat();
    private final MatOfPoint corners = new MatOfPoint();
    private final MatOfPoint2f points = new MatOfPoint2f();
    private final MatOfPoint2f moved = new MatOfPoint2f();
    private final MatOfPoint2f returned = new MatOfPoint2f();
    private final MatOfPoint2f in = new MatOfPoint2f();
    private final MatOfPoint2f out = new MatOfPoint2f();
    private final MatOfByte forwardStatus = new MatOfByte();
    private final MatOfByte backwardStatus = new MatOfByte();
    private final MatOfFloat forwardError = new MatOfFloat();
    private final MatOfFloat backwardError = new MatOfFloat();
    private final Mat inliers = new Mat();
    private long historyMs = HISTORY_MS;
    private long confirmationMs = CONFIRMATION_MS;
    private int id;
    private long lastAnchorMs;
    private Sample lastGood;

    void setSlowDetector(boolean slow) {
        historyMs = slow ? 12_000 : HISTORY_MS;
        confirmationMs = slow ? 6_500 : CONFIRMATION_MS;
    }

    void setOnline(boolean enabled) {
        reset();
        online = enabled;
    }

    OnlineTracks onlineTracks() {
        return onlineTracks;
    }

    ArrayDeque<Sample> history() {
        return history;
    }

    Position frame(ByteBuffer rgba, int width, int height, int stride, Rect crop, int rotation, long timeMs) {
        double scale = Math.min(1.0, TRACKING_EDGE / (double) Math.max(crop.width(), crop.height()));
        Size size = new Size(Math.max(1, Math.round(crop.width() * scale)),
                Math.max(1, Math.round(crop.height() * scale)));
        Mat full = new Mat(height, width, CvType.CV_8UC4, rgba.slice(), stride);
        Mat region = full.submat(crop.top, crop.bottom, crop.left, crop.right);
        Mat gray = new Mat();
        try {
            Imgproc.resize(region, resized, size, 0, 0, Imgproc.INTER_AREA);
            if (rotation == 0) {
                Imgproc.cvtColor(resized, gray, Imgproc.COLOR_RGBA2GRAY);
            } else {
                Imgproc.cvtColor(resized, unrotated, Imgproc.COLOR_RGBA2GRAY);
                int direction = switch (rotation) {
                    case 90 -> Core.ROTATE_90_CLOCKWISE;
                    case 180 -> Core.ROTATE_180;
                    default -> Core.ROTATE_90_COUNTERCLOCKWISE;
                };
                Core.rotate(unrotated, gray, direction);
            }
        } catch (RuntimeException failure) {
            gray.release();
            throw failure;
        } finally {
            region.release();
            full.release();
        }
        return frame(gray, timeMs);
    }

    // Takes ownership of the grayscale image.
    Position frame(Mat gray, long timeMs) {
        Sample current = new Sample(timeMs, gray);
        Sample prior = history.peekLast();
        if (prior != null && (prior.gray.rows() != gray.rows() || prior.gray.cols() != gray.cols())) {
            reset();
            prior = null;
        }
        history.addLast(current);
        if (online) onlineTracks.advance(prior, current);
        else if (id != 0 && prior != null) follow(prior, current);
        long retention = online ? OnlineTracks.MAX_AGE_MS : historyMs;
        while (timeMs - history.getFirst().timeMs > retention || (online && history.size() > 172)) {
            Sample removed = history.removeFirst();
            if (lastGood == removed) lastGood = null;
            removed.gray.release();
        }
        return position();
    }

    Position anchor(int focusId, long timeMs, RectF detection) {
        Sample anchor = null;
        for (Sample sample : history) {
            if (sample.timeMs == timeMs) {
                anchor = sample;
                break;
            }
        }
        if (focusId != id) {
            clearFocus();
            id = focusId;
        }
        if (anchor == null) return position();
        lastAnchorMs = history.getLast().timeMs;
        RectF observed = new RectF(detection.left * anchor.gray.cols(), detection.top * anchor.gray.rows(),
                detection.right * anchor.gray.cols(), detection.bottom * anchor.gray.rows());
        if (anchor.box == null || history.getLast().box == null) {
            // Replay the frames captured while inference was running.
            anchor.box = observed;
            lastGood = anchor;
            focusFeatures = seed(anchor, anchor.box);
            Sample previous = anchor;
            for (Sample sample : history) {
                if (sample.timeMs <= timeMs) continue;
                follow(previous, sample);
                previous = sample;
            }
        } else {
            correct(anchor, observed);
        }
        return position();
    }

    private void correct(Sample anchor, RectF observed) {
        RectF tracked = anchor.box;
        float dx = (observed.centerX() - tracked.centerX()) / tracked.width();
        float dy = (observed.centerY() - tracked.centerY()) / tracked.height();
        float dw = observed.width() / tracked.width() - 1;
        float dh = observed.height() / tracked.height() - 1;
        // Ignore small box fluctuations and apply larger corrections gradually in the moving frame.
        for (Sample sample : history) {
            if (sample.timeMs < anchor.timeMs || sample.box == null) continue;
            RectF box = sample.box;
            sample.box = centered(box.centerX() + correction(dx) * box.width(),
                    box.centerY() + correction(dy) * box.height(),
                    box.width() * (1 + correction(dw)), box.height() * (1 + correction(dh)));
        }
    }

    private static float correction(float difference) {
        float outsideDeadband = Math.max(0, Math.abs(difference) - .035f);
        return Math.copySign(Math.min(.12f, outsideDeadband * .30f), difference);
    }

    private void follow(Sample previous, Sample current) {
        if (previous.box == null) return;
        Flow result = move(previous, current, new Flow(previous.box, focusFeatures));
        if (result == null) return;
        current.box = result.box;
        focusFeatures = result.features;
        lastGood = current;
    }

    Flow move(Sample previous, Sample current, Flow flow) {
        if (current.timeMs - previous.timeMs > 150 || flow.features.length < MIN_POINTS) return null;
        points.fromArray(flow.features);
        Video.calcOpticalFlowPyrLK(previous.gray, current.gray, points, moved, forwardStatus,
                forwardError, FLOW_WINDOW, 2);
        Video.calcOpticalFlowPyrLK(current.gray, previous.gray, moved, returned, backwardStatus,
                backwardError, FLOW_WINDOW, 2);

        Point[] before = points.toArray();
        Point[] after = moved.toArray();
        Point[] back = returned.toArray();
        byte[] forward = forwardStatus.toArray();
        byte[] backward = backwardStatus.toArray();
        float[] errors = forwardError.toArray();
        Point[] from = new Point[before.length];
        Point[] to = new Point[before.length];
        int count = 0;
        for (int i = 0; i < before.length; i++) {
            if (forward[i] == 0 || backward[i] == 0 || errors[i] > 25
                    || Math.hypot(back[i].x - before[i].x, back[i].y - before[i].y) > 1.35
                    || after[i].x < 0 || after[i].x >= current.gray.cols()
                    || after[i].y < 0 || after[i].y >= current.gray.rows()) continue;
            from[count] = before[i];
            to[count++] = after[i];
        }
        if (count < MIN_POINTS) return null;
        in.fromArray(Arrays.copyOf(from, count));
        out.fromArray(Arrays.copyOf(to, count));
        Mat transform = Calib3d.estimateAffinePartial2D(in, out, inliers, Calib3d.RANSAC, 1.8, 100);
        try {
            if (transform.empty() || Core.countNonZero(inliers) < Math.max(MIN_POINTS, (count + 1) / 2)) return null;
            double[] affine = new double[6];
            transform.get(0, 0, affine);
            float scale = (float) Math.hypot(affine[0], affine[3]);
            if (!Float.isFinite(scale) || scale < .80f || scale > 1.25f) return null;
            RectF box = flow.box;
            float x = (float) (affine[0] * box.centerX() + affine[1] * box.centerY() + affine[2]);
            float y = (float) (affine[3] * box.centerX() + affine[4] * box.centerY() + affine[5]);
            if (!Float.isFinite(x) || !Float.isFinite(y)
                    || Math.hypot(x - box.centerX(), y - box.centerY()) > current.gray.rows() * .25) return null;
            if (Math.abs(x - box.centerX()) < .12f) x = box.centerX();
            if (Math.abs(y - box.centerY()) < .12f) y = box.centerY();
            if (Math.abs(scale - 1) < .005f) scale = 1;
            RectF next = centered(x, y, box.width() * scale, box.height() * scale);
            if (!RectF.intersects(next, new RectF(0, 0, current.gray.cols(), current.gray.rows()))) return null;
            byte[] votes = new byte[count];
            inliers.get(0, 0, votes);
            int kept = 0;
            for (int i = 0; i < count; i++) if (votes[i] != 0) to[kept++] = to[i];
            Point[] features = kept < 9 ? seed(current, next) : Arrays.copyOf(to, kept);
            return new Flow(next, features);
        } finally {
            transform.release();
        }
    }

    static RectF centered(float x, float y, float w, float h) {
        return new RectF(x - w / 2, y - h / 2, x + w / 2, y + h / 2);
    }

    Flow start(Sample sample, RectF normalized) {
        RectF box = new RectF(normalized.left * sample.gray.cols(), normalized.top * sample.gray.rows(),
                normalized.right * sample.gray.cols(), normalized.bottom * sample.gray.rows());
        return new Flow(box, seed(sample, box));
    }

    private Point[] seed(Sample sample, RectF box) {
        Point[] features = seed(sample, box, .06f);
        return features.length >= MIN_POINTS ? features : seed(sample, box, -.02f);
    }

    private Point[] seed(Sample sample, RectF box, float inset) {
        int left = Math.max(0, (int) Math.ceil(box.left + box.width() * inset));
        int top = Math.max(0, (int) Math.ceil(box.top + box.height() * inset));
        int right = Math.min(sample.gray.cols(), (int) Math.floor(box.right - box.width() * inset));
        int bottom = Math.min(sample.gray.rows(), (int) Math.floor(box.bottom - box.height() * inset));
        if (right - left < 5 || bottom - top < 5) return new Point[0];
        Mat interior = sample.gray.submat(top, bottom, left, right);
        try {
            Imgproc.goodFeaturesToTrack(interior, corners, MAX_POINTS, .012, 4);
            Point[] selected = corners.toArray();
            for (Point point : selected) {
                point.x += left;
                point.y += top;
            }
            return selected;
        } finally {
            interior.release();
        }
    }

    static RectF normalized(Sample sample, RectF box) {
        return new RectF(box.left / sample.gray.cols(), box.top / sample.gray.rows(),
                box.right / sample.gray.cols(), box.bottom / sample.gray.rows());
    }

    private Position position() {
        Sample latest = history.peekLast();
        if (id == 0 || latest == null) return null;
        boolean confirmed = latest.timeMs - lastAnchorMs <= confirmationMs;
        RectF box = confirmed ? latest.box : null;
        if (confirmed && box == null && lastGood != null && latest.timeMs - lastGood.timeMs <= HOLD_MS) {
            box = lastGood.box;
        }
        RectF normalized = box == null ? null : normalized(latest, box);
        return new Position(id, latest.timeMs, latest.gray.cols() / (float) latest.gray.rows(), normalized);
    }

    void clearFocus() {
        id = 0;
        lastAnchorMs = 0;
        lastGood = null;
        focusFeatures = new Point[0];
        for (Sample sample : history) sample.box = null;
    }

    void reset() {
        clearFocus();
        onlineTracks.clear();
        for (Sample sample : history) sample.gray.release();
        history.clear();
    }

    @Override
    public void close() {
        reset();
        for (Mat mat : new Mat[]{resized, unrotated, corners, points, moved, returned, in, out, forwardStatus,
                backwardStatus, forwardError, backwardError, inliers}) mat.release();
    }
}
