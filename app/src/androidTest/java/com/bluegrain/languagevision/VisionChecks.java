package com.bluegrain.languagevision;

import android.app.Activity;
import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Bundle;
import android.util.Log;

import org.json.JSONObject;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.imgproc.Imgproc;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;

public final class VisionChecks extends Instrumentation {
    private Bundle arguments;

    @Override
    public void onCreate(Bundle args) {
        arguments = args;
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            String report = runChecks();
            Log.i("VisionChecks", report);
            result.putString("stream", "\n" + report + "\n");
            finish(Activity.RESULT_OK, result);
        } catch (Throwable error) {
            Log.e("VisionChecks", "Failed", error);
            result.putString("stream", "\n" + Log.getStackTraceString(error) + "\n");
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private String runChecks() throws Exception {
        if ("true".equals(arguments.getString("replayOnly"))) {
            return ReplayChecks.run(this);
        }
        var context = getTargetContext();
        if ("true".equals(arguments.getString("configureOnly"))) {
            ConfigureChecks.run(context);
            return "Configure settings checks passed.";
        }
        checkLiveMotion();
        checkObjectNarration();
        checkParallelNarration();
        checkParallelSceneContinuity();
        checkParallelSceneWithOneDetector();
        checkParallelCompletionAfterNaming();
        checkParallelFocusLoss();
        checkFocusLossSceneState();
        checkFocusVerificationSceneState();
        checkTrackedSceneState();
        checkLessonHintTiming();
        if ("true".equals(arguments.getString("parallelOnly"))) {
            return "Progressive narration, detection merging and lesson scene states passed.";
        }
        if ("true".equals(arguments.getString("onlineOnly"))) {
            return OnlineVisionChecks.run();
        }
        var cases = new File(context.getFilesDir(), "fixtures");
        if ("true".equals(arguments.getString("owlOnly"))) {
            return checkOwlGeometry(context, cases);
        }
        var report = new StringBuilder("Model checks on " + android.os.Build.MODEL + "\n");
        report.append(checkFocusTracking());
        if (arguments.getBoolean("focusOnly") || "true".equals(arguments.getString("focusOnly"))) {
            return report.toString();
        }
        ConfigureChecks.run(context);
        report.append(OnlineVisionChecks.run()).append('\n');
        Bitmap dog = photo(cases, "dog.jpg");
        Bitmap bus = photo(cases, "bus.jpg");
        Bitmap empty = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888);
        var still = List.of(new Vision.Frame(dog, 0), new Vision.Frame(dog, 400), new Vision.Frame(dog, 800));
        try (var vision = new Vision(context)) {
            for (String model : List.of(Vision.LITE, Vision.SSD, Vision.YOLO)) {
                for (String backend : List.of("Auto", "CPU", "GPU")) {
                    var settings = settings(model, backend, Vision.MOTION, "", "");
                    Vision.Detector detector = vision.detector(settings, model, backend);
                    Vision.Scan dogs;
                    Vision.Scan buses;
                    try {
                        dogs = detector.detect(new Vision.Frame(dog, 0), .35f);
                        buses = detector.detect(new Vision.Frame(bus, 0), .35f);
                    } catch (RuntimeException | LinkageError unavailable) {
                        if (!"GPU".equals(backend)) throw unavailable;
                        report.append(model).append(" GPU unavailable: ")
                                .append(unavailable.getMessage()).append('\n');
                        continue;
                    }
                    check(contains(dogs, "dog"), model + " " + backend + " missed dog: " + dogs.objects());
                    check(contains(buses, "bus"), model + " " + backend + " missed bus: " + buses.objects());
                    check(contains(buses, "person"), model + " missed person in fixture");
                    check(detector.detect(new Vision.Frame(empty, 0), .35f).objects().isEmpty(),
                            model + " predicted an object on a black frame");
                    double[] samples = new double[12];
                    for (int i = 0; i < samples.length; i++) {
                        samples[i] = detector.detect(new Vision.Frame(i % 2 == 0 ? bus : dog, 0), .35f).ms();
                    }
                    Arrays.sort(samples);
                    report.append(String.format(Locale.US,
                            "%s %s → %s %.1f ms median / %.1f ms p90, dog + bus + person, blank clean %s%n",
                            model, backend, dogs.backend(), (samples[5] + samples[6]) / 2, samples[10],
                            dogs.calibration()));
                }
            }
            Vision.Settings base = settings(Vision.LITE, "Auto", Vision.MOTION, "", "");
            Vision.Detection target = vision.detector(base, base.detector(), base.backend()).detect(still.get(2), .35f)
                    .objects().stream().filter(item -> item.label().equals("dog")).findFirst().orElseThrow();
            var stationary = vision.run(base, base.detector(), still, target, true);
            check(stationary.action() != null && stationary.action().label().equals("Steady in frame"),
                    "Static dog replay must report steady");
            var movingFrames = List.of(new Vision.Frame(shift(dog, -Math.round(dog.getWidth() * .10f)), 0),
                    new Vision.Frame(shift(dog, -Math.round(dog.getWidth() * .05f)), 400),
                    new Vision.Frame(dog, 800));
            var moving = vision.run(base, base.detector(), movingFrames, target, true);
            check(moving.action() != null && moving.action().label().equals("Moves in frame"),
                    "Synthetic translation of the scene must report image motion");
            var single = vision.run(base, base.detector(), List.of(still.get(2)), target, true);
            check(single.action() == null, "A still image must not produce a temporal action");
            check(Words.noun(target, "es").equals("el perro"), "Spanish dog translation");
            check(Words.noun(target, "fr").equals("le chien"), "French dog translation");

            var clips = new Clips(context);
            File file = clips.save(still);
            try {
                var opened = clips.open(file);
                check(opened.size() == 3 && opened.get(2).timeMs() == 800, "Saved frame timing");
                check(opened.get(2).image().sameAs(dog), "Saved frames must give repeatable pixel input");
            } finally {
                File[] saved = file.listFiles();
                if (saved != null) for (File frame : saved) frame.delete();
                file.delete();
            }
            var log = new RunLog();
            log.add(base, stationary);
            log.expectations("dog", "Steady in frame");
            var exported = new JSONObject(log.export(still, "test"));
            check(exported.getJSONArray("runs").getJSONObject(0).getString("agreement")
                    .equals("Object found · Action matched"), "Run scoring and export");
            report.append("Replay checks: stationary and shifted scenes, still-image abstention, translations, lossless clip, JSON scores\n");
            report.append("Live action checks: warm-up, movement, and selection reset\n");
            report.append("Narration checks: left-to-right order, distinct same-label objects, and recognition after re-entry or camera restart\n");

            String endpoint = arguments.getString("adapter", "");
            if (!endpoint.isBlank()) {
                Vision.Settings configured = settings(Vision.REMOTE, "Auto", Vision.REMOTE,
                        endpoint + "/detect", endpoint + "/action");
                Vision.Run run = vision.run(configured, Vision.REMOTE, still, null, true);
                check(run.error().isBlank(), "HTTP stage error: " + run.error());
                check(run.scan().objects().get(0).label().equals("dog"), "Adapter detection");
                check(run.action().label().equals("sitting"), "Adapter temporal action and target");
                check(Words.action(run.action(), "es").equals("Está sentado"), "Adapter translation");
                report.append("HTTP detection and temporal action contract passed with fixture responses\n");
            }
        }
        return report.toString();
    }

