package com.bluegrain.languagevision;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Bundle;
import android.os.Parcel;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.ViewAnimator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

final class ReplayChecks {
    private static final RectF BOX = new RectF(.1f, .8f, .3f, .9f);
    private static final String DETAIL = "A ceramic cup with a red handle, a wide rim, and a floral design. "
            + "The rim has a blue stripe with a pale border and a repeating leaf pattern.";
    private static final Class<?>[] NO_ARGS = new Class<?>[0];

    static String run(Instrumentation instrument) throws Exception {
        var intent = new Intent(instrument.getTargetContext(), MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        var activity = (MainActivity) instrument.startActivitySync(intent);
        instrument.waitForIdleSync();
        var bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888);
        var fixture = new AtomicReference<Fixture>();
        var laidOut = new CountDownLatch(1);
        ViewTreeObserver.OnGlobalLayoutListener layout = laidOut::countDown;
        var compactLaidOut = new CountDownLatch(1);
        ViewTreeObserver.OnGlobalLayoutListener compactLayout = compactLaidOut::countDown;
        try {
            onMain(instrument, () -> {
                var replay = new Fixture(activity, bitmap);
                fixture.set(replay);
                replay.checkVanishingTarget();
                replay.checkDescriptionChanges();
                replay.awaitLargeTextLayout(layout);
            });
            check(laidOut.await(5, TimeUnit.SECONDS), "The activity lays out longer text");
            onMain(instrument, () -> {
                fixture.get().checkLayout();
                fixture.get().checkQueueAndRecovery();
                fixture.get().checkFocusTransition();
                fixture.get().checkFasterLessonReplay();
                fixture.get().checkNewWordSupersedesRetry();
                fixture.get().checkReturningAppearance();
                fixture.get().checkFailedFirstName();
                fixture.get().checkLateVoiceInitialization();
                fixture.get().checkCaptionAfterSettings(true);
                fixture.get().checkCaptionAfterSettings(false);
                fixture.get().checkStartedNameFailure();
                fixture.get().checkNewFailureSupersedesExpiredRetry();
                fixture.get().checkManualVoiceRecovery();
                fixture.get().checkSpeechLanguageChange();
                fixture.get().checkLateActionAndLocalPreference();
                fixture.get().checkCaptionsOnlyProgress();
                fixture.get().awaitCompactLayout(compactLayout);
            });
            check(compactLaidOut.await(5, TimeUnit.SECONDS), "The activity lays out the compact lesson");
            var replay = fixture.get();
            onMain(instrument, () -> {
                replay.checkCompactLayout(250);
                TextView hint = (TextView) field(activity, "lessonHint");
                check(hint.getText().toString().equals("Captions only"), "The compact footer describes the captions-only lesson");
            });
            awaitWord(instrument, replay, "keyboard");
            onMain(instrument, replay::queueLateDescription);
            awaitWord(instrument, replay, "laptop");
            onMain(instrument, replay::checkLateDescription);
            var detailLayout = new CountDownLatch(1);
            ViewTreeObserver.OnGlobalLayoutListener detailLaidOut = detailLayout::countDown;
            try {
                onMain(instrument, () -> {
                    replay.copy.getViewTreeObserver().addOnGlobalLayoutListener(detailLaidOut);
                    replay.checkLongerDescription();
                });
                check(detailLayout.await(3, TimeUnit.SECONDS), "The longer caption lays out in the compact recap");
                onMain(instrument, replay::checkLateDescriptionScroll);
            } finally {
                onMain(instrument, () -> replay.removeLayoutListener(detailLaidOut));
            }
            awaitWord(instrument, replay, "suitcase");
            awaitWord(instrument, replay, "keyboard");
            onMain(instrument, () -> {
                replay.checkDescriptionAfterHold();
                replay.checkCompactOnlineStatus(250);
                replay.measureLesson(replay.dp(215), replay.dp(220));
                replay.checkCompactLayout(215);
                replay.checkCompactOnlineStatus(215);
                replay.checkCompactThreshold();
                replay.checkHttpActionSamplingMode();
            });
        } finally {
            onMain(instrument, () -> {
                if (fixture.get() != null) fixture.get().removeLayoutListener(layout);
                if (fixture.get() != null) fixture.get().removeLayoutListener(compactLayout);
                activity.finish();
                bitmap.recycle();
            });
        }
        return "Replay, simulated voice recovery, scheduled caption, tracking, focus and layout checks passed.";
    }