    private static String checkOwlGeometry(android.content.Context context, File cases) throws Exception {
        Bitmap portrait = photo(cases, "owl-camera.jpg");
        Bitmap landscape = photo(cases, "owl-headphones.jpg");
        Bitmap calculator = photo(cases, "owl-calculator.jpg");
        Bitmap square = Bitmap.createScaledBitmap(calculator, 640, 640, true);
        try (var detector = new OwlDetector(context)) {
            var fixtures = List.of(portrait, landscape, square, portrait);
            var labels = List.of("camera", "headphones", "calculator", "camera");
            for (int index = 0; index < fixtures.size(); index++) {
                var scan = detector.detect(new Vision.Frame(fixtures.get(index), index), .35f);
                check(contains(scan, labels.get(index)), "OWLv2 missed " + labels.get(index) + " after a frame shape change");
            }
        } finally {
            portrait.recycle();
            landscape.recycle();
            if (square != calculator) square.recycle();
            calculator.recycle();
        }
        return "OWLv2 recognized camera, headphones and calculator across portrait, landscape, square and portrait inputs.";
    }

    private static String checkFocusTracking() {
        check(OpenCVLoader.initLocal(), "OpenCV loads from the APK");
        Core.setNumThreads(1);
        int width = 216, height = 288;
        var box = new RectF(.22f, .30f, .56f, .58f);
        byte[] texture = new byte[width * height];
        new Random(74).nextBytes(texture);
        var scene = new Mat(height, width, CvType.CV_8UC1);
        scene.put(0, 0, texture);
        Imgproc.GaussianBlur(scene, scene, new org.opencv.core.Size(3, 3), .7);
        double maxError = 0;
        double[] times = new double[24];
        try (var tracker = new FocusTracker()) {
            for (int i = 0; i < 5; i++) tracker.frame(pan(scene, i, box), i * 33L);
            var caughtUp = tracker.anchor(1, 0, box);
            check(caughtUp != null && caughtUp.box() != null && caughtUp.timeMs() == 132,
                    "Focus catches up to the camera frame after detector latency");
            check(Math.abs(caughtUp.box().centerX() - (box.centerX() + 16f / width)) < .02,
                    "A delayed detection anchors to the object's current position");
            for (int i = 5; i < 29; i++) {
                long time = i * 33L;
                Mat input = pan(scene, i, box);
                long began = android.os.SystemClock.elapsedRealtimeNanos();
                var position = tracker.frame(input, time);
                times[i - 5] = Vision.elapsed(began);
                check(position != null && position.id() == 1 && position.box() != null,
                        "Pan, small roll and scale preserve the same focus at frame " + i);
                if (i % 4 == 0) {
                    int delayed = i - 4;
                    RectF jitter = expectedBox(box, width, height, delayed);
                    jitter.offset(.012f * (i % 8 == 0 ? 1 : -1), .008f);
                    jitter.inset(-.013f, .009f);
                    position = tracker.anchor(1, delayed * 33L, jitter);
                    check(position.box() != null, "A delayed correction keeps the focus visible");
                }
                RectF expected = expectedBox(box, width, height, i);
                maxError = Math.max(maxError, Math.hypot((position.box().centerX() - expected.centerX()) * width,
                        (position.box().centerY() - expected.centerY()) * height));
                check(Math.abs(position.box().width() - expected.width()) < .045,
                        "The focus adapts to gradual scale changes");
            }
            check(maxError < 5, "Moving focus deviated " + maxError + " pixels at tracking resolution");
            FocusTracker.Position lost = null;
            for (int i = 29; i < 36; i++) {
                lost = tracker.frame(Mat.zeros(height, width, CvType.CV_8UC1), i * 33L);
            }
            check(lost != null && lost.box() == null, "A lost object no longer shows a focus marker");
            tracker.clearFocus();
            check(tracker.frame(scene.clone(), 1200) == null, "Ending an utterance removes the focus");

            // A static subject should be unaffected by small fluctuations of the predicted box.
            tracker.reset();
            tracker.frame(scene.clone(), 0);
            tracker.anchor(2, 0, box);
            for (int i = 1; i <= 12; i++) {
                tracker.frame(scene.clone(), i * 33L);
                RectF jitter = new RectF(box);
                jitter.offset((i % 2 == 0 ? 1 : -1) * .008f, .005f);
                var still = tracker.anchor(2, i * 33L, jitter);
                check(still.box() != null && Math.abs(still.box().centerX() - box.centerX()) < .001f
                                && Math.abs(still.box().centerY() - box.centerY()) < .001f,
                        "A stationary highlight rejects detector jitter");
            }

            tracker.reset();
            tracker.setSlowDetector(true);
            for (int i = 0; i <= 100; i++) tracker.frame(scene.clone(), i * 42L);
            var slow = tracker.anchor(3, 0, box);
            check(slow != null && slow.box() != null && slow.timeMs() == 4200,
                    "A slow detection catches up across 4.2 seconds of camera frames");
            for (int i = 101; i <= 130; i++) slow = tracker.frame(scene.clone(), i * 42L);
            check(slow != null && slow.box() != null && Math.abs(slow.box().centerX() - box.centerX()) < .001f,
                    "Focus stays on the slow detector's subject between detections");
        } finally {
            scene.release();
        }
        Arrays.sort(times);
        return String.format(Locale.US,
                "Focus tracking: delayed inference up to 4.2 s, false box movement, pan, roll, scale and loss passed. Max center error %.2f px at 216 × 288. Optical flow %.2f ms median / %.2f ms p90.%n",
                maxError, (times[11] + times[12]) / 2, times[21]);
    }