    private static void awaitWord(Instrumentation instrument, Fixture fixture, String expected) throws Exception {
        var shown = new CountDownLatch(1);
        var watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {
                if (expected.contentEquals(text)) shown.countDown();
            }
            @Override public void afterTextChanged(Editable text) {}
        };
        onMain(instrument, () -> {
            fixture.word.addTextChangedListener(watcher);
            if (expected.contentEquals(fixture.word.getText())) shown.countDown();
        });
        try {
            check(shown.await(13, TimeUnit.SECONDS), "The scheduled lesson advances to " + expected);
        } finally {
            onMain(instrument, () -> fixture.word.removeTextChangedListener(watcher));
        }
    }

    private static final class Fixture {
        private final MainActivity activity;
        private final Vision.Frame frame;
        private final RecordingSpeech engine;
        private final Button repeat, repeatSlowly;
        private final TextView word, description, error, status, liveDetail;
        private final View viewport;
        private final Viewfinder viewfinder;
        private final ScrollView copy;
        private float originalSize;
        private Object lastHeard;

        Fixture(MainActivity activity, Bitmap bitmap) throws Exception {
            this.activity = activity;
            frame = new Vision.Frame(bitmap, 0);
            engine = new RecordingSpeech(activity);
            ((TextToSpeech) field(activity, "speech")).shutdown();
            set(activity, "speech", engine);
            set(activity, "speechGeneration", (int) field(activity, "speechGeneration") + 1);
            ((View) field(activity, "viewport")).removeCallbacks((Runnable) field(activity, "speechInitTimeout"));
            invoke(activity, "attachSpeechListener", NO_ARGS);
            changeVoiceStatus("READY");

            repeat = (Button) field(activity, "repeat");
            repeatSlowly = (Button) field(activity, "repeatSlowly");
            word = (TextView) field(activity, "replayWord");
            description = (TextView) field(activity, "replayDescription");
            error = (TextView) field(activity, "replayError");
            status = (TextView) field(activity, "status");
            liveDetail = (TextView) field(activity, "actionText");
            viewport = (View) field(activity, "viewport");
            viewfinder = (Viewfinder) field(activity, "viewfinder");
            copy = (ScrollView) field(activity, "replayCopy");
        }

        void checkVanishingTarget() throws Exception {
            check(!repeat.isEnabled(), "Replay starts disabled before a word has been heard");
            set(activity, "speechSpeed", MainActivity.SpeechSpeed.SLOWER);
            enableFixtureCamera(Vision.ONLINE);
            scene(100, visible(1, "cup", ""));
            check(engine.latest().rate() == MainActivity.SpeechSpeed.SLOWER.rate,
                    "Automatic narration plays at the selected lesson speed");
            String cup = engine.latest().id();
            var target = (ObjectNarration.Target) field(activity, "narratedTarget");
            check(!word.getText().toString().equals("cup") && !target.named, "Queue acceptance is not proof of audio");
            check(BOX.equals(field(viewfinder, "box")), "The automatic name marks the actual object box");
            scene(2500);
            check(field(viewfinder, "box") == null, "A vanished object loses the live marker");
            scene(3000, visible(2, "cup", ""));
            engine.started(cup);
            check(word.getText().toString().equals("cup") && target.named, "Matching audio start remembers the word");
            engine.done(cup);

            allowNextName();
            int calls = engine.calls.size();
            invoke(activity, "speakNextName", NO_ARGS);
            check(engine.calls.size() == calls, "An appearance returning under a new track ID is not named again");
        }

        void checkDescriptionChanges() throws Exception {
            scene(3100, visible(3, "bottle", DETAIL));
            String automatic = engine.latest().id();
            engine.started(automatic);
            repeat.performClick();
            engine.done(automatic);
            Call playback = engine.latest();
            check(playback.text().equals("bottle") && !playback.id().equals(automatic),
                    "The queued repeat starts a fresh utterance for the requested word");
            check(playback.rate() == MainActivity.SpeechSpeed.SLOWER.rate,
                    "Repeat follows the selected slower lesson speed");

            String newDetail = DETAIL + " Its shape is easy to recognize.";
            scene(3200, visible(3, "bottle", newDetail));
            set(activity, "selectedAction", new Vision.Action("moving", Map.of()));
            invoke(activity, "renderWords", NO_ARGS);
            check(description.getText().toString().equals(newDetail + "\nmoving")
                            && liveDetail.getVisibility() == View.GONE && playback.equals(engine.latest()),
                    "A replaying object's updates stay in the recap without changing its playback");
            scene(3250, visible(3, "bottle", newDetail), visible(12, "chair", ""));
            set(activity, "selected", 1);
            set(activity, "selectedAction", new Vision.Action("turning", Map.of()));
            invoke(activity, "renderWords", NO_ARGS);
            check(liveDetail.getText().toString().equals("turning") && liveDetail.getVisibility() == View.VISIBLE
                            && description.getText().toString().equals(newDetail + "\nmoving"),
                    "Another object's action stays in the camera preview");
            scene(3300, visible(3, "bottle", ""));
            check(description.getText().toString().equals(newDetail + "\nmoving"),
                    "A blank detail and an unavailable action keep their last known values");

            invoke(activity, "hideFinishedFocus", NO_ARGS);
            check(field(viewfinder, "box") == null, "The lesson marker times out while replay continues");
            String afterTimeout = newDetail + " The body is glass.";
            scene(3400, visible(3, "bottle", afterTimeout));
            check(description.getText().toString().equals(afterTimeout + "\nmoving")
                            && field(viewfinder, "box") == null,
                    "The same tracked object can update the recap without restoring the marker");
            String afterReplacement = afterTimeout + " Its neck is narrow.";
            scene(5750, visible(8, "bottle", afterReplacement));
            check(description.getText().toString().equals(afterTimeout + "\nmoving")
                            && playback.id().equals(field(activity, "utteranceId")),
                    "Replay keeps the known caption while the new track waits for ordinary matching");
            allowNextName();
            engine.done(playback.id());
            check(description.getText().toString().equals(afterReplacement + "\nmoving")
                            && field(viewfinder, "box") == null && liveDetail.getVisibility() == View.GONE,
                    "Ordinary matching links the replacement's detail after the original track expires");
        }

        void awaitLargeTextLayout(ViewTreeObserver.OnGlobalLayoutListener layout) {
            check(description.getMaxLines() == Integer.MAX_VALUE && description.getEllipsize() == null,
                    "The scrollable recap exposes the full description");
            originalSize = description.getTextSize();
            copy.getViewTreeObserver().addOnGlobalLayoutListener(layout);
            description.setTextSize(TypedValue.COMPLEX_UNIT_PX, originalSize * 2);
        }

        void removeLayoutListener(ViewTreeObserver.OnGlobalLayoutListener layout) {
            copy.getViewTreeObserver().removeOnGlobalLayoutListener(layout);
        }

        void checkLayout() {
            var sceneBounds = new Rect();
            var recapBounds = new Rect();
            check(viewport.getGlobalVisibleRect(sceneBounds) && copy.getGlobalVisibleRect(recapBounds)
                            && (recapBounds.top >= sceneBounds.bottom || recapBounds.left >= sceneBounds.right),
                    "The activity lays out the recap outside the camera viewport");
            copy.scrollTo(0, Integer.MAX_VALUE);
            check(copy.getScrollY() > 0 && copy.getChildAt(0).getBottom() - copy.getScrollY() <= copy.getHeight(),
                    "The end of a large description remains reachable by scrolling");
            copy.scrollTo(0, 0);
            description.setTextSize(TypedValue.COMPLEX_UNIT_PX, originalSize);
        }

        void awaitCompactLayout(ViewTreeObserver.OnGlobalLayoutListener layout) {
            View root = lessonRoot();
            var params = root.getLayoutParams();
            params.width = dp(250) + root.getPaddingLeft() + root.getPaddingRight();
            params.height = dp(220) + root.getPaddingTop() + root.getPaddingBottom();
            root.getViewTreeObserver().addOnGlobalLayoutListener(layout);
            root.setLayoutParams(params);
        }

        void checkCompactLayout(int widthDp) throws Exception {
            View root = lessonRoot();
            check(root.getWidth() - root.getPaddingLeft() - root.getPaddingRight() == dp(widthDp)
                            && root.getHeight() - root.getPaddingTop() - root.getPaddingBottom() == dp(220),
                    "The real activity parent measures the " + widthDp + " by 220dp lesson area");
            var cameraBounds = new Rect();
            var recapBounds = new Rect();
            var normalBounds = new Rect();
            var slowBounds = new Rect();
            check(viewport.getGlobalVisibleRect(cameraBounds) && copy.getGlobalVisibleRect(recapBounds)
                            && cameraBounds.height() >= dp(90) && cameraBounds.width() >= dp(90)
                            && cameraBounds.right <= recapBounds.left,
                    "The " + widthDp + "dp lesson keeps useful camera space beside the scrollable recap: "
                            + cameraBounds + ", " + recapBounds);
            check(repeat.getGlobalVisibleRect(normalBounds) && repeatSlowly.getGlobalVisibleRect(slowBounds)
                            && normalBounds.height() >= dp(48) && slowBounds.height() >= dp(48)
                            && normalBounds.width() >= dp(48) && slowBounds.width() >= dp(48),
                    "Both compact replay controls retain full touch targets");
            View setUpVoice = (View) field(activity, "setUpVoice");
            var setupBounds = new Rect();
            check(setUpVoice.getGlobalVisibleRect(setupBounds) && setupBounds.height() >= dp(48)
                            && setupBounds.width() >= dp(48) && setupBounds.top >= cameraBounds.bottom
                            && "Set up voice".contentEquals(setUpVoice.getContentDescription()),
                    "Voice setup stays reachable below the compact lesson at " + widthDp + "dp");
        }

        void checkCompactOnlineStatus(int widthDp) throws Exception {
            var online = (ViewAnimator) field(activity, "onlineStatus");
            var cue = (TextView) field(activity, "onlineCue");
            var hint = (TextView) field(activity, "lessonHint");
            String endpoint = HttpModel.ONLINE_ENDPOINT;
            set(activity, "settings", new Vision.Settings(Vision.ONLINE, "Auto", Vision.OFF, .5f, "en",
                    "", endpoint, "", "", false, endpoint));
            set(field(activity, "camera"), "trackingAvailable", true);
            showOnlineState("AVAILABLE");
            description.setText(DETAIL.repeat(20));
            description.setVisibility(View.VISIBLE);
            var lessonHints = (LessonHint) field(activity, "lessonHints");
            long settledSince = SystemClock.uptimeMillis() - LessonHint.SETTLE_MS;
            lessonHints.request(LessonHint.Message.NONE, settledSince);
            lessonHints.request(LessonHint.Message.SEARCHING, settledSince);
            invoke(activity, "renderLessonHint", NO_ARGS);
            View voiceSetup = (View) field(activity, "setUpVoice");
            check(voiceSetup.getVisibility() == View.VISIBLE
                            && activity.getString(R.string.lesson_hint_searching).contentEquals(hint.getText()),
                    "The settled Quiet searching hint remains when voice setup is offered");
            liveDetail.setText("Turns");
            liveDetail.setVisibility(View.VISIBLE);
            measureLesson(dp(widthDp), dp(220));
            copy.scrollTo(0, 0);
            var viewportBounds = new Rect();
            check(viewport.getGlobalVisibleRect(viewportBounds)
                            && ((TextView) online.getCurrentView()).getText().toString()
                                    .equals(activity.getString(R.string.online_vision_available))
                            && cue.getVisibility() == View.INVISIBLE,
                    "An available adapter keeps its full status in the recap and leaves the camera clear");
            showOnlineState("UNAVAILABLE");
            measureLesson(dp(widthDp), dp(220));
            checkCompactCue(cue, hint, viewportBounds, R.string.online_vision_offline);
            set(activity, "settings", new Vision.Settings(Vision.ONLINE, "Auto", Vision.OFF, .5f, "en",
                    "", "", "https://example.test/action", "", false, endpoint));
            invoke(activity, "renderOnlineStatus", NO_ARGS);
            measureLesson(dp(widthDp), dp(220));
            checkCompactCue(cue, hint, viewportBounds, R.string.online_vision_set_url);
            check(!online.getGlobalVisibleRect(new Rect()), "A long recap pushes the full Online message below the fold");
            copy.scrollTo(0, description.getTop());
            var descriptionBounds = new Rect();
            check(description.getGlobalVisibleRect(descriptionBounds) && descriptionBounds.height() >= description.getLineHeight(),
                    "An entire line of the long recap can be read while scrolling: visible "
                            + descriptionBounds.height() + ", line " + description.getLineHeight()
                            + ", recap height " + copy.getHeight());
            var detail = (TextView) online.getCurrentView();
            var detailArea = new Rect(0, 0, detail.getWidth(), detail.getHeight());
            copy.offsetDescendantRectToMyCoords(detail, detailArea);
            int detailTop = detailArea.top;
            copy.scrollTo(0, detailTop);
            var detailBounds = new Rect();
            check(copy.getScrollY() > 0 && detail.getLocalVisibleRect(detailBounds) && detailBounds.top == 0
                            && detailBounds.height() >= detail.getLineHeight(),
                    "Scrolling reaches the start of the Online status and reveals at least one whole line");
            copy.scrollTo(0, detailTop + detail.getHeight() - copy.getHeight());
            check(detail.getLocalVisibleRect(detailBounds) && detailBounds.bottom == detail.getHeight()
                            && detailBounds.height() >= detail.getLineHeight(),
                    "Scrolling reveals the whole last line of the Online status");
        }

        private void showOnlineState(String state) throws Exception {
            Object current = field(activity, "onlineConnection");
            for (Object candidate : current.getClass().getEnumConstants()) {
                if (((Enum<?>) candidate).name().equals(state)) {
                    set(activity, "onlineConnection", candidate);
                    invoke(activity, "renderOnlineStatus", NO_ARGS);
                    return;
                }
            }
            throw new AssertionError("Unknown Online state " + state);
        }

        private void checkCompactCue(TextView cue, TextView hint, Rect originalPreview, int message) {
            var cueBounds = new Rect();
            var captionBounds = new Rect();
            var previewBounds = new Rect();
            String expected = activity.getString(message);
            boolean previewVisible = viewport.getGlobalVisibleRect(previewBounds);
            boolean cueVisible = cue.getGlobalVisibleRect(cueBounds);
            boolean captionVisible = liveDetail.getGlobalVisibleRect(captionBounds);
            boolean searchingVisible = hint.getGlobalVisibleRect(new Rect())
                    && activity.getString(R.string.lesson_hint_searching).contentEquals(hint.getText());
            check(previewVisible && originalPreview.equals(previewBounds)
                            && cue.getVisibility() == View.VISIBLE && cue.getText().toString().equals(expected)
                            && cueVisible && captionVisible && cueBounds.bottom <= captionBounds.top && searchingVisible,
                    expected + " stays visible above the caption without changing camera or lesson guidance: "
                            + originalPreview + ", " + previewBounds + ", " + cue.getText() + " " + cueBounds
                            + ", caption " + captionBounds + " (visible " + captionVisible + ")"
                            + ", Searching hint visible " + searchingVisible);
        }

        void checkCompactThreshold() throws Exception {
            var root = (ViewGroup) lessonRoot();
            var hint = (View) ((View) field(activity, "lessonHint")).getParent();
            var online = (View) field(activity, "onlineStatus");
            var controls = root.getChildAt(root.getChildCount() - 1);
            measureLesson(dp(400), dp(500));
            int width = View.MeasureSpec.makeMeasureSpec(dp(400), View.MeasureSpec.EXACTLY);
            int unconstrained = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
            hint.measure(width, unconstrained);
            online.measure(width, unconstrained);
            controls.measure(width, unconstrained);
            int chromeHeight = hint.getMeasuredHeight() + online.getMeasuredHeight() + controls.getMeasuredHeight()
                    - controls.getPaddingTop() - controls.getPaddingBottom() + 2 * dp(12)
                    + ((LinearLayout.LayoutParams) hint.getLayoutParams()).topMargin;
            var lesson = (LinearLayout) viewport.getParent();

            measureLesson(dp(400), chromeHeight + dp(279));
            check(lesson.getOrientation() == LinearLayout.HORIZONTAL && inside(online, copy),
                    "Immediately below the threshold, the Online footer and horizontal Replay switch together");
            measureLesson(dp(400), chromeHeight + dp(280));
            check(lesson.getOrientation() == LinearLayout.VERTICAL && inside(online, root) && !inside(online, lesson),
                    "At the threshold the Online footer returns below the vertical lesson");
        }

        void checkHttpActionSamplingMode() throws Exception {
            var camera = field(activity, "camera");
            String endpoint = HttpModel.ONLINE_ENDPOINT;
            for (boolean genericGrant : new boolean[] {false, true}) {
                set(activity, "settings", new Vision.Settings(Vision.ONLINE, "Auto", Vision.REMOTE, .5f, "en",
                        "", endpoint, "https://example.test/action", "", genericGrant, endpoint));
                invoke(activity, "configureTracking", NO_ARGS);
                check((boolean) field(camera, "scanFramesOnly") == !genericGrant,
                        "The capture-mode toggle permits continuous sampling only when the separate action grant is on");
            }
        }

        private boolean inside(View child, ViewGroup container) {
            for (ViewParent parent = child.getParent(); parent != null; parent = parent.getParent()) {
                if (parent == container) return true;
            }
            return false;
        }

        private void measureLesson(int width, int height) {
            View root = lessonRoot();
            int fullWidth = width + root.getPaddingLeft() + root.getPaddingRight();
            int fullHeight = height + root.getPaddingTop() + root.getPaddingBottom();
            root.measure(View.MeasureSpec.makeMeasureSpec(fullWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(fullHeight, View.MeasureSpec.EXACTLY));
            root.layout(root.getLeft(), root.getTop(), root.getLeft() + fullWidth, root.getTop() + fullHeight);
        }

        private View lessonRoot() {
            return ((ViewGroup) activity.findViewById(android.R.id.content)).getChildAt(0);
        }

        int dp(int value) {
            return Math.round(value * activity.getResources().getDisplayMetrics().density);
        }

        void checkQueueAndRecovery() throws Exception {
            allowNextName();
            scene(5850, visible(4, "table", ""));
            String stopped = engine.latest().id();
            invoke(activity, "stopCamera", NO_ARGS);

            enableFixtureCamera(Vision.ONLINE);
            scene(5950, visible(5, "vase", DETAIL));
            String current = engine.latest().id();
            int calls = engine.calls.size();
            engine.started(stopped);
            check(current.equals(field(activity, "utteranceId")) && word.getText().toString().equals("bottle"),
                    "A canceled utterance's late callback cannot affect current speech");
            repeatSlowly.performClick();
            check(engine.calls.size() == calls, "Slow replay waits behind the automatic utterance");
            set(activity, "selectedAction", new Vision.Action("moving", Map.of()));
            invoke(activity, "renderWords", NO_ARGS);
            engine.started(current);
            check(word.getText().toString().equals("vase"), "The next matched callback commits its own word");
            scene(5975, visible(5, "vase", ""));
            engine.failed(current);
            check(description.getText().toString().equals(DETAIL + "\nmoving"),
                    "A temporary blank detection and playback failure keep the word's known detail and action");
            check(error.getText().toString().contains("The queued repeat did not play.")
                            && word.getText().toString().equals("vase") && !repeat.isEnabled()
                            && (boolean) field(activity, "cameraEnabled"),
                    "A failed automatic utterance keeps its caption and retains the queued repeat");
            allowNextName();
            scene(6000, visible(7, "door", DETAIL));
            check(word.getText().toString().equals("door") && description.getText().toString().equals(DETAIL)
                            && error.getVisibility() == View.GONE,
                    "New captions stay at the top of the recap while voice setup is needed");
            scene(6010, visible(7, "door", DETAIL), visible(20, "lamp", ""));
            check(word.getText().toString().equals("door"), "The next object is eligible after the current caption");
            allowNextName();
            int beforeRecovery = engine.calls.size();
            recoverVoice();
            invoke(activity, "speakNextName", NO_ARGS);
            check(word.getText().toString().equals("bottle") && repeat.isEnabled()
                            && error.getVisibility() == View.VISIBLE && engine.calls.size() == beforeRecovery,
                    "Returning from setup gives the retained repeat its own retry window before an eligible name");

            repeat.performClick();
            Call firstTry = engine.latest();
            check(firstTry.text().equals("bottle") && firstTry.rate() < MainActivity.SpeechSpeed.SLOWER.rate,
                    "The first retry preserves the explicitly queued word and its slow rate");
            engine.failed(firstTry.id());
            check(error.getVisibility() == View.GONE && !repeatSlowly.isEnabled()
                            && error.getText().toString().equals("Could not repeat the word."),
                    "A playback error replaces the queued-repeat diagnostic and disables playback");
            invoke(activity, "stopCamera", NO_ARGS);
            check(!(boolean) field(activity, "cameraEnabled") && field(viewfinder, "box") == null,
                    "Stop clears the live marker while retaining the failed repeat");
            String visibleCaption = word.getText().toString();
            String visibleDescription = description.getText().toString();
            restoreSavedVoiceSetup();
            check(visibleCaption.contentEquals(word.getText()) && visibleDescription.contentEquals(description.getText())
                            && !repeat.isEnabled() && !(boolean) field(activity, "cameraEnabled"),
                    "Recreation restores the visible caption and keeps a stopped camera off during voice setup");
            recoverVoice();
            check(error.getVisibility() == View.VISIBLE, "The playback diagnostic appears after voice recovery");
            repeat.performClick();
            Call replay = engine.latest();
            check(replay.text().equals("bottle") && replay.rate() == firstTry.rate(),
                    "Another slow retry keeps the exact word and rate");
            check(field(viewfinder, "box") == null,
                    "Submitting replay with the camera stopped does not create a marker");
            check(MainActivity.SpeechSpeed.timeoutMs(replay.rate()) > MainActivity.SpeechSpeed.SLOWER.timeoutMs(),
                    "The calculated timeout is longer for slow replay than for a slower lesson");
            int stops = engine.stops;
            // Skip binding the device camera while still exercising the Start transition.
            set(activity, "paused", true);
            invoke(activity, "startCamera", NO_ARGS);
            check(replay.id().equals(field(activity, "utteranceId")) && stops == engine.stops,
                    "Start preserves the requested replay");
            set(activity, "paused", false);
            set(activity, "latest", frame);
            scene(6050, visible(6, "car", ""));
            check(replay.equals(engine.latest()), "A real next target waits for replay");
            invoke(activity, "showStatus", new Class<?>[]{String.class}, "Camera message");
            engine.started(replay.id());
            check(error.getVisibility() == View.GONE && status.getText().toString().equals("Camera message"),
                    "Successful replay clears its own error");
            allowNextName();
            engine.done(replay.id());
            check(replay.equals(engine.latest()) && word.getText().toString().equals("vase")
                            && description.getText().toString().equals(DETAIL + "\nmoving") && repeat.isEnabled(),
                    "The failed automatic word is still available after the explicit queued replay plays");
            retryAndFinish("vase");
            check(engine.latest().text().equals("car"), "Automatic narration resumes with the next detected object");
            engine.done(engine.latest().id());
        }

        void checkFocusTransition() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            enableFixtureCamera(Vision.OWL);
            set(field(activity, "camera"), "trackingAvailable", true);
            invoke(activity, "showLiveDetections", new Class<?>[]{Vision.Frame.class, List.class},
                    frame, List.of(detection("chair", "")));
            int calls = engine.calls.size();
            check(!repeat.isEnabled(), "Pending focus holds the speech slot");
            int focus = (int) field(activity, "focusId");
            invoke(activity, "onTrackedFocus", new Class<?>[]{FocusTracker.Position.class},
                    new FocusTracker.Position(focus, 100, 1, BOX));
            check(engine.calls.size() == calls + 1 && repeat.isEnabled(),
                    "Successful focus starts a name and enables replay during engine startup");
            repeat.performClick();
            check(engine.calls.size() == calls + 1, "Replay queues instead of interrupting a verified automatic name");
            String chair = engine.latest().id();
            engine.started(chair);
            check(word.getText().toString().equals("chair"), "The automatic word becomes current when it starts");
            engine.done(chair);
            Call replay = engine.latest();
            check(replay.text().equals("car") && !replay.id().equals(chair),
                    "The queued repeat plays the earlier word in a fresh utterance");
            engine.started(replay.id());
            engine.done(replay.id());
            check(word.getText().toString().equals("car"), "The audible replay becomes the last spoken word");
            repeat.performClick();
            check(engine.latest().text().equals("car") && !engine.latest().id().equals(replay.id()),
                    "The next repeat plays the last word heard");
            engine.done(engine.latest().id());
        }

        void checkFasterLessonReplay() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            set(activity, "speechSpeed", MainActivity.SpeechSpeed.FASTER);
            repeat.performClick();
            check(engine.latest().rate() == MainActivity.SpeechSpeed.FASTER.rate,
                    "Repeat uses the updated lesson speed");
            engine.done(engine.latest().id());
        }

        void checkNewWordSupersedesRetry() throws Exception {
            String previousWord = word.getText().toString();
            Object heard = field(activity, "lastWord");
            engine.rejectNext = true;
            repeat.performClick();
            check(error.getText().toString().equals("Android speech could not start the repeat.")
                            && status.getText().toString().isBlank() && !repeat.isEnabled()
                            && word.getText().toString().equals(previousWord) && field(activity, "lastWord") == heard,
                    "A submit rejection keeps the last spoken word and leaves the camera status clear");
            changeVoiceStatus("CHECKING");
            check(!repeat.isEnabled() && !repeatSlowly.isEnabled() && error.getVisibility() == View.GONE,
                    "Replay stays unavailable during the voice recheck");
            changeVoiceStatus("READY");
            check(repeat.isEnabled(), "Voice recovery makes the rejected repeat available");
            enableFixtureCamera(Vision.ONLINE);
            scene(6600, visible(9, "microwave", "First microwave"));
            Call automatic = engine.latest();
            engine.started(automatic.id());
            check(word.getText().toString().equals("microwave") && error.getVisibility() == View.GONE,
                    "A newer automatic word supersedes an obsolete retry");
            repeat.performClick();
            engine.done(automatic.id());
            Call replay = engine.latest();
            check(replay.text().equals("microwave") && !replay.id().equals(automatic.id()),
                    "The buttons now replay the newly heard word");

            var otherBox = new RectF(.15f, .8f, .35f, .9f);
            var second = new OnlineTracks.Visible(10,
                    new Vision.Detection("microwave", .9f, otherBox, Map.of(), "Second microwave"), true);
            scene(6700, visible(9, "microwave", "First microwave"), second);
            scene(6800, second);
            check(description.getText().toString().equals("First microwave") && field(viewfinder, "box") == null,
                    "A nearby track cannot take ownership of the recap during a brief occlusion");
            allowNextName();
            engine.done(replay.id());
            Call secondObject = engine.latest();
            check(secondObject.text().equals("microwave") && !secondObject.id().equals(replay.id())
                            && otherBox.equals(field(viewfinder, "box")),
                    "The distinct nearby track remains eligible for its own name");
            scene(6900, visible(9, "microwave", "First microwave returns"), second);
            check(description.getText().toString().equals("First microwave returns")
                            && otherBox.equals(field(viewfinder, "box")),
                    "The original track restores its recap while the other keeps its own marker");
            engine.done(secondObject.id());
        }

        void checkReturningAppearance() throws Exception {
            allowNextName();
            frame.image().eraseColor(Color.rgb(50, 50, 50));
            scene(7000, visible(13, "sink", "A kitchen sink"));
            engine.done(engine.latest().id());
            int calls = engine.calls.size();

            allowNextName();
            frame.image().eraseColor(Color.rgb(65, 65, 65));
            scene(9400, visible(14, "sink", "A steel kitchen sink"));
            check(engine.calls.size() == calls && description.getText().toString().equals("A steel kitchen sink"),
                    "The first replacement continues the original recap");

            frame.image().eraseColor(Color.rgb(80, 80, 80));
            String returningCaption = "A steel kitchen sink with a drain";
            scene(11800, visible(15, "sink", returningCaption));
            check(engine.calls.size() == calls && description.getText().toString().equals(returningCaption),
                    "The second replacement matches the updated appearance without naming it again");

            scene(11900, visible(16, "book", "A book"));
            engine.done(engine.latest().id());
            allowNextName();
            invoke(activity, "hideFinishedFocus", NO_ARGS);
            scene(14300, visible(17, "sink", returningCaption));
            check(engine.calls.size() == calls + 1 && word.getText().toString().equals("book")
                            && liveDetail.getText().toString().equals(returningCaption),
                    "A returning object's unchanged caption is shown while a different word stays in the recap");
        }

        void checkFailedFirstName() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            set(activity, "lastWord", null);
            enableFixtureCamera(Vision.ONLINE);
            engine.rejectNext = true;
            scene(14400, visible(22, "scarf", "A blue scarf"));
            check(word.getText().toString().equals("scarf") && description.getText().toString().equals("A blue scarf")
                            && field(activity, "lastWord") == null && !repeat.isEnabled()
                            && (boolean) field(activity, "cameraEnabled"),
                    "A rejected first name stays visible and retryable without becoming audible or stopping the camera");
            recoverVoice();
            check(repeat.isEnabled() && error.getVisibility() == View.VISIBLE
                            && description.getText().toString().equals("A blue scarf"),
                    "The rejected first name and its description are offered after simulated voice recovery");
            retryAndFinish("scarf");
        }

        void checkLateVoiceInitialization() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            Object heard = field(activity, "lastWord");
            invoke(activity, "onVoiceSettingsReturned", NO_ARGS);
            ((Runnable) field(activity, "speechInitTimeout")).run();
            enableFixtureCamera(Vision.ONLINE);
            scene(14500, visible(23, "lamp", "A table lamp"));
            check(word.getText().toString().equals("lamp") && !repeat.isEnabled()
                            && field(activity, "lastWord") == heard,
                    "Initialization timeout features the current caption while the earlier spoken word stays recorded");
            finishVoiceInitialization();
            check(word.getText().toString().equals("lamp") && repeat.isEnabled(),
                    "Late engine success enables Repeat for the word already in the recap");
            retryAndFinish("lamp");
        }

        void checkCaptionAfterSettings(boolean hasEarlierAudio) throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            Object earlier = hasEarlierAudio ? field(activity, "lastWord") : null;
            set(activity, "lastWord", earlier);
            invoke(activity, "onVoiceSettingsReturned", NO_ARGS);
            ((Runnable) field(activity, "speechInitTimeout")).run();
            enableFixtureCamera(Vision.ONLINE);
            String object = hasEarlierAudio ? "umbrella" : "bicycle";
            scene(14510, visible(25, object, "The current object"));
            check(field(activity, "retryReplay") == null && word.getText().toString().equals(object),
                    "Engine failure can leave a visible word without an explicit retry request");
            returnFromMockedVoiceSetup();
            check(field(activity, "readingWord") == null && field(activity, "lastWord") == earlier
                            && word.getText().toString().equals(object) && repeat.isEnabled(),
                    "The simulated settings return recalls the last caption independently of earlier audio");
            retryAndFinish(object);
        }

        void checkStartedNameFailure() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            set(activity, "lastWord", null);
            enableFixtureCamera(Vision.ONLINE);
            scene(14520, visible(27, "clock", "A round clock"));
            Call automatic = engine.latest();
            engine.started(automatic.id());
            engine.failed(automatic.id());
            allowNextName();
            scene(14530, visible(27, "clock", "A round clock"), visible(28, "bench", ""));
            recoverVoice();
            check(automatic.id().equals(engine.latest().id()) && repeat.isEnabled()
                            && word.getText().toString().equals("clock") && description.getText().toString().equals("A round clock"),
                    "A name that started before failing gets a retry opportunity before the next subject");
            retryAndFinish("clock");
            engine.done(engine.latest().id());
        }

        void checkNewFailureSupersedesExpiredRetry() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            ((ObjectNarration) field(activity, "objectNarration")).clear();
            Object lastAudible = field(activity, "lastWord");
            enableFixtureCamera(Vision.ONLINE);
            engine.rejectNext = true;
            scene(14540, visible(80, "lamp", "A bedside lamp"));
            Call firstFailure = engine.latest();
            check(firstFailure.text().equals("lamp") && !repeat.isEnabled(),
                    "The first rejected automatic word needs voice recovery");

            returnFromMockedVoiceSetup();
            enableFixtureCamera(Vision.ONLINE);
            int callsBeforeNextName = engine.calls.size();
            scene(14550, visible(81, "bicycle", "A bicycle with a basket"));
            check(repeat.isEnabled() && word.getText().toString().equals("lamp")
                            && engine.calls.size() == callsBeforeNextName,
                    "The prior failed word keeps its retry opportunity while the recovery window is open");

            // Move the deadline into the past and run the same continuation the app scheduled.
            set(activity, "replayRecoveryUntil", SystemClock.elapsedRealtime() - 1);
            engine.rejectNext = true;
            ((Runnable) field(activity, "resumeAfterVoiceRecovery")).run();
            Call newFailure = engine.latest();
            check(engine.calls.size() == callsBeforeNextName + 1 && !newFailure.id().equals(firstFailure.id())
                            && newFailure.text().equals("bicycle") && field(activity, "utteranceId") == null
                            && field(activity, "lastWord") == lastAudible && !repeat.isEnabled()
                            && (boolean) field(activity, "cameraEnabled"),
                    "The new name rejects before speaking and leaves the camera and audible history intact");

            returnFromMockedVoiceSetup();
            check(repeat.isEnabled() && word.getText().toString().equals("bicycle")
                            && description.getText().toString().equals("A bicycle with a basket")
                            && error.getVisibility() == View.VISIBLE,
                    "Recovery offers the most recent rejected name and its own description");
            retryAndFinish("bicycle");
        }

        void checkManualVoiceRecovery() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            changeVoiceStatus("MISSING_VOICE");
            set(activity, "voiceSettingsUnavailable", true);
            int previousAttempt = (int) field(activity, "speechGeneration");
            invoke(activity, "onStop", NO_ARGS);
            invoke(activity, "onStart", NO_ARGS);
            check((int) field(activity, "speechGeneration") == previousAttempt + 1,
                    "Returning after manual setup rechecks the selected voice");
            finishVoiceInitialization();
            check(!(boolean) field(activity, "voiceSettingsUnavailable"),
                    "A successful manual voice recheck clears its instructions");
        }

        void checkSpeechLanguageChange() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            enableFixtureCamera(Vision.ONLINE);
            int attempt = (int) field(activity, "speechGeneration");
            set(activity, "settings", new Vision.Settings(Vision.ONLINE, "Auto", Vision.MOTION, .5f, "fr",
                    "", "", "", false));
            invoke(activity, "changeSpeechLanguage", NO_ARGS);
            check(field(activity, "speech") == engine && (int) field(activity, "speechGeneration") == attempt
                            && engine.selectedLanguage.equals(Locale.FRENCH),
                    "A healthy engine selects the installed language without restarting");
            engine.languageResult = TextToSpeech.LANG_MISSING_DATA;
            invoke(activity, "changeSpeechLanguage", NO_ARGS);
            check(field(activity, "voiceStatus").toString().equals("MISSING_VOICE"),
                    "An unavailable language is detected on the existing engine");
            engine.languageResult = TextToSpeech.LANG_AVAILABLE;
            // Configure clears prior-language appearances and recap before selecting the new voice.
            ((ObjectNarration) field(activity, "objectNarration")).clear();
            set(activity, "lastWord", null);
            set(activity, "lastVisualWord", null);
            invoke(activity, "clearScene", NO_ARGS);
            set(activity, "latest", frame);
            int calls = engine.calls.size();
            scene(14600, visible(24, "bowl", "A ceramic bowl"));
            check(word.getText().toString().equals("le bol"),
                    "A missing selected voice still shows the first caption, found " + word.getText());
            allowNextName();
            scene(14650, visible(29, "cup", "A ceramic cup"));
            check(word.getText().toString().equals("la tasse") && engine.calls.size() == calls
                            && field(activity, "lastWord") == null && field(activity, "retryReplay") == null,
                    "Captions progress in the selected language without recording audio or a failed replay");
            invoke(activity, "stopCamera", NO_ARGS);
            recoverVoice();
            check(word.getText().toString().equals("la tasse") && error.getVisibility() == View.GONE,
                    "Voice recovery keeps the latest caption without showing a failure for unsubmitted audio");
            retryAndFinish("la tasse");
            engine.languageResult = TextToSpeech.LANG_MISSING_DATA;
            invoke(activity, "changeSpeechLanguage", NO_ARGS);
            engine.languageResult = TextToSpeech.LANG_AVAILABLE;
        }

        void checkLateActionAndLocalPreference() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            changeVoiceStatus("MISSING_VOICE");
            enableFixtureCamera(Vision.ONLINE);
            set(activity, "latest", null);
            set(activity, "processing", true);
            try {
                invoke(activity, "onCameraFrame", new Class<?>[]{Vision.Frame.class}, frame);
            } finally {
                set(activity, "processing", false);
            }
            int calls = engine.calls.size();
            var remote = new OnlineTracks.Visible(89,
                    new Vision.Detection("giraffe", .9f, new RectF(.01f, .1f, .09f, .2f), Map.of(), ""), false);
            var local = visible(87, "skateboard", "A board");
            scene(14685, remote, local);
            check(word.getText().toString().equals("skateboard"),
                    "The first caption can prefer a local object to an earlier Online-only object");

            long deadline = SystemClock.elapsedRealtime() + 750;
            invoke(activity, "scheduleCaptionAdvance", new Class<?>[]{long.class}, deadline);
            scene(14690, remote, local, visible(88, "toaster", ""));
            set(activity, "selectedAction", new Vision.Action(DETAIL, Map.of()));
            invoke(activity, "renderWords", NO_ARGS);
            check(description.getText().toString().equals("A board\n" + DETAIL)
                            && (long) field(activity, "nextNameAfter") > deadline,
                    "A late attributed action extends the reading window for the current caption");
            invoke(activity, "speakNextName", NO_ARGS);
            check(word.getText().toString().equals("skateboard") && engine.calls.size() == calls,
                    "The next target cannot preempt time to read the action");

            allowNextName();
            invoke(activity, "speakNextName", NO_ARGS);
            check(word.getText().toString().equals("giraffe"),
                    "The Online-only name gets its turn ahead of a later local object");
        }

        void checkCaptionsOnlyProgress() throws Exception {
            invoke(activity, "stopCamera", NO_ARGS);
            lastHeard = field(activity, "lastWord");
            set(activity, "voiceSettingsUnavailable", true);
            invoke(activity, "renderVoiceNotice", NO_ARGS);
            var hint = (TextView) field(activity, "lessonHint");
            View voiceButton = (View) field(activity, "setUpVoice");
            check(voiceButton.getVisibility() == View.VISIBLE
                            && hint.getText().toString().equals(activity.getString(R.string.lesson_hint_idle))
                            && voiceButton.getContentDescription().toString().contains("Android settings"),
                    "Manual voice setup stays accessible alongside the idle camera guidance");
            set(activity, "voiceSettingsUnavailable", false);
            invoke(activity, "renderVoiceNotice", NO_ARGS);
            enableFixtureCamera(Vision.ONLINE);
            int calls = engine.calls.size();
            scene(14700, visible(18, "laptop", "Open"), visible(19, "keyboard", ""));
            check(word.getText().toString().equals("laptop") && description.getText().toString().equals("Open"),
                    "The captions-only lesson remembers the current word and its description");
            check((long) field(activity, "nextNameAfter") > SystemClock.elapsedRealtime() + 2000,
                    "The captions-only lesson schedules reading time before showing the next word");
            invoke(activity, "speakNextName", NO_ARGS);
            check(word.getText().toString().equals("laptop") && engine.calls.size() == calls && !repeat.isEnabled(),
                    "The visible word stays readable and speech is disabled while the selected voice is missing");
        }

        void queueLateDescription() throws Exception {
            scene(14800, visible(18, "laptop", "An open laptop with a silver lid."),
                    visible(19, "keyboard", ""), visible(21, "suitcase", ""));
            check(word.getText().toString().equals("keyboard"),
                    "The late description waits until the current caption's reading time ends");
        }

        void checkLateDescription() throws Exception {
            check(description.getText().toString().equals("An open laptop with a silver lid.")
                            && field(activity, "lastWord") == lastHeard && field(viewfinder, "box") == null,
                    "The scheduled late description appears in the recap without replacing audible history or moving the marker");
        }

        void checkLongerDescription() throws Exception {
            long now = SystemClock.elapsedRealtime();
            long initialDeadline = now + 500;
            invoke(activity, "scheduleCaptionAdvance", new Class<?>[]{long.class}, initialDeadline);
            scene(14850, visible(18, "laptop", "An open laptop with a silver lid!"),
                    visible(19, "keyboard", "A compact keyboard"), visible(21, "suitcase", ""));
            check((long) field(activity, "nextNameAfter") == initialDeadline,
                    "A near-identical update does not extend reading time even below the cap");
            long cap = now + 3500;
            set(activity, "readingStartedAt", cap - 12000);
            String longer = "An open laptop with a silver lid. " + DETAIL;
            scene(14900, visible(18, "laptop", longer), visible(19, "keyboard", "A small keyboard with white keys"),
                    visible(21, "suitcase", ""));
            check(word.getText().toString().equals("laptop") && description.getText().toString().equals(longer)
                            && (long) field(activity, "nextNameAfter") == cap && field(viewfinder, "box") == null,
                    "A substantially longer replacement earns additional reading time up to the cap");
            scene(15100, visible(18, "laptop", longer + " Its hinge joins the lid to the keyboard."),
                    visible(19, "keyboard", "A compact white keyboard with flat keys"), visible(21, "suitcase", ""));
            check((long) field(activity, "nextNameAfter") == cap,
                    "A second substantial replacement cannot extend the capped reading time");
        }

        void checkLateDescriptionScroll() {
            copy.scrollTo(0, Integer.MAX_VALUE);
            check(copy.getScrollY() > 0 && copy.getChildAt(0).getBottom() - copy.getScrollY() <= copy.getHeight(),
                    "The featured long caption remains scrollable at 250 by 220dp");
        }

        void checkDescriptionAfterHold() throws Exception {
            String shown = description.getText().toString();
            allowNextName();
            invoke(activity, "speakNextName", NO_ARGS);
            check(word.getText().toString().equals("keyboard") && description.getText().toString().equals(shown)
                            && field(activity, "readingWord") == null,
                    "The latest caption and description remain stable when its reading hold expires");
        }

        private void retryAndFinish(String expected) {
            int calls = engine.calls.size();
            String previousId = engine.latest().id();
            repeat.performClick();
            Call submitted = engine.latest();
            check(engine.calls.size() == calls + 1 && !previousId.equals(submitted.id())
                            && submitted.text().equals(expected),
                    "Repeat submits a new utterance of " + expected);
            engine.done(submitted.id());
        }

        private void restoreSavedVoiceSetup() throws Exception {
            set(activity, "voiceSetupInProgress", true);
            var saved = new Bundle();
            invoke(activity, "onSaveInstanceState", new Class<?>[]{Bundle.class}, saved);
            var parcel = Parcel.obtain();
            Bundle restored;
            try {
                parcel.writeBundle(saved);
                parcel.setDataPosition(0);
                restored = parcel.readBundle(MainActivity.class.getClassLoader()).getBundle("voiceSetup");
            } finally {
                parcel.recycle();
            }
            check(restored != null && !restored.getBoolean("camera"), "Save records the outbound setup with the stopped camera");
            set(activity, "lastVisualWord", null);
            set(activity, "lastWord", null);
            set(activity, "retryReplay", null);
            set(activity, "deferredNameRetry", null);
            invoke(activity, "setReplayError", new Class<?>[]{String.class}, "");
            invoke(activity, "restoreVoiceSetup", new Class<?>[]{Bundle.class}, restored);
            check(field(field(activity, "lastVisualWord"), "target") == null
                            && field(field(activity, "deferredNameRetry"), "target") == null,
                    "Restoration retains plain text and no live tracking target");
            invoke(activity, "updateReplayPanel", NO_ARGS);
        }

        private void returnFromMockedVoiceSetup() throws Exception {
            invoke(activity, "onStop", NO_ARGS);
            // The test calls the result handler directly and keeps the camera synthetic across onStart.
            set(activity, "cameraEnabled", false);
            recoverVoice();
            invoke(activity, "onStart", NO_ARGS);
        }

        private void recoverVoice() throws Exception {
            invoke(activity, "onVoiceSettingsReturned", NO_ARGS);
            finishVoiceInitialization();
        }

        private void finishVoiceInitialization() throws Exception {
            String language = ((Vision.Settings) field(activity, "settings")).language();
            int attempt = (int) field(activity, "speechGeneration");
            TextToSpeech initializing = (TextToSpeech) field(activity, "speech");
            if (initializing != null) initializing.shutdown();
            set(activity, "speech", engine);
            invoke(activity, "attachSpeechListener", NO_ARGS);
            // Exercise the real initialization callback using a recording engine in place of the OS service.
            engine.selectedLanguage = null;
            invoke(activity, "speechInitialized", new Class<?>[]{int.class, int.class}, attempt, TextToSpeech.SUCCESS);
            set(activity, "speechGeneration", attempt + 1);
            check(Locale.forLanguageTag(language).equals(engine.selectedLanguage),
                    "Returning from setup selects the configured lesson language");
        }

        private void changeVoiceStatus(String state) throws Exception {
            Class<?> type = field(activity, "voiceStatus").getClass();
            for (Object constant : type.getEnumConstants()) {
                if (constant.toString().equals(state)) {
                    invoke(activity, "setVoiceStatus", new Class<?>[]{type}, constant);
                    return;
                }
            }
            throw new AssertionError("Unknown voice status " + state);
        }

        private void enableFixtureCamera(String detector) throws Exception {
            set(activity, "settings", new Vision.Settings(detector, "Auto", Vision.MOTION, .5f, "en", "", "", "", false));
            set(activity, "cameraEnabled", true);
            set(activity, "latest", frame);
        }

        private void allowNextName() throws Exception {
            set(activity, "nextNameAfter", 0L);
        }

        private void scene(long timeMs, OnlineTracks.Visible... objects) throws Exception {
            invoke(activity, "onOnlineScene", new Class<?>[]{OnlineTracks.Scene.class},
                    new OnlineTracks.Scene(timeMs, 1, List.of(objects), true));
        }
    }

    private static OnlineTracks.Visible visible(long id, String label, String description) {
        return new OnlineTracks.Visible(id, detection(label, description), true);
    }

    private static Vision.Detection detection(String label, String description) {
        return new Vision.Detection(label, .9f, BOX, Map.of(), description);
    }

    private static Object field(Object owner, String name) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    private static void set(Object owner, String name, Object value) throws Exception {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(owner, value);
    }

    private static void invoke(MainActivity activity, String name, Class<?>[] types, Object... arguments) throws Exception {
        var method = MainActivity.class.getDeclaredMethod(name, types);
        method.setAccessible(true);
        method.invoke(activity, arguments);
    }

    private interface MainAction {
        void run() throws Exception;
    }

    private static void onMain(Instrumentation instrument, MainAction action) {
        var failure = new AtomicReference<Throwable>();
        instrument.runOnMainSync(() -> {
            try {
                action.run();
            } catch (Exception | AssertionError error) {
                failure.set(error);
            }
        });
        if (failure.get() != null) throw new AssertionError("Replay checks failed", failure.get());
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private record Call(String id, String text, float rate) {}

    private static final class RecordingSpeech extends TextToSpeech {
        final List<Call> calls = new ArrayList<>();
        private UtteranceProgressListener listener;
        private float rate;
        boolean rejectNext;
        int stops;
        int languageResult = LANG_AVAILABLE;
        Locale selectedLanguage;

        RecordingSpeech(MainActivity activity) {
            super(activity, null);
        }

        @Override
        public int setOnUtteranceProgressListener(UtteranceProgressListener listener) {
            this.listener = listener;
            return SUCCESS;
        }

        @Override
        public int setLanguage(Locale language) {
            selectedLanguage = language;
            return languageResult;
        }

        @Override
        public int setSpeechRate(float rate) {
            this.rate = rate;
            return SUCCESS;
        }

        @Override
        public int speak(CharSequence text, int mode, Bundle params, String id) {
            calls.add(new Call(id, text.toString(), rate));
            if (rejectNext) {
                rejectNext = false;
                return ERROR;
            }
            return SUCCESS;
        }

        @Override
        public int stop() {
            stops++;
            return SUCCESS;
        }

        Call latest() {
            return calls.get(calls.size() - 1);
        }

        void started(String id) {
            listener.onStart(id);
        }

        void done(String id) {
            listener.onDone(id);
        }

        void failed(String id) {
            listener.onError(id);
        }
    }
}