    private static Mat pan(Mat scene, int frame, RectF box) {
        Point center = new Point(box.centerX() * scene.cols(), box.centerY() * scene.rows());
        Mat affine = Imgproc.getRotationMatrix2D(center, frame * .25, 1 + frame * .005);
        Mat image = new Mat();
        double[] values = new double[6];
        affine.get(0, 0, values);
        values[2] += panX(frame);
        values[5] -= frame * 1.2;
        affine.put(0, 0, values);
        try {
            Imgproc.warpAffine(scene, image, affine, scene.size(), Imgproc.INTER_LINEAR, Core.BORDER_REFLECT);
            return image;
        } finally {
            affine.release();
        }
    }

    private static float panX(int frame) {
        return frame <= 12 ? 4 * frame : 48 - 2 * (frame - 12);
    }

    private static RectF expectedBox(RectF first, int width, int height, int frame) {
        float x = first.centerX() + panX(frame) / width;
        float y = first.centerY() - frame * 1.2f / height;
        float zoom = 1 + frame * .005f;
        return new RectF(x - first.width() * zoom / 2, y - first.height() * zoom / 2,
                x + first.width() * zoom / 2, y + first.height() * zoom / 2);
    }

    private static void checkLiveMotion() {
        var motion = new LiveMotion();
        var still = new Vision.Detection("dog", .9f, new RectF(.1f, .2f, .8f, .9f), Map.of());
        var shifted = new Vision.Detection("dog", .9f, new RectF(.2f, .2f, .9f, .9f), Map.of());
        check(motion.observe(still, 0) == null, "Live action needs a window of observations");
        check(motion.observe(still, 300) == null, "Short observations are insufficient");
        check(motion.observe(still, 650).label().equals("Steady in frame"), "Live steady action");
        check(motion.observe(shifted, 850).label().equals("Moves in frame"), "Live motion action");
        motion.reset();
        check(motion.observe(shifted, 1000) == null, "Changing the target clears prior motion");
        check(motion.observe(shifted, 2800) == null, "Stale observations expire");
    }

    private static void checkObjectNarration() {
        var narration = new ObjectNarration();
        var left = new Vision.Detection("bottle", .78f, new RectF(.09f, .2f, .24f, .8f), Map.of());
        var right = new Vision.Detection("bottle", .91f, new RectF(.65f, .2f, .8f, .8f), Map.of());
        var cup = new Vision.Detection("cup", .87f, new RectF(.35f, .5f, .55f, .8f), Map.of());
        Bitmap scene = objectScene(List.of(left, cup, right), Color.RED, Color.GREEN, Color.BLUE);
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING, "No scene is still searching");
        narration.update(List.of(right, cup, left), new Vision.Frame(scene, 0));
        check(narration.next("es") == null, "Narration waits for stable detections");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "Unsettled detections are still being checked");
        narration.update(List.of(right, cup, left), new Vision.Frame(scene, 200));
        check(narration.next("es") == null, "Brief uncertain detections do not speak");
        narration.update(List.of(right, cup, left), new Vision.Frame(scene, 400));
        var first = narration.next("es");
        check(first.index == 2 && Words.noun(first.object, "es").equals("la botella"), "Start with the left object");
        first.named = true;
        narration.update(List.of(left, right, cup), new Vision.Frame(scene, 600));
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A named object does not hide another visible object awaiting a name");
        var second = narration.next("es");
        check(second.index == 2 && Words.noun(second.object, "es").equals("la taza"), "Reordering keeps the named track");
        second.named = true;
        var third = narration.next("es");
        check(third.index == 1 && third.object == right, "A distinct object with the same label is named");
        third.named = true;
        narration.update(List.of(left, right), new Vision.Frame(scene, 850));
        narration.update(List.of(cup, left, right), new Vision.Frame(scene, 1100));
        check(narration.next("es") == null, "Brief occlusions and frame updates do not repeat names");
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED, "Visible targets have already been named");
        narration.update(List.of(), new Vision.Frame(scene, 11000));
        check(first.index == -1, "Hidden targets no longer reference a visible index");
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "Remembered names do not count as visible objects");

        var returned = new Vision.Detection("bottle", .91f, new RectF(.26f, .18f, .39f, .75f), Map.of());
        var newcomer = new Vision.Detection("bottle", .91f, new RectF(.42f, .18f, .54f, .75f), Map.of());
        Bitmap changed = objectScene(List.of(returned, newcomer), Color.RED, Color.YELLOW);
        narration.update(List.of(returned, newcomer), new Vision.Frame(changed, 11200));
        narration.update(List.of(returned, newcomer), new Vision.Frame(changed, 11600));
        check(narration.next("es").object == newcomer, "A returned object at a new position is skipped");
        narration.retainNamed();
        narration.update(List.of(returned), new Vision.Frame(changed, 12000));
        narration.update(List.of(returned), new Vision.Frame(changed, 12400));
        check(narration.next("es") == null, "Stopping the camera preserves names already spoken");
        narration.clear();
        narration.update(List.of(returned), new Vision.Frame(changed, 13000));
        narration.update(List.of(returned), new Vision.Frame(changed, 13400));
        check(Words.noun(narration.next("fr").object, "fr").equals("la bouteille"), "A language change can name the object again");

        narration.clear();
        narration.update(List.of(left), new Vision.Frame(scene, 0));
        narration.update(List.of(left), new Vision.Frame(scene, 400));
        var spoken = narration.next("es");
        Bitmap panned = objectScene(List.of(left, returned), Color.BLUE, Color.RED);
        narration.update(List.of(left, returned), new Vision.Frame(panned, 550), spoken, returned.box());
        check(spoken.index == 1, "The named object follows the tracked position during a camera pan");
        Bitmap obscured = objectScene(List.of(returned), Color.BLUE);
        narration.update(List.of(returned), new Vision.Frame(obscured, 700), spoken, null);
        check(spoken.index == -1, "A same-label object cannot take over a lost focus");

        narration.clear();
        narration.setSlowDetector(true);
        narration.update(List.of(left), new Vision.Frame(scene, 0));
        var pending = narration.next("es", false);
        check(pending != null, "A slow detection can supply a name once the tracker confirms it");
        pending.focusLost = true;
        check(narration.next("es", false) == null, "An untracked result does not repeat before the next scan");
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A rejected focus leaves no confirmed result while the camera searches");
        narration.update(List.of(left), new Vision.Frame(scene, 4200));
        check(narration.next("es", false) == pending, "The next slow scan updates the same pending target");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A new detection can be checked again after losing focus");
        pending.named = true;
        narration.update(List.of(left), new Vision.Frame(scene, 8400));
        check(pending.index == 0 && narration.next("es", false) == null,
                "A named target persists between slow scans");
    }

    private static void checkTrackedSceneState() {
        var narration = new ObjectNarration();
        var box = new RectF(.20f, .30f, .40f, .65f);
        var untranslated = new Vision.Detection("bookend", .8f, box, Map.of());
        var first = new OnlineTracks.Visible(1, untranslated, false);
        narration.updateTracked(new OnlineTracks.Scene(100, 1, List.of(first), true), null);
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A visible object without a name in the lesson language is not a named result");

        var translated = new Vision.Detection("bookend", .8f, box, Map.of("es", "el sujetalibros"));
        var second = new OnlineTracks.Visible(1, translated, false);
        narration.updateTracked(new OnlineTracks.Scene(200, 1, List.of(second), true), null);
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A nameable online track is pending until narrated");
        var target = narration.next("es", false);
        check(target != null && target.object == translated, "The nameable track is eligible for narration");
        target.named = true;
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED, "The visible online name is complete");
        var unknown = new OnlineTracks.Visible(2, untranslated, false);
        narration.updateTracked(new OnlineTracks.Scene(300, 1, List.of(second, unknown), true), null);
        check(narration.next("es", false) == null
                        && narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A named object beside an untranslated object does not complete the scene");
        narration.updateTracked(new OnlineTracks.Scene(350, 1, List.of(second), true), null);
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "The visible tracked scene is complete before the object leaves");
        narration.updateTracked(new OnlineTracks.Scene(400, 1, List.of(), true), null);
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A lost online track returns the lesson to searching");
    }

    private static void checkLessonHintTiming() {
        var hint = new LessonHint();
        var searching = LessonHint.Message.SEARCHING;
        var checking = LessonHint.Message.CHECKING;
        hint.request(searching, 0);
        hint.request(checking, 100);
        hint.request(searching, 200);
        hint.request(checking, 400);
        check(hint.nextUpdateAt() == 650 && hint.visibleAt(649) == LessonHint.Message.NONE,
                "Changing quiet states do not push back the first hint");
        check(hint.visibleAt(650) == searching, "Unsettled detections show neutral guidance");

        hint.request(searching, 700);
        hint.request(checking, 800);
        check(hint.visibleAt(1000) == searching, "A brief checking state does not replace the neutral hint");
        hint.request(searching, 1050);
        check(hint.nextUpdateAt() == Long.MAX_VALUE, "Returning to visible guidance cancels the announcement");
        hint.request(checking, 1100);
        check(hint.visibleAt(1749) == searching && hint.visibleAt(1750) == checking,
                "A sustained checking state replaces the neutral hint after settling");

        hint.request(LessonHint.Message.NAMED, 2000);
        check(hint.visibleAt(2650) == LessonHint.Message.NAMED, "A completed scene shows the next-subject hint");
        hint.request(checking, 2700);
        check(hint.visibleAt(2700) == LessonHint.Message.NONE, "A new pending scene clears stale completion");
        hint.request(LessonHint.Message.NONE, 2750);
        check(hint.visibleAt(3500) == LessonHint.Message.NONE && hint.nextUpdateAt() == Long.MAX_VALUE,
                "Clearing the requested hint cancels its delayed update");
    }

    private static void checkParallelSceneContinuity() {
        var narration = new ObjectNarration();
        narration.setParallel(true);
        var cup = new Vision.Detection("cup", .9f, new RectF(.1f, .2f, .3f, .6f), Map.of());
        var book = new Vision.Detection("book", .9f, new RectF(.45f, .2f, .6f, .6f), Map.of());
        var spoon = new Vision.Detection("spoon", .9f, new RectF(.7f, .2f, .9f, .6f), Map.of());
        Bitmap scene = objectScene(List.of(cup, book, spoon), Color.RED, Color.GREEN, Color.BLUE);
        var initial = new Vision.Frame(scene, 100);
        narration.update(List.of(cup), initial);
        narration.next("es", false).named = true;
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "Naming the first partial result does not complete the scene");
        narration.update(List.of(cup, book), initial);
        narration.next("es", false).named = true;
        narration.finishParallelScan(initial, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED, "Both passes confirm the named scene");

        for (int pass = 1; pass <= 3; pass++) {
            var repeated = new Vision.Frame(scene, initial.timeMs() + pass * 200);
            narration.update(List.of(cup), repeated);
            check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                    "An unchanged fast subset does not interrupt completion");
            narration.update(List.of(cup, book), repeated);
            narration.finishParallelScan(repeated, true, "es");
        }

        var changed = new Vision.Frame(scene, 800);
        narration.update(List.of(cup, spoon), changed);
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A new visible subject invalidates the previous completion");
        narration.next("es", false).named = true;
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A newly narrated subject still needs a complete scan");
        narration.update(List.of(cup, book, spoon), changed);
        narration.finishParallelScan(changed, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED, "The changed scene can complete again");

        var empty = new Vision.Frame(scene, 1000);
        narration.update(List.of(), empty);
        narration.finishParallelScan(empty, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A complete empty scan discards the previous completion");
        narration.update(List.of(cup), new Vision.Frame(scene, 1100));
        check(narration.next("es", false) == null,
                "The returning subject keeps its spoken name");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "The returning subject still needs a full scan after a confirmed empty scene");

        var unknown = new Vision.Detection("bookend", .9f, book.box(), Map.of());
        var translated = new Vision.Detection("bookend", .9f, book.box(), Map.of("es", "el sujetalibros"));
        var unnameable = new Vision.Frame(scene, 1200);
        var translatedPartial = new Vision.Frame(scene, 1400);
        narration.clear();
        narration.update(List.of(unknown), unnameable);
        narration.finishParallelScan(unnameable, true, "es");
        narration.update(List.of(translated), translatedPartial);
        narration.next("es", false).named = true;
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A partial translation cannot complete a previously unnameable scene");
        narration.finishParallelScan(translatedPartial, false, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A pair without usable results cannot certify the partial scene");
    }

    private static void checkParallelSceneWithOneDetector() {
        var narration = new ObjectNarration();
        narration.setParallel(true);
        var cup = new Vision.Detection("cup", .9f, new RectF(.1f, .2f, .3f, .6f), Map.of());
        Bitmap scene = objectScene(List.of(cup), Color.RED);
        var workingScan = new Vision.Scan(List.of(cup), "CPU", 1, "");
        var fast = new Vision.Run(Vision.YOLO, workingScan, -1, null, "", 0, "");
        var fastFailure = new Vision.Run(Vision.YOLO, null, -1, null, "", 0, "Unavailable");
        var wideFailure = new Vision.Run(Vision.OWL, null, -1, null, "", 0, "Unavailable");

        var first = new Vision.Frame(scene, 100);
        narration.update(workingScan.objects(), first);
        narration.next("es", false).named = true;
        narration.onParallelDetectorResults(first, fast, null, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A first result cannot settle the named scene while its partner is pending");
        narration.onParallelDetectorResults(first, fast, wideFailure, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "The named scene can settle once the usable result and the failure both arrive");

        var bothFailed = new Vision.Frame(scene, 200);
        narration.onParallelDetectorResults(bothFailed, fastFailure, wideFailure, "es");
        var next = new Vision.Frame(scene, 300);
        narration.update(workingScan.objects(), next);
        narration.onParallelDetectorResults(next, fast, null, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "After both detectors fail, a new partial cannot inherit completion");
        narration.lostFocus(350);
        narration.onParallelDetectorResults(next, fast, wideFailure, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A settled pair with one usable result still needs a current frame");
        narration.update(workingScan.objects(), new Vision.Frame(scene, 400));
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "A newer partial cannot inherit completion from an obsolete surviving result");
    }

    private static void checkParallelCompletionAfterNaming() {
        var narration = new ObjectNarration();
        narration.setParallel(true);
        var cup = new Vision.Detection("cup", .9f, new RectF(.1f, .2f, .3f, .6f), Map.of());
        Bitmap scene = objectScene(List.of(cup), Color.RED);
        var initial = new Vision.Frame(scene, 100);
        narration.update(List.of(cup), initial);
        narration.finishParallelScan(initial, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "Finishing both passes still leaves a subject to name");
        narration.next("es", false).named = true;
        narration.update(List.of(cup), new Vision.Frame(scene, 200));
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "The retained scene observes names spoken after both passes finished");

        var afterTrackingGap = new Vision.Frame(scene, 3000);
        narration.update(List.of(cup), afterTrackingGap);
        narration.finishParallelScan(afterTrackingGap, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "The subject returning after a tracking gap awaits recognition");
        check(narration.next("es", false) == null, "The subject matches a prior spoken identity");
        narration.update(List.of(cup), new Vision.Frame(scene, 3100));
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "The retained scene follows the matched identity when a candidate is replaced");
    }

    private static void checkParallelFocusLoss() {
        var narration = new ObjectNarration();
        narration.setParallel(true);
        var cup = new Vision.Detection("cup", .9f, new RectF(.1f, .2f, .3f, .6f), Map.of());
        var book = new Vision.Detection("book", .9f, new RectF(.45f, .2f, .6f, .6f), Map.of());
        Bitmap scene = objectScene(List.of(cup, book), Color.RED, Color.GREEN);
        var initial = new Vision.Frame(scene, 100);
        narration.update(List.of(cup), initial);
        narration.next("es", false).named = true;
        narration.finishParallelScan(initial, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "A complete scan confirms the named subject before focus loss");

        var beforeLoss = new Vision.Frame(scene, 200);
        narration.update(List.of(cup), beforeLoss);
        narration.lostFocus(250);
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "Loss of focus clears confirmation while the wide pass is pending");
        narration.update(List.of(cup, book), beforeLoss);
        narration.finishParallelScan(beforeLoss, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A late wide detection cannot show checking for a frame older than the loss");
        // Naming can finish independently of quiet guidance.
        narration.next("es", false).named = true;

        var sameImage = new Vision.Frame(scene, 250);
        narration.update(List.of(cup), sameImage);
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "The first fresh partial cannot inherit confirmation from the late wide pass");
        narration.update(List.of(cup, book), sameImage);
        narration.finishParallelScan(sameImage, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "A complete scan from the same image as the focus-loss sample can confirm the named subjects");

        var next = new Vision.Frame(scene, 500);
        narration.update(List.of(cup), next);
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "A newer partial can reuse an accepted full scan");
        narration.lostFocus(450);
        check(narration.sceneState("es") == ObjectNarration.SceneState.CHECKING,
                "When a loss arrives late, its time invalidates older full evidence even after a newer partial");
        narration.update(List.of(cup, book), next);
        narration.finishParallelScan(next, true, "es");
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "Both passes from the newer frame can validate a loss that arrived late");
        narration.lostFocus(480);
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "A late focus-loss sample cannot clear a newer completed scan");
        narration.lostFocus(next.timeMs());
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "A late focus-loss sample preserves completion from the same image");
        narration.update(List.of(cup), new Vision.Frame(scene, 600));
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "The next partial can still use the complete scan after an older focus-loss sample");
    }

    private static void checkFocusLossSceneState() {
        var narration = new ObjectNarration();
        var cup = new Vision.Detection("cup", .9f, new RectF(.1f, .2f, .3f, .6f), Map.of());
        Bitmap scene = objectScene(List.of(cup), Color.RED);
        narration.update(List.of(cup), new Vision.Frame(scene, 100));
        narration.next("es", false).named = true;
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED, "The detected subject is already named");

        narration.lostFocus(250);
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "Losing confirmed focus invalidates the old detector result");
        narration.update(List.of(cup), new Vision.Frame(scene, 200));
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING,
                "A result from before the loss does not revalidate the scene");
        narration.update(List.of(cup), new Vision.Frame(scene, 300));
        check(narration.sceneState("es") == ObjectNarration.SceneState.NAMED,
                "A detector frame captured after the loss can validate the subject again");
    }

    private static void checkFocusVerificationSceneState() {
        var narration = new ObjectNarration();
        var cup = new Vision.Detection("cup", .9f, new RectF(.1f, .2f, .3f, .6f), Map.of());
        var book = new Vision.Detection("book", .9f, new RectF(.45f, .2f, .6f, .6f), Map.of());
        Bitmap scene = objectScene(List.of(cup, book), Color.RED, Color.GREEN);
        narration.update(List.of(cup, book), new Vision.Frame(scene, 200));
        var rejected = narration.next("es", false);
        check(rejected != null && narration.sceneState("es", rejected) == ObjectNarration.SceneState.CHECKING,
                "A target can start verification from the current frame");
        narration.lostFocus(250);
        rejected.focusLost = true;
        var verifying = narration.next("es", false);
        check(verifying != null && verifying != rejected
                        && narration.sceneState("es", verifying) == ObjectNarration.SceneState.SEARCHING,
                "Rejecting focus makes an older frame stale for the next target too");

        narration.update(List.of(), new Vision.Frame(scene, 300));
        check(narration.sceneState("es", verifying) == ObjectNarration.SceneState.SEARCHING,
                "A newer result without the subject cannot freshen pending verification");
        narration.update(List.of(book), new Vision.Frame(scene, 400));
        check(narration.sceneState("es", verifying) == ObjectNarration.SceneState.CHECKING,
                "A newer detection of the subject can show that focus verification is underway");
        narration.update(List.of(), new Vision.Frame(scene, 450));
        check(narration.sceneState("es") == ObjectNarration.SceneState.SEARCHING
                        && narration.sceneState("es", verifying) == ObjectNarration.SceneState.CHECKING,
                "A brief detector miss does not hide an active verification based on a fresh detection");
    }

    private static Bitmap objectScene(List<Vision.Detection> objects, int... colors) {
        Bitmap scene = Bitmap.createBitmap(250, 250, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(scene);
        Paint paint = new Paint();
        for (int i = 0; i < objects.size(); i++) {
            RectF box = objects.get(i).box();
            paint.setColor(colors[i]);
            canvas.drawRect(box.left * 250, box.top * 250, box.right * 250, box.bottom * 250, paint);
        }
        return scene;
    }

    private static void checkParallelNarration() {
        var cup = new Vision.Detection("cup", .87f, new RectF(.10f, .35f, .30f, .70f), Map.of());
        var mug = new Vision.Detection("mug", .62f, new RectF(.12f, .37f, .32f, .72f), Map.of());
        var otherMug = new Vision.Detection("mug", .70f, new RectF(.40f, .35f, .60f, .70f), Map.of());
        var calculator = new Vision.Detection("calculator", .75f, new RectF(.65f, .45f, .85f, .80f),
                Map.of("es", "la calculadora"));
        var frame = new Vision.Frame(objectScene(List.of(cup, otherMug, calculator),
                Color.RED, Color.GREEN, Color.BLUE), 1000);
        var narration = new ObjectNarration();
        narration.setParallel(true);
        narration.setSlowDetector(true);
        narration.update(List.of(cup), frame);
        var speaking = narration.next("es", false);
        check(speaking != null && speaking.object == cup, "A fast detection can be named before the second pass");

        var both = ParallelDetections.merge(List.of(cup), List.of(mug, calculator, otherMug));
        check(both.equals(List.of(cup, calculator, otherMug)), "Merge retains distinct objects and removes aliases");
        narration.update(both, frame, speaking, cup.box());
        check(speaking.index == 0 && speaking.object == cup, "Merging keeps the object currently spoken");
        speaking.named = true;
        var next = narration.next("en", false);
        check(next.object == otherMug, "Two objects of the same class are named separately");
        next.named = true;
        var last = narration.next("es", false);
        check(Words.noun(last.object, "es").equals("la calculadora"), "OWL-only objects are available to narrate");
        last.named = true;
        narration.update(List.of(mug, otherMug, calculator), new Vision.Frame(frame.image(), 3000));
        check(narration.next("en", false) == null && speaking.index == 0, "An alias in the next scan is not repeated");

        var window = new Vision.Detection("window", .9f, cup.box(), Map.of());
        check(ParallelDetections.merge(List.of(cup), List.of(window)).size() == 1,
                "Near-identical boxes for disagreeing labels are only named once");
        var tiny = new Vision.Detection("pen", .9f, new RectF(.13f, .38f, .15f, .40f), Map.of());
        check(ParallelDetections.merge(List.of(cup), List.of(tiny)).size() == 2,
                "A distinct small object nested in another box is preserved");
    }

    private static Vision.Settings settings(String detector, String backend, String action,
                                             String detectEndpoint, String actionEndpoint) {
        return new Vision.Settings(detector, backend, action, .35f, "es", detectEndpoint, actionEndpoint, "fixture", false);
    }

    private static Bitmap photo(File directory, String name) {
        Bitmap bitmap = BitmapFactory.decodeFile(new File(directory, name).getPath());
        check(bitmap != null, "Provide fixture via adb run-as: " + name);
        return Clips.scaled(bitmap);
    }

    private static boolean contains(Vision.Scan scan, String label) {
        return scan.objects().stream().anyMatch(item -> item.label().equals(label));
    }

    private static Bitmap shift(Bitmap source, int x) {
        Bitmap translated = Bitmap.createBitmap(source.getWidth(), source.getHeight(), Bitmap.Config.ARGB_8888);
        new Canvas(translated).drawBitmap(source, x, 0, null);
        return translated;
    }

    private static void check(boolean success, String error) {
        if (!success) throw new AssertionError(error);
    }
}
