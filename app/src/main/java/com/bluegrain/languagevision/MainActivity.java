package com.bluegrain.languagevision;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.RectF;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.ToggleButton;
import android.widget.ViewAnimator;

import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.view.PreviewView;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import java.util.stream.Collectors;

public final class MainActivity extends ComponentActivity {
    private static final int BACK = 0xff131714;
    private static final int PANEL = 0xff1d251f;
    private static final int BORDER = 0xff3d4a40;
    private static final int TEXT = 0xfff4f6ed;
    private static final int MUTED = 0xffb5c1b6;
    private static final int ACCENT = 0xffd7fa7b;
    private static final int ON_ACCENT = 0xff1a2410;
    private static final int ERROR = 0xffffbaa9;
    private static final float SLOW_REPLAY_RATE = .65f;
    private static final int COMPACT_LESSON_HEIGHT_DP = 280;
    private static final int COMPACT_CAMERA_MIN_WIDTH_DP = 72;
    private static final int COMPACT_RECAP_MIN_WIDTH_DP = 116;
    private static final int REPLAY_COPY_HEIGHT_DP = 72;
    private static final String VOICE_SETUP_STATE = "voiceSetup";
    private static final int MAX_SAVED_SPEECH_CHARS = 4096;
    private static final String TTS_SETTINGS = "com.android.settings.TTS_SETTINGS";
    private static final long SPEECH_INIT_TIMEOUT_MS = 4000;
    private static final long REPLAY_RECOVERY_MS = 4000;
    private static final long MAX_CAPTION_HOLD_MS = 12000;
    private static final int LONGER_CAPTION_CHARS = 16;
    private static final String VOICE_SETUP_LABEL = "Set up voice";
    private static final String MANUAL_VOICE_SETUP = "Find text-to-speech in Android settings";
    private static final String[] DETECTORS = {Vision.YOLO, Vision.PARALLEL, Vision.OWL, Vision.SSD, Vision.LITE, Vision.REMOTE};
    private static final String[] BACKENDS = {"Auto", "CPU", "GPU"};
    private static final String[] ACTIONS = {Vision.OFF, Vision.MOTION, Vision.REMOTE};
    private static final String[] LANGUAGES = {"es", "fr", "en"};
    private static final String[] LANGUAGE_NAMES = {"Español", "Français", "English"};

    enum SpeechSpeed {
        SLOWER("Slower", .72f),
        REGULAR("Regular", .87f),
        FASTER("Faster", 1.05f);

        final String label;
        final float rate;

        SpeechSpeed(String label, float rate) {
            this.label = label;
            this.rate = rate;
        }

        @Override public String toString() {
            return label;
        }

        long timeoutMs() {
            return timeoutMs(rate);
        }

        static long timeoutMs(float rate) {
            double scale = Math.max(1, (double) REGULAR.rate / rate);
            return (long) Math.ceil(12_000 * scale);
        }

        static SpeechSpeed saved(String name) {
            for (SpeechSpeed option : values()) {
                if (option.name().equals(name)) return option;
            }
            return REGULAR;
        }
    }

    private final ExecutorService inference = Executors.newSingleThreadExecutor();
    private final ExecutorService owlInference = Executors.newSingleThreadExecutor();
    private final OnlineRequests onlineRequests = new OnlineRequests(this::runOnUiThread, this::onlineWorkerAvailable);
    private final ExecutorService liveActions = Executors.newSingleThreadExecutor();
    private final ArrayDeque<Vision.Frame> samples = new ArrayDeque<>();
    private final ArrayDeque<FocusTracker.Position> focusHistory = new ArrayDeque<>();
    private final LiveMotion liveMotion = new LiveMotion();
    private final ObjectNarration objectNarration = new ObjectNarration();
    private final LessonHint lessonHints = new LessonHint();
    private final Runnable advanceNames = this::speakNextName;
    private final Runnable speechTimeout = this::speechTimedOut;
    private final Runnable resumeAfterVoiceRecovery = this::speakNextName;
    private final Runnable speechInitTimeout = () -> completeSpeechSetup(VoiceStatus.ENGINE_UNAVAILABLE);
    private final Runnable focusTimeout = this::rejectUntrackedName;
    private final Runnable hideFinishedFocus = this::hideFinishedFocus;
    private final Runnable showLessonHint = this::renderLessonHint;
    private Vision vision;
    private Vision owlVision;
    private CameraFeed camera;
    private TextToSpeech speech;
    private VoiceStatus voiceStatus = VoiceStatus.CHECKING;
    private int speechGeneration;
    private boolean voiceSettingsUnavailable, voiceSetupInProgress;
    private String utteranceId;
    private int utteranceNumber;
    private ReplayRequest activeReplay, pendingReplay, retryReplay;
    private SpokenWord pendingWord, lastWord, lastVisualWord, readingWord, deferredNameRetry;
    private boolean nameStarted, lastFeatureWasDescription;
    private long readingStartedAt, replayRecoveryUntil;
    private int longestReadingDescription;
    private int focusId;
    private boolean waitingForFocus;
    private long focusRequestedAt;
    private ObjectNarration.Target narratedTarget;
    private ObjectNarration.Target captionOnlyTarget;
    private long nextNameAfter;
    private SharedPreferences preferences;
    private Vision.Settings settings;
    private SpeechSpeed speechSpeed;

    private Viewfinder viewfinder;
    private TextView status, spokenName, actionText;
    private ViewAnimator onlineStatus;
    private TextView onlineCue;
    private boolean compactLesson;
    private TextView lessonHint;
    private PreviewView preview;
    private FrameLayout viewport;
    private Button startStop, setUpVoice;
    private ScrollView replayCopy;
    private TextView replayWord, replayDescription, replayError;
    private Button repeat, repeatSlowly;

    private Vision.Frame latest;
    private Vision.Frame detectionFrame;
    private List<Vision.Detection> objects = List.of();
    private Vision.Action selectedAction;
    private int selected = -1;
    private long retryScanAfter;
    private long nextLiveDetection;
    private long nextLiveAction;
    private long liveActionFrame;
    private long liveTargetSince;
    private boolean liveActionPending;
    private int targetVersion;
    private boolean processing, cameraEnabled, paused, configuring;
    private volatile int generation;
    private OnlineTracks.Scene onlineScene;
    private OnlineStatus onlineConnection = OnlineStatus.CHECKING;
    private boolean preferFirstLocalName;
    private long firstCameraFrame = -1;
    private volatile SpeechTiming speechTiming;

    private enum OnlineStatus {
        OFF(R.string.online_vision_off),
        ENDPOINT_REQUIRED(R.string.online_vision_endpoint_required, R.string.online_vision_set_url),
        ENABLED(R.string.online_vision_enabled),
        CHECKING(R.string.online_vision_checking),
        AVAILABLE(R.string.online_vision_available),
        UNAVAILABLE(R.string.online_vision_unavailable, R.string.online_vision_offline);

        final int text;
        final int compactCue;

        OnlineStatus(int text) {
            this(text, 0);
        }

        OnlineStatus(int text, int compactCue) {
            this.text = text;
            this.compactCue = compactCue;
        }
    }

    private record SpeechTiming(String id, String detector, long firstFrame) {}
    private record SpokenWord(ObjectNarration.Target target, String text, String detail, String action) {
        SpokenWord withDescription(ObjectNarration.Target source, String visibleDetail, String visibleAction,
                                   boolean trackedOnline) {
            if (target == null) return this;
            String newDetail = target == source ? visibleDetail
                    : trackedOnline && target.index >= 0 ? target.object.caption() : "";
            String newAction = target == source ? visibleAction : "";
            String currentDetail = newDetail.isBlank() ? detail : newDetail;
            String currentAction = newAction.isBlank() ? action : newAction;
            if (detail.equals(currentDetail) && action.equals(currentAction)) return this;
            return new SpokenWord(target, text, currentDetail, currentAction);
        }

        String description() {
            return joinDescription(detail, action);
        }

        static Bundle save(SpokenWord word) {
            if (word == null) return null;
            var state = new Bundle();
            state.putString("word", savedText(word.text()));
            state.putString("detail", savedText(word.detail()));
            state.putString("action", savedText(word.action()));
            return state;
        }

        static SpokenWord restore(Bundle state) {
            if (state == null) return null;
            return new SpokenWord(null, state.getString("word", ""),
                    state.getString("detail", ""), state.getString("action", ""));
        }

        private static String savedText(String text) {
            if (text.length() <= MAX_SAVED_SPEECH_CHARS) return text;
            int end = MAX_SAVED_SPEECH_CHARS;
            if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            return text.substring(0, end);
        }
    }

    private record ReplayRequest(SpokenWord word, float rate) {
        boolean isFor(SpokenWord other) {
            return word.target() == other.target() && word.text().equals(other.text());
        }

        ReplayRequest withDescription(ObjectNarration.Target target, String detail, String action, boolean trackedOnline) {
            SpokenWord updated = word.withDescription(target, detail, action, trackedOnline);
            return updated == word ? this : new ReplayRequest(updated, rate);
        }
    }

    private enum VoiceStatus {
        CHECKING, READY, ENGINE_UNAVAILABLE, MISSING_VOICE, PLAYBACK_FAILED
    }

    private enum SpeechOutcome {
        PLAYED, PLAYBACK_FAILED, QUEUE_REJECTED
    }

    private static final class ParallelScan {
        Vision.Run fast;
        Vision.Run wide;
    }

    private final androidx.activity.result.ActivityResultLauncher<String> permission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) startCamera();
                else showStatus("Allow camera access in Android settings to start.");
            });
    private final androidx.activity.result.ActivityResultLauncher<Intent> voiceSetup = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), ignored -> onVoiceSettingsReturned());

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setDecorFitsSystemWindows(false);
        preferences = getSharedPreferences("models", MODE_PRIVATE);
        settings = readSettings(preferences);
        speechSpeed = SpeechSpeed.saved(preferences.getString("speechSpeed", ""));
        camera = new CameraFeed(this, this::onCameraFrame, this::onTrackedFocus, this::onOnlineScene, message -> {
            stopCamera();
            showStatus(message);
        });
        configureTracking();
        vision = new Vision(this);
        owlVision = new Vision(this);
        createLayout();
        showStatus("");
        restoreVoiceSetup(state == null ? null : state.getBundle(VOICE_SETUP_STATE));
        updateControls();
        renderOnlineStatus();
        initializeSpeech();
    }

    private void initializeSpeech() {
        viewport.removeCallbacks(speechInitTimeout);
        int attempt = ++speechGeneration;
        if (speech != null) speech.shutdown();
        speech = null;
        setVoiceStatus(VoiceStatus.CHECKING);
        viewport.postDelayed(speechInitTimeout, SPEECH_INIT_TIMEOUT_MS);
        try {
            speech = new TextToSpeech(this, code -> viewport.post(() -> speechInitialized(attempt, code)));
        } catch (RuntimeException failure) {
            viewport.removeCallbacks(speechInitTimeout);
            android.util.Log.w("LessonSpeech", "Speech engine setup failed", failure);
            completeSpeechSetup(VoiceStatus.ENGINE_UNAVAILABLE);
            return;
        }
        attachSpeechListener();
    }

    private void onVoiceSettingsReturned() {
        voiceSetupInProgress = false;
        voiceSettingsUnavailable = false;
        initializeSpeech();
    }

    private void recheckManualVoiceSetup() {
        if (voiceSettingsUnavailable && voiceStatus != VoiceStatus.CHECKING) initializeSpeech();
    }

    private void speechInitialized(int attempt, int code) {
        if (isDestroyed() || attempt != speechGeneration) return;
        viewport.removeCallbacks(speechInitTimeout);
        if (code == TextToSpeech.SUCCESS) selectSpeechLanguage();
        else completeSpeechSetup(VoiceStatus.ENGINE_UNAVAILABLE);
    }

    private void attachSpeechListener() {
        speech.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            @Override public void onStart(String id) {
                var timing = speechTiming;
                if (timing != null && timing.id().equals(id)) {
                    android.util.Log.d("LessonSpeech", timing.detector() + " camera to first audio "
                            + (SystemClock.elapsedRealtime() - timing.firstFrame()) + " ms");
                }
                runOnUiThread(() -> speechStarted(id));
            }

            @Override
            public void onDone(String id) {
                android.util.Log.d("LessonSpeech", "Playback finished " + id);
                runOnUiThread(() -> speechFinished(id, SpeechOutcome.PLAYED));
            }

            @Override
            public void onError(String id) {
                runOnUiThread(() -> speechFinished(id, SpeechOutcome.PLAYBACK_FAILED));
            }
        });
    }

    private void changeSpeechLanguage() {
        if (voiceStatus == VoiceStatus.READY && speech != null) selectSpeechLanguage();
        else initializeSpeech();
    }

    private void selectSpeechLanguage() {
        int result = speech.setLanguage(Locale.forLanguageTag(settings.language()));
        completeSpeechSetup(result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED
                ? VoiceStatus.MISSING_VOICE : VoiceStatus.READY);
    }

    private void completeSpeechSetup(VoiceStatus state) {
        if (state == VoiceStatus.READY) {
            voiceSettingsUnavailable = false;
            if (retryReplay != null || lastVisualWord != null) holdReplayRecovery();
        }
        setVoiceStatus(state);
        speakNextName();
    }

    private void setVoiceStatus(VoiceStatus state) {
        voiceStatus = state;
        renderVoiceNotice();
        updateReplayError();
        updateReplayPanel();
        renderWords();
    }

    private void renderVoiceNotice() {
        boolean unavailable = voiceStatus != VoiceStatus.CHECKING && voiceStatus != VoiceStatus.READY;
        setUpVoice.setVisibility(unavailable ? View.VISIBLE : View.GONE);
        setUpVoice.setContentDescription(voiceSettingsUnavailable
                ? VOICE_SETUP_LABEL + ". " + MANUAL_VOICE_SETUP : VOICE_SETUP_LABEL);
        setUpVoice.setTooltipText(voiceSettingsUnavailable ? MANUAL_VOICE_SETUP : null);
        renderLessonHint();
    }

    private String voiceNotice() {
        if (voiceSettingsUnavailable) return MANUAL_VOICE_SETUP;
        if (cameraEnabled) return "Captions only";
        return voiceStatus == VoiceStatus.MISSING_VOICE ? "Voice unavailable for this language" : "Voice unavailable";
    }

    private void openVoiceSetup() {
        if (launchVoiceSetup(new Intent(TTS_SETTINGS).setPackage("com.android.settings"))) return;
        if (voiceStatus == VoiceStatus.MISSING_VOICE && speech != null) {
            String engine = speech.getDefaultEngine();
            if (engine != null && launchVoiceSetup(new Intent(TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                    .setPackage(engine))) return;
        }
        if (!launchVoiceSetup(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))) {
            voiceSettingsUnavailable = true;
            renderVoiceNotice();
            android.widget.Toast.makeText(this, MANUAL_VOICE_SETUP, android.widget.Toast.LENGTH_LONG).show();
        }
    }

    private boolean launchVoiceSetup(Intent intent) {
        voiceSetupInProgress = true;
        try {
            voiceSetup.launch(intent);
            return true;
        } catch (ActivityNotFoundException | SecurityException ignored) {
            voiceSetupInProgress = false;
            return false;
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (!voiceSetupInProgress) return;

        var state = new Bundle();
        state.putBoolean("camera", cameraEnabled);
        state.putBundle("caption", SpokenWord.save(lastVisualWord));
        state.putBundle("heard", SpokenWord.save(lastWord));
        state.putBundle("deferred", SpokenWord.save(deferredNameRetry));
        if (retryReplay != null) {
            state.putBundle("retry", SpokenWord.save(retryReplay.word()));
            state.putFloat("retryRate", retryReplay.rate());
            state.putString("retryMessage", replayError.getText().toString());
        }
        outState.putBundle(VOICE_SETUP_STATE, state);
    }

    private void restoreVoiceSetup(Bundle state) {
        if (state == null) return;
        voiceSetupInProgress = true;
        lastVisualWord = SpokenWord.restore(state.getBundle("caption"));
        lastWord = SpokenWord.restore(state.getBundle("heard"));
        deferredNameRetry = SpokenWord.restore(state.getBundle("deferred"));
        var retry = SpokenWord.restore(state.getBundle("retry"));
        if (retry != null) {
            retryReplay = new ReplayRequest(retry, state.getFloat("retryRate", speechSpeed.rate));
            setReplayError(state.getString("retryMessage", ""));
        }
        if (state.getBoolean("camera") && cameraAllowedBySettings()
                && checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            cameraEnabled = true;
            camera.setScene(generation, onlineMode());
            showStatus("Starting camera…");
        }
    }

    private record DetectionEndpoints(String standalone, String online, String unassigned) {}

    private static DetectionEndpoints readDetectionEndpoints(SharedPreferences preferences) {
        String detector = preferences.getString("detector", Vision.YOLO);
        String legacyEndpoint = preferences.getString("detectionUrl", "");
        DetectionEndpoints legacy = switch (detector) {
            case Vision.REMOTE -> new DetectionEndpoints(legacyEndpoint, "", "");
            case Vision.ONLINE -> new DetectionEndpoints("", legacyEndpoint, "");
            default -> new DetectionEndpoints("", "", legacyEndpoint);
        };
        return new DetectionEndpoints(preferences.getString("standaloneDetectionUrl", legacy.standalone()),
                preferences.getString("onlineDetectionUrl", legacy.online()),
                preferences.getString("unassignedDetectionUrl", legacy.unassigned()));
    }

    static Vision.Settings readSettings(SharedPreferences preferences) {
        String detector = preferences.getString("detector", Vision.YOLO);
        float minimumScore = ConfigureDraft.defaultScore(detector);
        var endpoints = readDetectionEndpoints(preferences);
        return new Vision.Settings(detector,
                preferences.getString("backend", "Auto"), preferences.getString("action", Vision.OFF),
                preferences.getFloat("threshold", minimumScore), preferences.getString("language", "es"),
                endpoints.standalone(), endpoints.online(), preferences.getString("actionUrl", ""),
                preferences.getString("remoteModel", ""), preferences.getBoolean("liveHttp", false),
                preferences.getString("onlineConsentEndpoint", ""));
    }

    static String unassignedDetectionUrl(SharedPreferences preferences) {
        return readDetectionEndpoints(preferences).unassigned();
    }

    static void writeSettings(SharedPreferences preferences, Vision.Settings newSettings, SpeechSpeed speed,
                              String detectorWithoutOnline, boolean followsDefaultScore) {
        preferences.edit().putString("detector", newSettings.detector()).putString("backend", newSettings.backend())
                .putString("action", newSettings.action()).putFloat("threshold", newSettings.threshold())
                .putString("language", newSettings.language())
                .putString("standaloneDetectionUrl", newSettings.detectionUrl())
                .putString("onlineDetectionUrl", newSettings.onlineDetectionUrl())
                .putString("unassignedDetectionUrl", unassignedDetectionUrl(preferences)).remove("detectionUrl")
                .putString("actionUrl", newSettings.actionUrl()).putString("remoteModel", newSettings.remoteModel())
                .putBoolean("liveHttp", newSettings.liveHttp()).putString("speechSpeed", speed.name())
                .putString("onlineConsentEndpoint", newSettings.onlineConsentEndpoint())
                .putString("detectorWithoutOnline", detectorWithoutOnline)
                .putBoolean("followsDefaultScore", followsDefaultScore).apply();
    }

    private void persist(Vision.Settings newSettings, SpeechSpeed speed, String detectorWithoutOnline,
                         boolean followsDefaultScore) {
        onlineRequests.reset();
        writeSettings(preferences, newSettings, speed, detectorWithoutOnline, followsDefaultScore);
        if (usesOwl(settings.detector()) && !usesOwl(newSettings.detector())) {
            owlInference.execute(owlVision::close);
        }
        settings = newSettings;
        speechSpeed = speed;
        configureTracking();
    }

    private static boolean usesOwl(String detector) {
        return Vision.OWL.equals(detector) || Vision.PARALLEL.equals(detector);
    }

    private boolean liveHttpAction() {
        return Vision.REMOTE.equals(settings.action()) && settings.liveHttp();
    }

    private void configureTracking() {
        boolean slow = usesOwl(settings.detector());
        camera.setSlowDetector(slow);
        camera.setScanFramesOnly((slow || Vision.YOLO.equals(settings.detector()) || onlineMode())
                && !liveHttpAction());
        objectNarration.setSlowDetector(slow);
        objectNarration.setParallel(Vision.PARALLEL.equals(settings.detector()));
    }

    private boolean onlineMode() {
        return Vision.ONLINE.equals(settings.detector());
    }

    private void createLayout() {
        FrameLayout hintStrip = new FrameLayout(this);
        FrameLayout onlineFooter = new FrameLayout(this);
        FrameLayout onlineInRecap = new FrameLayout(this);
        LinearLayout controls = row();
        LinearLayout root = lessonRoot(hintStrip, onlineFooter, onlineInRecap, controls);
        root.setBackgroundColor(BACK);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            var bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });

        viewport = new FrameLayout(this);
        viewport.setBackgroundColor(0xff0c100e);

        preview = new PreviewView(this);
        preview.setImplementationMode(PreviewView.ImplementationMode.COMPATIBLE);
        preview.setScaleType(PreviewView.ScaleType.FILL_CENTER);
        viewport.addView(preview, new FrameLayout.LayoutParams(-1, -1));
        camera.attach(preview);
        viewfinder = new Viewfinder(this);
        viewport.addView(viewfinder, new FrameLayout.LayoutParams(-1, -1));
        status = label("", 16, TEXT, false);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(16), dp(10), dp(16), dp(10));
        status.setBackground(fill(0xf21d251f, 12, 0));
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var statusParams = new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER);
        statusParams.setMargins(dp(20), 0, dp(20), 0);
        viewport.addView(status, statusParams);

        LinearLayout captions = column();
        var captionParams = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        captionParams.setMargins(dp(12), 0, dp(12), dp(14));
        viewport.addView(captions, captionParams);
        spokenName = caption(captions, 27, true);
        actionText = caption(captions, 15, false);

        onlineCue = label("", 12, TEXT, false);
        onlineCue.setPadding(dp(6), dp(4), dp(6), dp(4));
        onlineCue.setBackground(fill(0xf21d251f, 8, 0));
        onlineCue.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        var cueParams = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        cueParams.setMargins(dp(4), dp(4), dp(4), 0);
        viewport.addView(onlineCue, cueParams);
        root.addView(lessonLayout(createReplayPanel(onlineInRecap), captions), new LinearLayout.LayoutParams(-1, 0, 1));

        hintStrip.setPadding(dp(16), 0, dp(16), 0);
        // Measure the real strings so a hint can wrap without shifting the preview.
        for (LessonHint.Message message : LessonHint.Message.values()) {
            if (message.text == 0) continue;
            TextView reserve = label(getString(message.text), 14, MUTED, false);
            reserve.setVisibility(View.INVISIBLE);
            reserve.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            hintStrip.addView(reserve, new FrameLayout.LayoutParams(-1, -2));
        }
        lessonHint = label("", 14, MUTED, false);
        lessonHint.setGravity(Gravity.CENTER);
        lessonHint.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        hintStrip.addView(lessonHint, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        root.addView(hintStrip, spaced(10));

        onlineStatus = new ViewAnimator(this);
        onlineStatus.setPadding(dp(12), dp(8), dp(12), 0);
        // Reserve space for every message so status changes leave the camera preview in place.
        onlineStatus.setMeasureAllChildren(true);
        onlineStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        for (OnlineStatus message : OnlineStatus.values()) {
            onlineStatus.addView(label(getString(message.text), 13, MUTED, false), new FrameLayout.LayoutParams(-1, -2));
        }
        onlineFooter.addView(onlineStatus, new FrameLayout.LayoutParams(-1, -2));
        root.addView(onlineFooter, spaced(0));

        controls.setPadding(dp(12), dp(12), dp(12), dp(12));
        Button configure = button("Configure", false, this::configure);
        startStop = button("Start", true, this::toggleCamera);
        addEqual(controls, configure, startStop);
        setUpVoice = button(VOICE_SETUP_LABEL, false, this::openVoiceSetup);
        setUpVoice.setVisibility(View.GONE);
        var voiceButtonLayout = weight();
        voiceButtonLayout.rightMargin = dp(8);
        controls.addView(setUpVoice, 1, voiceButtonLayout);
        root.addView(controls, spaced(0));
        setContentView(root);
    }

    private LinearLayout lessonRoot(FrameLayout hintStrip, FrameLayout onlineFooter,
                                    FrameLayout onlineInRecap, LinearLayout controls) {
        var root = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = Math.max(0, MeasureSpec.getSize(widthSpec) - getPaddingLeft() - getPaddingRight());
                int height = MeasureSpec.getSize(heightSpec) - getPaddingTop() - getPaddingBottom();
                int rowWidth = MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY);
                int rowHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                int regularPadding = dp(12);
                boolean showVoiceSetup = setUpVoice.getVisibility() == View.VISIBLE;
                boolean narrow = width < dp(showVoiceSetup ? 280 : 240);
                setTextIfChanged(setUpVoice, narrow ? "Voice" : VOICE_SETUP_LABEL);
                int horizontalPadding = narrow ? dp(8) : regularPadding;
                if (controls.getPaddingLeft() != horizontalPadding) {
                    int buttonPadding = narrow ? dp(4) : dp(10);
                    for (int index = 0; index < controls.getChildCount(); index++) {
                        View button = controls.getChildAt(index);
                        button.setPadding(buttonPadding, button.getPaddingTop(), buttonPadding, button.getPaddingBottom());
                    }
                    controls.setPadding(horizontalPadding, controls.getPaddingTop(), horizontalPadding, controls.getPaddingBottom());
                }
                hintStrip.measure(rowWidth, rowHeight);
                controls.measure(rowWidth, rowHeight);
                onlineStatus.measure(rowWidth, rowHeight);
                int regularControlsHeight = controls.getMeasuredHeight() - controls.getPaddingTop()
                        - controls.getPaddingBottom() + 2 * regularPadding;
                int regularHintMargin = dp(10);
                int footerHeight = hintStrip.getMeasuredHeight() + regularControlsHeight
                        + onlineStatus.getMeasuredHeight() + regularHintMargin;
                // Keep Online status in the scrollable recap when a separate row would crowd the lesson.
                boolean compact = MeasureSpec.getMode(heightSpec) != MeasureSpec.UNSPECIFIED
                        && height - footerHeight < dp(COMPACT_LESSON_HEIGHT_DP)
                        && width >= dp(COMPACT_CAMERA_MIN_WIDTH_DP) + dp(COMPACT_RECAP_MIN_WIDTH_DP);
                LayoutParams hintLayout = (LayoutParams) hintStrip.getLayoutParams();
                hintLayout.topMargin = compact && narrow ? dp(4) : regularHintMargin;
                int compactControlPadding = narrow ? 0 : dp(4);
                int verticalPadding = compact ? compactControlPadding : regularPadding;
                if (controls.getPaddingTop() != verticalPadding) {
                    controls.setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding);
                }
                FrameLayout destination = compact ? onlineInRecap : onlineFooter;
                if (onlineStatus.getParent() != destination) {
                    var params = onlineStatus.getLayoutParams();
                    ((FrameLayout) onlineStatus.getParent()).removeView(onlineStatus);
                    destination.addView(onlineStatus, params);
                    compactLesson = compact;
                    renderOnlineStatus();
                }
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        return root;
    }

    private LinearLayout lessonLayout(LinearLayout recap, LinearLayout captions) {
        var lesson = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                boolean compact = compactLesson;
                int orientation = compact ? HORIZONTAL : VERTICAL;
                if (getOrientation() != orientation) {
                    setOrientation(orientation);
                    viewport.setLayoutParams(compact ? new LayoutParams(0, -1, 1) : new LayoutParams(-1, 0, 1));
                    recap.setLayoutParams(compact ? sized(-2, -1) : recapParams());
                    replayCopy.setLayoutParams(compact ? new LayoutParams(-1, 0, 1) : sized(-1, REPLAY_COPY_HEIGHT_DP));
                    int horizontalPadding = dp(compact ? 6 : 12);
                    int verticalPadding = dp(compact ? 2 : 8);
                    recap.setPadding(horizontalPadding, verticalPadding, horizontalPadding, verticalPadding);
                    int buttonPadding = dp(compact ? 3 : 10);
                    repeat.setPadding(buttonPadding, dp(5), buttonPadding, dp(5));
                    repeatSlowly.setPadding(buttonPadding, dp(5), buttonPadding, dp(5));
                    repeatSlowly.setText(compact ? R.string.replay_slow_compact : R.string.replay_slow);
                    View replayControls = (View) repeat.getParent();
                    ((LayoutParams) replayControls.getLayoutParams()).topMargin = dp(compact ? 2 : 4);
                }
                int cameraWidth = width;
                if (compact) {
                    int preferredRecap = Math.min(dp(300), Math.max(dp(144), width * 2 / 5));
                    int availableRecap = Math.max(dp(COMPACT_RECAP_MIN_WIDTH_DP), width - dp(90));
                    int recapWidth = Math.min(preferredRecap, availableRecap);
                    recap.getLayoutParams().width = recapWidth;
                    cameraWidth -= recapWidth;
                }
                layoutCaptionSpacing(captions, cameraWidth < dp(116));
                super.onMeasure(widthSpec, heightSpec);
            }
        };
        lesson.setOrientation(LinearLayout.VERTICAL);
        lesson.addView(viewport, new LinearLayout.LayoutParams(-1, 0, 1));
        lesson.addView(recap, recapParams());
        return lesson;
    }

    private void layoutCaptionSpacing(LinearLayout captions, boolean narrow) {
        var params = (FrameLayout.LayoutParams) captions.getLayoutParams();
        int sideMargin = dp(narrow ? 6 : 12);
        if (params.leftMargin == sideMargin) return;
        params.setMargins(sideMargin, 0, sideMargin, dp(narrow ? 8 : 14));
        captions.setLayoutParams(params);
        int sidePadding = dp(narrow ? 7 : 14);
        int verticalPadding = dp(narrow ? 5 : 7);
        spokenName.setPadding(sidePadding, verticalPadding, sidePadding, verticalPadding);
        actionText.setPadding(sidePadding, verticalPadding, sidePadding, verticalPadding);
    }

    private LinearLayout.LayoutParams recapParams() {
        var params = sized(-1, -2);
        params.setMargins(dp(12), dp(8), dp(12), 0);
        return params;
    }

    private LinearLayout createReplayPanel(FrameLayout onlineInRecap) {
        LinearLayout panel = column();
        panel.setBackground(fill(PANEL, 12, 0));
        panel.setPadding(dp(12), dp(8), dp(12), dp(8));

        replayCopy = new ScrollView(this);
        panel.addView(replayCopy, sized(-1, REPLAY_COPY_HEIGHT_DP));
        LinearLayout words = column();
        replayCopy.addView(words, new ScrollView.LayoutParams(-1, -2));
        replayError = label("", 14, ERROR, false);
        replayError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        words.addView(replayError, spaced(0));
        setCaption(replayError, "");

        replayWord = label("", 24, TEXT, true);
        words.addView(replayWord, spaced(0));
        replayDescription = label("", 14, MUTED, false);
        words.addView(replayDescription, spaced(4));
        words.addView(onlineInRecap, spaced(0));

        LinearLayout controls = row();
        repeat = button("Repeat", false, () -> repeatWord(retryReplay == null ? speechSpeed.rate : retryReplay.rate()));
        repeat.setContentDescription("Repeat last word");
        repeatSlowly = button(getString(R.string.replay_slow), false, () -> repeatWord(SLOW_REPLAY_RATE));
        repeatSlowly.setContentDescription("Repeat last word slowly");
        addEqual(controls, repeat, repeatSlowly);
        panel.addView(controls, spaced(4));
        updateReplayPanel();
        return panel;
    }

    private SpokenWord displayedWord() {
        if (activeReplay != null) return activeReplay.word();
        if (retryReplay != null && voiceStatus == VoiceStatus.READY) return retryReplay.word();
        if (readingWord != null) return readingWord;
        return lastVisualWord != null ? lastVisualWord : lastWord;
    }

    private void updateReplayPanel() {
        if (replayWord == null) return;
        SpokenWord word = displayedWord();
        setTextIfChanged(replayWord, word == null ? "The last word will appear here" : word.text());
        setCaption(replayDescription, word == null ? "" : word.description());
        boolean enabled = canRepeatWord(word);
        repeat.setEnabled(enabled);
        repeatSlowly.setEnabled(enabled);
    }

    private boolean canRepeatWord(SpokenWord word) {
        return word != null && voiceStatus == VoiceStatus.READY
                && !paused && !configuring && !waitingForFocus
                && activeReplay == null && pendingReplay == null && !isDestroyed();
    }

    private boolean speechSlotAvailable() {
        return !waitingForFocus && utteranceId == null;
    }

    private void repeatWord(float rate) {
        SpokenWord word = displayedWord();
        if (!canRepeatWord(word)) return;
        ReplayRequest request = new ReplayRequest(word, rate);
        if (speechSlotAvailable()) {
            startReplay(request);
        } else {
            pendingReplay = request;
            updateReplayPanel();
        }
    }

    private void setReplayError(String message) {
        setTextIfChanged(replayError, message);
        updateReplayError();
    }

    private void updateReplayError() {
        boolean visible = voiceStatus == VoiceStatus.READY && TextUtils.getTrimmedLength(replayError.getText()) > 0;
        if (visible && replayError.getVisibility() != View.VISIBLE) replayCopy.scrollTo(0, 0);
        replayError.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private TextView caption(LinearLayout parent, int size, boolean strong) {
        TextView view = label("", size, TEXT, strong);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(14), dp(7), dp(14), dp(7));
        view.setBackground(fill(0xf21d251f, 12, 0));
        var params = sized(-2, -2);
        params.gravity = Gravity.CENTER_HORIZONTAL;
        params.topMargin = dp(4);
        parent.addView(view, params);
        view.setVisibility(View.GONE);
        return view;
    }

    @Override
    public void onConfigurationChanged(Configuration changed) {
        super.onConfigurationChanged(changed);
        if (cameraEnabled && !paused) camera.rebindAfterLayout();
        clearScene();
    }

    private void toggleCamera() {
        if (cameraEnabled) stopCamera();
        else if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) startCamera();
        else permission.launch(Manifest.permission.CAMERA);
    }

    private boolean cameraAllowedBySettings() {
        return !Vision.REMOTE.equals(settings.detector()) || settings.liveHttp();
    }

    private void startCamera() {
        if (!cameraAllowedBySettings()) {
            showStatus("Allow live frames in Configure to use the HTTP object detector.");
            return;
        }
        cameraEnabled = true;
        if (activeReplay == null) stopSpeech();
        resetScene();
        showStatus("Starting camera…");
        updateControls();
        if (!paused) camera.start();
    }

    private void stopCamera() {
        cameraEnabled = false;
        camera.stop();
        clearScene();
        showStatus("");
        updateControls();
    }

    private void clearScene() {
        stopSpeech();
        resetScene();
    }

    private void resetScene() {
        onlineRequests.reset();
        generation++;
        retryScanAfter = 0;
        nextLiveDetection = 0;
        onlineScene = null;
        onlineConnection = onlineRequests.waitingForWorker() ? OnlineStatus.UNAVAILABLE : OnlineStatus.CHECKING;
        preferFirstLocalName = false;
        firstCameraFrame = -1;
        speechTiming = null;
        camera.setScene(generation, onlineMode());
        scheduleDetectionBitmap();
        samples.clear();
        latest = null;
        detectionFrame = null;
        objectNarration.retainNamed();
        resetLiveTarget();
        setObjects(List.of(), -1, null);
        renderOnlineStatus();
    }

    private void updateControls() {
        preview.setVisibility(cameraEnabled ? View.VISIBLE : View.INVISIBLE);
        startStop.setText(cameraEnabled ? "Stop" : "Start");
        renderVoiceNotice();
    }

    private void showStatus(String message) {
        setTextIfChanged(status, message);
        status.setVisibility(message.isBlank() ? View.GONE : View.VISIBLE);
        updateLessonHint();
    }

    private void updateLessonHint() {
        if (lessonHints.request(lessonHintForScene(), SystemClock.uptimeMillis())) renderLessonHint();
    }

    private LessonHint.Message lessonHintForScene() {
        if (paused || configuring || status.getVisibility() == View.VISIBLE) return LessonHint.Message.NONE;
        if (!cameraEnabled) return LessonHint.Message.IDLE;
        if (utteranceId != null || captionOnlyTarget != null
                || narratedTarget != null && !waitingForFocus) return LessonHint.Message.NONE;
        var verifying = waitingForFocus ? narratedTarget : null;
        return switch (objectNarration.sceneState(settings.language(), verifying)) {
            case SEARCHING -> LessonHint.Message.SEARCHING;
            case CHECKING -> LessonHint.Message.CHECKING;
            case NAMED -> LessonHint.Message.NAMED;
        };
    }

    private void renderLessonHint() {
        lessonHint.removeCallbacks(showLessonHint);
        long now = SystemClock.uptimeMillis();
        int text = lessonHints.visibleAt(now).text;
        String message = text == 0 ? "" : getString(text);
        if (setUpVoice.getVisibility() == View.VISIBLE && text == 0) {
            message = voiceNotice();
        }
        setTextIfChanged(lessonHint, message);
        long next = lessonHints.nextUpdateAt();
        if (next != Long.MAX_VALUE) lessonHint.postDelayed(showLessonHint, next - now);
    }

    private void renderOnlineStatus() {
        boolean online = onlineMode();
        onlineStatus.setVisibility(online ? View.VISIBLE : View.INVISIBLE);
        if (!online) {
            onlineCue.setVisibility(View.INVISIBLE);
            return;
        }

        OnlineStatus message = onlineConnection;
        if (HttpModel.onlineEndpoint(settings).isBlank()) {
            message = OnlineStatus.ENDPOINT_REQUIRED;
        } else if (!HttpModel.canUploadOnline(settings)) {
            message = OnlineStatus.OFF;
        } else if (!cameraEnabled || paused) {
            message = OnlineStatus.ENABLED;
        } else if (latest != null && !camera.hasTracking()) {
            message = OnlineStatus.UNAVAILABLE;
        }
        if (onlineStatus.getDisplayedChild() != message.ordinal()) {
            onlineStatus.setDisplayedChild(message.ordinal());
        }
        boolean showCue = compactLesson && message.compactCue != 0;
        if (showCue) {
            setTextIfChanged(onlineCue, getString(message.compactCue));
            String description = getString(message.text);
            if (!TextUtils.equals(description, onlineCue.getContentDescription())) {
                onlineCue.setContentDescription(description);
            }
        }
        onlineCue.setVisibility(showCue ? View.VISIBLE : View.INVISIBLE);
    }

    private void onCameraFrame(Vision.Frame frame) {
        if (!cameraEnabled || paused) return;
        boolean firstFrame = latest == null;
        latest = frame;
        if (firstFrame) {
            showStatus("");
            preferFirstLocalName = onlineMode();
            firstCameraFrame = frame.timeMs();
            renderOnlineStatus();
        }
        Vision.Frame last = samples.peekLast();
        if (last == null || frame.timeMs() - last.timeMs() >= 240) {
            samples.addLast(frame);
            while (samples.size() > 13 || frame.timeMs() - samples.peekFirst().timeMs() > 3100) {
                samples.removeFirst();
            }
        }
        if (onlineMode()) {
            if (HttpModel.canUploadOnline(settings) && camera.hasTracking()) startOnlinePass(frame);
            if (onlineScene != null && onlineScene.timeMs() == frame.timeMs() && narratedTarget != null
                    && narratedTarget.index >= 0 && liveHttpAction()) {
                enqueueLiveAction(frame, narratedTarget.object);
            }
        }
        if (processing || frame.timeMs() < Math.max(retryScanAfter, nextLiveDetection)) {
            scheduleDetectionBitmap();
            return;
        }
        Vision.Settings configuration = settings;
        if (Vision.REMOTE.equals(configuration.detector())) nextLiveDetection = frame.timeMs() + 600;
        int epoch = generation;
        processing = true;
        scheduleDetectionBitmap();
        if (Vision.PARALLEL.equals(configuration.detector())) {
            var scan = new ParallelScan();
            startParallelPass(frame, configuration, epoch, scan, false);
            startParallelPass(frame, configuration, epoch, scan, true);
            return;
        }
        boolean wide = Vision.OWL.equals(configuration.detector());
        var worker = wide ? owlInference : inference;
        var models = wide ? owlVision : vision;
        worker.execute(() -> {
            String model = Vision.ONLINE.equals(configuration.detector()) ? Vision.YOLO : configuration.detector();
            Vision.Run run = models.run(configuration, model, List.of(frame), null, false);
            runOnUiThread(() -> {
                processing = false;
                if (isDestroyed()) return;
                if (epoch != generation || paused) {
                    scheduleDetectionBitmap();
                    return;
                }
                if (run.scan() != null) {
                    showStatus("");
                    if (!onlineMode() || !camera.hasTracking()) {
                        showLiveDetections(frame, run.scan().objects());
                    }
                }
                if (onlineMode() && camera.hasTracking()) {
                    camera.trackDetections(epoch, frame.timeMs(),
                            run.scan() == null ? List.of() : run.scan().objects(), true);
                }
                if (!run.error().isBlank()) {
                    retryScanAfter = "GPU".equals(configuration.backend()) && !Vision.REMOTE.equals(configuration.detector())
                            ? Long.MAX_VALUE : SystemClock.elapsedRealtime() + 1600;
                    showStatus(run.error() + " Check Configure.");
                }
                scheduleDetectionBitmap();
            });
        });
    }

    private void scheduleDetectionBitmap() {
        long local = processing ? Long.MAX_VALUE : Math.max(retryScanAfter, nextLiveDetection);
        long online = HttpModel.canUploadOnline(settings) && camera.hasTracking()
                ? onlineRequests.nextTime() : Long.MAX_VALUE;
        camera.scheduleBitmap(Math.min(local, online));
    }

    private void onlineWorkerAvailable() {
        if (cameraEnabled && !paused && !isDestroyed() && HttpModel.canUploadOnline(settings)) {
            scheduleDetectionBitmap();
        }
    }

    private void startOnlinePass(Vision.Frame frame) {
        int epoch = generation;
        onlineRequests.offer(settings, frame, result -> {
            if (isDestroyed()) return;
            if (epoch == generation && result instanceof OnlineRequests.Success usable) {
                setOnlineConnection(OnlineStatus.AVAILABLE);
                if (!usable.detections().isEmpty()) {
                    camera.trackDetections(epoch, frame.timeMs(), usable.detections(), false);
                }
            } else if (epoch == generation
                    && (result == OnlineRequests.Failure.INSTANCE || result == OnlineRequests.Expired.INSTANCE)) {
                setOnlineConnection(OnlineStatus.UNAVAILABLE);
            }
            scheduleDetectionBitmap();
        });
    }

    private void setOnlineConnection(OnlineStatus connection) {
        if (onlineConnection == connection) return;
        onlineConnection = connection;
        renderOnlineStatus();
    }

    private void startParallelPass(Vision.Frame frame, Vision.Settings configuration, int epoch,
                                   ParallelScan scan, boolean fast) {
        String model = fast ? Vision.YOLO : Vision.OWL;
        var worker = fast ? inference : owlInference;
        var models = fast ? vision : owlVision;
        worker.execute(() -> {
            long started = SystemClock.elapsedRealtime();
            android.util.Log.d("ParallelVision", model + " started frame " + frame.timeMs());
            Vision.Run run = models.runParallelPass(configuration, frame, fast);
            android.util.Log.d("ParallelVision", model + " returned frame " + frame.timeMs()
                    + " after " + (SystemClock.elapsedRealtime() - started) + " ms · "
                    + (run.scan() == null ? run.error()
                    : run.scan().backend() + " · " + run.scan().objects().size() + " objects"));
            runOnUiThread(() -> onParallelPass(frame, epoch, scan, fast, run));
        });
    }

    private void onParallelPass(Vision.Frame frame, int epoch, ParallelScan scan, boolean fast, Vision.Run run) {
        if (fast) scan.fast = run;
        else scan.wide = run;
        boolean finished = scan.fast != null && scan.wide != null;
        if (finished) processing = false;
        if (isDestroyed()) return;
        if (epoch != generation || paused) {
            if (finished) camera.scheduleBitmap(0);
            return;
        }
        Vision.Scan first = scan.fast == null ? null : scan.fast.scan();
        Vision.Scan second = scan.wide == null ? null : scan.wide.scan();
        if (first != null || second != null) {
            var detected = ParallelDetections.merge(first == null ? List.of() : first.objects(),
                    second == null ? List.of() : second.objects());
            if ((finished || !detected.isEmpty()) && (detectionFrame != frame || !objects.equals(detected))) {
                showStatus("");
                showLiveDetections(frame, detected);
            }
        } else if (finished) {
            retryScanAfter = SystemClock.elapsedRealtime() + 1600;
            showStatus(run.error() + " Check Configure.");
        }
        if (epoch == generation) {
            objectNarration.onParallelDetectorResults(frame, scan.fast, scan.wide, settings.language());
            if (finished) camera.scheduleBitmap(retryScanAfter);
        }
        updateLessonHint();
    }

    private int findSelection(List<Vision.Detection> list) {
        if (selected < 0 || selected >= objects.size()) return -1;
        var prior = objects.get(selected);
        float best = .16f;
        int match = -1;
        for (int i = 0; i < list.size(); i++) {
            var current = list.get(i);
            if (!prior.label().equals(current.label())) continue;
            float overlap = Vision.iou(prior.box(), current.box());
            if (overlap > best) {
                best = overlap;
                match = i;
            }
        }
        return match;
    }

    private void showLiveDetections(Vision.Frame frame, List<Vision.Detection> detected) {
        detectionFrame = frame;
        objectNarration.update(detected, frame, narratedTarget, trackedAt(frame.timeMs()));
        int previous = findSelection(detected);
        int index = previous;
        if (narratedTarget != null && narratedTarget.index >= 0) {
            index = narratedTarget.index;
        }
        if (index != previous || index < 0 && (selected >= 0 || !detected.isEmpty())) resetLiveTarget();
        Vision.Action current = index < 0 ? null : selectedAction;
        if (index < 0 && !detected.isEmpty()) index = 0;
        if (index >= 0 && liveTargetSince == 0) liveTargetSince = frame.timeMs();
        if (index >= 0 && Vision.MOTION.equals(settings.action())) {
            current = liveMotion.observe(detected.get(index), frame.timeMs());
        } else if (frame.timeMs() - liveActionFrame > 5000) {
            current = null;
        }
        setObjects(detected, index, current);
        if (narratedTarget != null && narratedTarget.index >= 0) {
            anchorFocus(frame, narratedTarget.object.box());
        }
        if (index >= 0 && liveHttpAction()) {
            enqueueLiveAction(frame, detected.get(index));
        }
        speakNextName();
    }

    private void onOnlineScene(OnlineTracks.Scene scene) {
        if (!onlineMode() || !cameraEnabled || paused) return;
        onlineScene = scene;
        if (scene == null) {
            renderOnlineStatus();
            objectNarration.retainNamed();
            clearFinishedFocus();
            return;
        }
        objectNarration.updateTracked(scene, latest);
        var detected = scene.objects().stream().map(OnlineTracks.Visible::object).collect(Collectors.toList());
        int index = narratedTarget == null ? -1 : narratedTarget.index;
        if (index < 0 && narratedTarget != null) {
            narratedTarget = null;
            resetLiveTarget();
        }
        if (captionOnlyTarget != null && captionOnlyTarget.index < 0) captionOnlyTarget = null;
        selected = index;
        objects = detected;
        if (index >= 0 && Vision.MOTION.equals(settings.action())) {
            selectedAction = liveMotion.observe(detected.get(index), scene.timeMs());
        } else if (scene.timeMs() - liveActionFrame > 5000) {
            selectedAction = null;
        }
        renderOnlineFocus();
        speakNextName();
    }

    private void renderOnlineFocus() {
        if (onlineScene != null) {
            var box = narratedTarget == null ? null : narratedTarget.object.box();
            viewfinder.focus(box, onlineScene.aspect());
        }
        renderWords();
    }

    private void onTrackedFocus(FocusTracker.Position position) {
        if (narratedTarget == null || position.id() != focusId) return;
        if (waitingForFocus) {
            if (position.box() == null) {
                objectNarration.lostFocus(position.timeMs());
                rejectUntrackedName();
                return;
            }
            waitingForFocus = false;
            updateReplayPanel();
            viewport.removeCallbacks(focusTimeout);
            android.util.Log.d("OwlTiming", "Focus caught up in "
                    + (SystemClock.elapsedRealtime() - focusRequestedAt) + " ms");
            speakTrackedName();
            if (narratedTarget == null) return;
        }
        var previous = focusHistory.peekLast();
        if (previous != null) {
            if (position.timeMs() < previous.timeMs()) return;
            if (position.timeMs() == previous.timeMs()) focusHistory.removeLast();
        }
        focusHistory.addLast(position);
        while (position.timeMs() - focusHistory.getFirst().timeMs() > 1000) focusHistory.removeFirst();
        viewfinder.focus(position.box(), position.aspect());
        if (position.box() == null && (previous == null || previous.box() != null)) {
            objectNarration.lostFocus(position.timeMs());
            updateLessonHint();
        }
    }

    private RectF trackedAt(long timeMs) {
        for (var position : focusHistory) {
            if (position.timeMs() == timeMs) return position.box();
        }
        return null;
    }

    private void anchorFocus(Vision.Frame frame, RectF box) {
        if (camera.hasTracking()) {
            camera.focus(focusId, frame.timeMs(), box);
        } else {
            viewfinder.focus(box, frame.image().getWidth() / (float) frame.image().getHeight());
        }
    }

    private void clearFocus() {
        focusHistory.clear();
        waitingForFocus = false;
        viewport.removeCallbacks(focusTimeout);
        viewport.removeCallbacks(hideFinishedFocus);
        camera.clearFocus();
        viewfinder.focus(null, 1);
        updateReplayPanel();
    }

    private void resetLiveTarget() {
        targetVersion++;
        liveMotion.reset();
        liveTargetSince = 0;
        liveActionFrame = 0;
        nextLiveAction = 0;
        selectedAction = null;
    }

    private void enqueueLiveAction(Vision.Frame frame, Vision.Detection target) {
        if (liveActionPending || frame.timeMs() < nextLiveAction) return;
        List<Vision.Frame> take = clipThrough(frame, liveTargetSince);
        if (take.size() < 3 || frame.timeMs() - take.get(0).timeMs() < 600) return;
        int epoch = generation;
        int targetId = targetVersion;
        Vision.Settings configuration = settings;
        liveActionPending = true;
        nextLiveAction = frame.timeMs() + 1400;
        liveActions.execute(() -> {
            Vision.Action result = null;
            try {
                result = HttpModel.liveAction(configuration, take, target);
            } catch (Exception failure) {
                android.util.Log.w("Vision", "Live action adapter request failed", failure);
            }
            Vision.Action outcome = result;
            runOnUiThread(() -> {
                liveActionPending = false;
                if (isDestroyed() || paused || epoch != generation || targetId != targetVersion) return;
                liveActionFrame = frame.timeMs();
                boolean expired = SystemClock.elapsedRealtime() - liveActionFrame > 5000;
                selectedAction = expired ? null : outcome;
                renderWords();
            });
        });
    }

    private List<Vision.Frame> clipThrough(Vision.Frame frame, long notBefore) {
        var take = new ArrayList<Vision.Frame>();
        for (Vision.Frame sample : samples) {
            long age = frame.timeMs() - sample.timeMs();
            if (age >= 0 && age <= 3100 && sample.timeMs() >= notBefore) take.add(sample);
        }
        if (take.isEmpty() || take.get(take.size() - 1) != frame) take.add(frame);
        return List.copyOf(take);
    }

    private void setObjects(List<Vision.Detection> detected, int index, Vision.Action current) {
        objects = detected;
        selected = index;
        selectedAction = current;
        renderWords();
    }

    private void renderWords() {
        var target = narratedTarget == null ? captionOnlyTarget : narratedTarget;
        boolean showTarget = target != null && !waitingForFocus;
        String name = showTarget ? Words.noun(target.object, settings.language()) : "";
        String detail = showTarget ? target.object.caption() : "";
        if (!detail.isBlank()) target.displayedCaption = detail;
        String action = Words.action(selectedAction, settings.language());
        String attributedAction = showTarget && selected >= 0 && target.index == selected ? action : "";
        updateReplayDescriptions(showTarget ? target : null, detail, attributedAction);
        SpokenWord shown = displayedWord();
        boolean inReplayPanel = showTarget && shown != null && target == shown.target();
        boolean actionInRecap = inReplayPanel && !attributedAction.isBlank() && attributedAction.equals(shown.action());
        setCaption(spokenName, inReplayPanel ? "" : name);
        setCaption(actionText, joinDescription(inReplayPanel ? "" : detail, actionInRecap ? "" : action));
        updateLessonHint();
    }

    private void updateReplayDescriptions(ObjectNarration.Target target, String detail, String action) {
        SpokenWord shown = displayedWord();
        boolean trackedOnline = onlineScene != null;
        if (readingWord != null) {
            readingWord = readingWord.withDescription(target, detail, action, trackedOnline);
            lastVisualWord = readingWord;
            extendCaptionHold(readingWord);
        } else if (lastVisualWord != null) {
            lastVisualWord = lastVisualWord.withDescription(target, detail, action, trackedOnline);
        }
        if (deferredNameRetry != null) {
            deferredNameRetry = deferredNameRetry.withDescription(target, detail, action, trackedOnline);
        }
        if (pendingWord != null) pendingWord = pendingWord.withDescription(target, detail, action, trackedOnline);
        if (lastWord != null) lastWord = lastWord.withDescription(target, detail, action, trackedOnline);
        if (activeReplay != null) activeReplay = activeReplay.withDescription(target, detail, action, trackedOnline);
        if (pendingReplay != null) pendingReplay = pendingReplay.withDescription(target, detail, action, trackedOnline);
        if (retryReplay != null) retryReplay = retryReplay.withDescription(target, detail, action, trackedOnline);
        SpokenWord updated = displayedWord();
        if (trackedOnline && updated != null && updated.target() != null && updated.target().index >= 0
                && updated.detail().equals(updated.target().object.caption())) {
            updated.target().displayedCaption = updated.detail();
        }
        if (shown != updated) updateReplayPanel();
    }

    private SpokenWord wordFor(String text) {
        String action = selected >= 0 && narratedTarget.index == selected
                ? Words.action(selectedAction, settings.language()) : "";
        return new SpokenWord(narratedTarget, text, narratedTarget.object.caption(), action);
    }

    private void rememberWord(SpokenWord word) {
        lastWord = word;
        replayCopy.scrollTo(0, 0);
        updateReplayPanel();
        renderWords();
    }

    private static String joinDescription(String detail, String action) {
        if (detail.isBlank()) return action;
        return action.isBlank() ? detail : detail + "\n" + action;
    }

    private static void setCaption(TextView view, String value) {
        setTextIfChanged(view, value);
        view.setVisibility(value.isBlank() ? View.GONE : View.VISIBLE);
    }

    private static void setTextIfChanged(TextView view, String value) {
        if (!TextUtils.equals(view.getText(), value)) view.setText(value);
    }

    private void stopSpeech() {
        if (viewport != null) {
            viewport.removeCallbacks(advanceNames);
            viewport.removeCallbacks(speechTimeout);
        }
        nextNameAfter = 0;
        releaseReplayRecovery();
        pendingReplay = null;
        activeReplay = null;
        releasePendingWord();
        readingWord = null;
        lastFeatureWasDescription = false;
        captionOnlyTarget = null;
        narratedTarget = null;
        String stopped = utteranceId;
        utteranceId = null;
        clearFocus();
        if (stopped != null && speech != null) speech.stop();
    }

    private void speakNextName() {
        long now = SystemClock.elapsedRealtime();
        if (voiceStatus == VoiceStatus.CHECKING || paused || configuring || !cameraEnabled || isDestroyed()
                || !speechSlotAvailable() || now < nextNameAfter || now < replayRecoveryUntil) return;
        if (readingWord != null) {
            readingWord = null;
            clearFinishedFocus();
        }
        boolean parallel = Vision.PARALLEL.equals(settings.detector());
        boolean trackedOnline = onlineMode() && onlineScene != null;
        boolean verifyFocus = usesOwl(settings.detector()) && camera.hasTracking() && detectionFrame != null;
        if (voiceStatus != VoiceStatus.READY && trackedOnline && !lastFeatureWasDescription
                && narratedTarget == null && captionOnlyTarget == null && showPendingCaption()) return;
        ObjectNarration.Target target = trackedOnline && preferFirstLocalName
                ? objectNarration.next(settings.language(), false, true) : null;
        if (target == null) {
            target = objectNarration.next(settings.language(),
                    !parallel && !verifyFocus && !onlineMode() && !Vision.YOLO.equals(settings.detector()),
                    trackedOnline && !onlineScene.localScanned());
        }
        if (target == null) {
            if (trackedOnline) {
                updateReplayDescriptions(null, "", "");
                if (narratedTarget == null && captionOnlyTarget == null) showPendingCaption();
            }
            updateLessonHint();
            return;
        }
        viewport.removeCallbacks(hideFinishedFocus);
        lastFeatureWasDescription = false;
        captionOnlyTarget = null;
        narratedTarget = target;
        focusId++;
        if (trackedOnline) {
            resetLiveTarget();
            liveTargetSince = onlineScene.timeMs();
            selected = target.index;
            renderOnlineFocus();
            startSpeech(Words.noun(target.object, settings.language()));
            return;
        }
        if (verifyFocus) {
            waitingForFocus = true;
            updateReplayPanel();
            focusRequestedAt = SystemClock.elapsedRealtime();
            updateLessonHint();
            anchorFocus(detectionFrame, target.object.box());
            viewport.postDelayed(focusTimeout, 2500);
            return;
        }
        speakTrackedName();
        if (narratedTarget == target && detectionFrame != null) anchorFocus(detectionFrame, target.object.box());
    }

    private void speakTrackedName() {
        ObjectNarration.Target target = narratedTarget;
        if (selected != target.index) {
            resetLiveTarget();
            setObjects(objects, target.index, null);
        } else {
            renderWords();
        }
        startSpeech(Words.noun(target.object, settings.language()));
    }

    private void rejectUntrackedName() {
        if (!waitingForFocus || narratedTarget == null) return;
        narratedTarget.focusLost = true;
        narratedTarget = null;
        clearFocus();
        updateLessonHint();
        viewport.post(advanceNames);
    }

    private void speechStarted(String id) {
        if (isDestroyed() || !id.equals(utteranceId)) return;
        if (activeReplay != null) {
            lastVisualWord = null;
            lastWord = activeReplay.word();
            retryReplay = null;
            setReplayError("");
        } else if (pendingWord != null && !nameStarted) {
            nameStarted = true;
            SpokenWord word = pendingWord;
            if (onlineMode()) word.target().named = true;
            objectNarration.releaseSpeech();
            if (retryReplay != null && !retryReplay.isFor(word)) {
                retryReplay = null;
                setReplayError("");
            }
            deferredNameRetry = null;
            lastVisualWord = null;
            rememberWord(word);
        }
    }

    private void releasePendingWord() {
        pendingWord = null;
        nameStarted = false;
        objectNarration.releaseSpeech();
    }

    private void speechFinished(String id, SpeechOutcome outcome) {
        if (isDestroyed() || !id.equals(utteranceId)) return;
        viewport.removeCallbacks(speechTimeout);
        boolean failed = outcome != SpeechOutcome.PLAYED;
        if (!failed) speechStarted(id);
        utteranceId = null;
        SpokenWord failedWord = pendingWord;
        releasePendingWord();
        ReplayRequest replay = activeReplay;
        activeReplay = null;
        if (replay != null) {
            if (failed) {
                setVoiceStatus(VoiceStatus.PLAYBACK_FAILED);
                retainReplayForRetry(replay, outcome == SpeechOutcome.QUEUE_REJECTED
                        ? "Android speech could not start the repeat." : "Could not repeat the word.");
            } else if (deferredNameRetry != null) {
                SpokenWord deferred = deferredNameRetry;
                deferredNameRetry = null;
                holdReplayRecovery();
                retainNameForRetry(deferred);
            } else {
                updateReplayPanel();
                renderWords();
            }
            speakNextName();
            return;
        }
        ReplayRequest queuedReplay = pendingReplay;
        pendingReplay = null;
        if (failed) {
            setVoiceStatus(VoiceStatus.PLAYBACK_FAILED);
            if (queuedReplay != null) {
                deferredNameRetry = failedWord;
                retainReplayForRetry(queuedReplay, "The queued repeat did not play.");
            } else if (failedWord != null && (retryReplay == null || !retryReplay.isFor(failedWord))) {
                deferredNameRetry = null;
                retainNameForRetry(failedWord);
            }
            if (failedWord != null) keepNameVisible(failedWord);
        } else {
            finishName(450, 2500);
            if (queuedReplay != null) startReplay(queuedReplay);
        }
    }

    private void retainReplayForRetry(ReplayRequest request, String message) {
        retryReplay = request;
        setReplayError(message);
        updateReplayPanel();
        renderWords();
    }

    private void retainNameForRetry(SpokenWord word) {
        retainReplayForRetry(new ReplayRequest(word, speechSpeed.rate), "Android speech could not say the word.");
    }

    private void keepNameVisible(SpokenWord word) {
        word.target().named = true;
        featureCaption(word);
    }

    private void featureCaption(SpokenWord word) {
        lastVisualWord = word;
        readingWord = word;
        readingStartedAt = SystemClock.elapsedRealtime();
        longestReadingDescription = word.description().length();
        scheduleCaptionAdvance(readingStartedAt + captionReadingTime(word.text().length() + longestReadingDescription));
        replayCopy.scrollTo(0, 0);
        updateReplayPanel();
        renderWords();
    }

    private void extendCaptionHold(SpokenWord word) {
        int length = word.description().length();
        if (length <= longestReadingDescription || longestReadingDescription > 0
                && length - longestReadingDescription < LONGER_CAPTION_CHARS) return;
        longestReadingDescription = length;
        long deadline = Math.min(readingStartedAt + MAX_CAPTION_HOLD_MS,
                SystemClock.elapsedRealtime() + captionReadingTime(length));
        if (deadline > nextNameAfter) scheduleCaptionAdvance(deadline);
    }

    private void scheduleCaptionAdvance(long deadline) {
        nextNameAfter = deadline;
        viewport.removeCallbacks(hideFinishedFocus);
        viewport.removeCallbacks(advanceNames);
        viewport.postDelayed(advanceNames, Math.max(0, deadline - SystemClock.elapsedRealtime()));
    }

    private static long captionReadingTime(int characters) {
        return Math.max(2800, Math.min(8000, 1500L + 55L * characters));
    }

    private void finishName(long advanceAfter, long hideAfter) {
        if (narratedTarget != null) narratedTarget.named = true;
        nextNameAfter = SystemClock.elapsedRealtime() + advanceAfter;
        viewport.removeCallbacks(advanceNames);
        viewport.removeCallbacks(hideFinishedFocus);
        viewport.postDelayed(advanceNames, advanceAfter);
        viewport.postDelayed(hideFinishedFocus, hideAfter);
    }

    private boolean showPendingCaption() {
        captionOnlyTarget = objectNarration.pendingCaption();
        if (captionOnlyTarget == null) return false;
        if (voiceStatus != VoiceStatus.READY) {
            lastFeatureWasDescription = true;
            var target = captionOnlyTarget;
            featureCaption(new SpokenWord(target, Words.noun(target.object, settings.language()),
                    target.object.caption(), ""));
        } else {
            renderWords();
            viewport.removeCallbacks(hideFinishedFocus);
            viewport.postDelayed(hideFinishedFocus, 2500);
        }
        return true;
    }

    private void hideFinishedFocus() {
        clearFinishedFocus();
        if (onlineScene != null) speakNextName();
    }

    private void clearFinishedFocus() {
        narratedTarget = null;
        captionOnlyTarget = null;
        if (onlineMode()) resetLiveTarget();
        clearFocus();
        renderWords();
    }

    private void speechTimedOut() {
        String id = utteranceId;
        if (id == null) return;
        speech.stop();
        speechFinished(id, SpeechOutcome.PLAYBACK_FAILED);
    }

    private void startSpeech(String text) {
        if (!speechSlotAvailable()) return;
        preferFirstLocalName = false;
        SpokenWord word = wordFor(text);
        if (voiceStatus != VoiceStatus.READY) {
            keepNameVisible(word);
            return;
        }
        pendingWord = word;
        objectNarration.reserveSpeech(pendingWord.target());
        playWord(text, speechSpeed.rate, null);
    }

    private void startReplay(ReplayRequest request) {
        if (voiceStatus != VoiceStatus.READY || !speechSlotAvailable()) return;
        releaseReplayRecovery();
        replayCopy.scrollTo(0, 0);
        playWord(request.word().text(), request.rate(), request);
    }

    private void holdReplayRecovery() {
        replayRecoveryUntil = SystemClock.elapsedRealtime() + REPLAY_RECOVERY_MS;
        viewport.removeCallbacks(resumeAfterVoiceRecovery);
        viewport.postDelayed(resumeAfterVoiceRecovery, REPLAY_RECOVERY_MS);
    }

    private void releaseReplayRecovery() {
        replayRecoveryUntil = 0;
        viewport.removeCallbacks(resumeAfterVoiceRecovery);
    }

    private void playWord(String text, float rate, ReplayRequest replay) {
        speech.setSpeechRate(rate);
        activeReplay = replay;
        String id = "object-" + (++utteranceNumber);
        utteranceId = id;
        if (replay == null && firstCameraFrame >= 0) {
            speechTiming = new SpeechTiming(id, settings.detector(), firstCameraFrame);
            firstCameraFrame = -1;
        }
        if (speech.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.ERROR) {
            speechFinished(id, SpeechOutcome.QUEUE_REJECTED);
            return;
        }
        if (!id.equals(utteranceId)) return;
        android.util.Log.d("LessonSpeech", "Playback queued " + id + " · " + settings.language());
        viewport.removeCallbacks(speechTimeout);
        viewport.postDelayed(speechTimeout, SpeechSpeed.timeoutMs(rate));
        if (replay != null) {
            updateReplayPanel();
            renderWords();
        }
    }

    private void configure() {
        LinearLayout controls = dialogBody();
        Spinner language = field(controls, "Spoken language", LANGUAGE_NAMES, index(settings.language(), LANGUAGES));
        Spinner speed = field(controls, "Speech speed", SpeechSpeed.values(), speechSpeed.ordinal());

        Switch onlineDescriptions = new Switch(this);
        onlineDescriptions.setText("Online descriptions");
        onlineDescriptions.setChecked(onlineMode());
        onlineDescriptions.setMinHeight(dp(48));
        controls.addView(onlineDescriptions, spaced(8));
        controls.addView(label("Add details from an online adapter while the phone keeps naming objects.",
                13, MUTED, false), spaced(0));

        LinearLayout geminiSettings = column();
        controls.addView(geminiSettings, spaced(0));
        LinearLayout genericConsent = column();
        controls.addView(genericConsent, spaced(0));
        Switch liveHttp = new Switch(this);
        liveHttp.setText("Send live frames to HTTP adapters");
        liveHttp.setChecked(settings.liveHttp());
        liveHttp.setMinHeight(dp(48));
        genericConsent.addView(liveHttp, spaced(4));
        genericConsent.addView(label(getString(R.string.http_adapter_disclosure), 13, MUTED, false), spaced(5));
        TextView fallback = label("", 13, MUTED, false);
        fallback.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        controls.addView(fallback, spaced(4));

        LinearLayout advanced = column();
        advanced.setVisibility(View.GONE);
        ToggleButton advancedToggle = new ToggleButton(this);
        advancedToggle.setAllCaps(false);
        advancedToggle.setTextOff("Show advanced settings");
        advancedToggle.setTextOn("Hide advanced settings");
        advancedToggle.setText("Show advanced settings");
        advancedToggle.setMinHeight(dp(48));
        advancedToggle.setOnCheckedChangeListener((view, expanded) ->
                advanced.setVisibility(expanded ? View.VISIBLE : View.GONE));
        controls.addView(advancedToggle, spaced(12));
        controls.addView(advanced, spaced(0));

        String detectorWithoutOnline = preferences.getString("detectorWithoutOnline",
                onlineMode() ? Vision.YOLO : settings.detector());
        int detectorIndex = index(detectorWithoutOnline, DETECTORS);
        boolean followsDefault = preferences.getBoolean("followsDefaultScore",
                settings.threshold() == ConfigureDraft.defaultScore(settings.detector()));
        var draft = new ConfigureDraft(settings, DETECTORS[detectorIndex], followsDefault);
        Spinner detector = field(advanced, "Object detector when online descriptions are off", DETECTORS, detectorIndex);
        Spinner backend = field(advanced, "On-device compute", BACKENDS, index(settings.backend(), BACKENDS));
        Spinner actionModel = field(advanced, "Action captions", ACTIONS, index(settings.action(), ACTIONS));
        EditText threshold = edit(advanced, "Minimum detection score (%)",
                Integer.toString(Math.round(settings.threshold() * 100)), InputType.TYPE_CLASS_NUMBER);
        TextView modelScore = label("", 13, MUTED, false);
        advanced.addView(modelScore, spaced(5));

        LinearLayout detectorSettings = column();
        advanced.addView(detectorSettings, spaced(0));
        EditText detectUrl = edit(detectorSettings, "Detection endpoint", settings.detectionUrl(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        detectUrl.setHint("https://…/detect");
        LinearLayout onlineSettings = column();
        advanced.addView(onlineSettings, spaced(0));
        EditText onlineUrl = edit(onlineSettings, "Online Vision endpoint", settings.onlineDetectionUrl(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        LinearLayout actionSettings = column();
        advanced.addView(actionSettings, spaced(0));
        EditText actionUrl = edit(actionSettings, "Action endpoint", settings.actionUrl(),
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        actionUrl.setHint("https://…/action");
        Switch onlineConsent = onlineConsent(geminiSettings, detectUrl, actionUrl, onlineUrl);
        LinearLayout modelSettings = column();
        advanced.addView(modelSettings, spaced(0));
        EditText remoteModel = edit(modelSettings, "Adapter model ID", settings.remoteModel(), InputType.TYPE_CLASS_TEXT);
        remoteModel.setHint("Optional");
        String unassignedUrl = unassignedDetectionUrl(preferences);
        if (!unassignedUrl.isBlank()) {
            advanced.addView(label("Previous detection endpoint", 13, MUTED, true), spaced(11));
            advanced.addView(label("Copy this address into the appropriate endpoint field if you still use it.",
                    13, MUTED, false), spaced(3));
            TextView previousUrl = label(unassignedUrl, 13, TEXT, false);
            previousUrl.setTextIsSelectable(true);
            advanced.addView(previousUrl, spaced(3));
        }

        Supplier<ConfigureDraft.DetectorChoice> choice = () -> draft.chooseDetector(
                onlineDescriptions.isChecked(), (String) detector.getSelectedItem(),
                (String) backend.getSelectedItem(), liveHttp.isChecked(), detectUrl.getText().toString().trim());
        Runnable updateFields = () -> {
            var active = choice.get();
            String enteredScore = threshold.getText().toString().trim();
            String effectiveScore = draft.updateScore(enteredScore, active.detector());
            if (!effectiveScore.equals(enteredScore)) threshold.setText(effectiveScore);

            boolean online = onlineDescriptions.isChecked();
            boolean remoteDetector = !online && Vision.REMOTE.equals(detector.getSelectedItem());
            boolean remoteAction = Vision.REMOTE.equals(actionModel.getSelectedItem());
            String defaultOnline = HttpModel.onlineEndpoint(detectUrl.getText().toString(), actionUrl.getText().toString(), "");
            onlineUrl.setHint(defaultOnline.isBlank() ? "https://…/detect" : defaultOnline);
            geminiSettings.setVisibility(online ? View.VISIBLE : View.GONE);
            genericConsent.setVisibility(remoteDetector || remoteAction ? View.VISIBLE : View.GONE);
            detectorSettings.setVisibility(remoteDetector ? View.VISIBLE : View.GONE);
            onlineSettings.setVisibility(online ? View.VISIBLE : View.GONE);
            actionSettings.setVisibility(remoteAction ? View.VISIBLE : View.GONE);
            modelSettings.setVisibility(remoteAction || remoteDetector ? View.VISIBLE : View.GONE);
            String scoreHint = switch (active.detector()) {
                case Vision.ONLINE -> "The minimum score applies to YOLO26n, which names objects on the phone.";
                case Vision.PARALLEL -> "This score is for YOLO. OWLv2 uses 35% on the CPU.";
                default -> "";
            };
            setCaption(modelScore, scoreHint);
            setCaption(fallback, active.notice());
        };

        var selectionChanged = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                updateFields.run();
            }

            @Override public void onNothingSelected(AdapterView<?> parent) {}
        };
        onlineDescriptions.setOnCheckedChangeListener((view, checked) -> updateFields.run());
        liveHttp.setOnCheckedChangeListener((view, checked) -> updateFields.run());
        detector.setOnItemSelectedListener(selectionChanged);
        backend.setOnItemSelectedListener(selectionChanged);
        actionModel.setOnItemSelectedListener(selectionChanged);
        var endpointChanged = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}

            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable text) {
                updateFields.run();
            }
        };
        detectUrl.addTextChangedListener(endpointChanged);
        actionUrl.addTextChangedListener(endpointChanged);
        updateFields.run();

        var validation = label("", 13, ERROR, false);
        validation.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        validation.setVisibility(View.GONE);
        controls.addView(validation, spaced(6));
        var scroll = scroller(controls);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Configure")
                .setView(scroll).setNegativeButton("Cancel", null)
                .setPositiveButton("Apply", null).create();
        dialog.setOnShowListener(ignored -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            try {
                String baseDetector = (String) detector.getSelectedItem();
                var active = choice.get();
                String activeDetector = active.detector();
                String effectiveScore = draft.updateScore(threshold.getText().toString().trim(), activeDetector);
                int percent = Integer.parseInt(effectiveScore);
                if (percent < 10 || percent > 99) throw new IllegalArgumentException("Enter a score between 10 and 99.");
                if (!active.error().isBlank()) throw new IllegalArgumentException(active.error());
                String detection = detectUrl.getText().toString().trim();
                String onlineDetection = onlineUrl.getText().toString().trim();
                String action = actionModel.getSelectedItem().toString();
                boolean online = Vision.ONLINE.equals(activeDetector);
                if (online) checkUrl(onlineDetection, false, "Online Vision");
                String act = checkedActionEndpoint(action, actionUrl.getText().toString());
                String newLanguage = LANGUAGES[language.getSelectedItemPosition()];
                boolean languageChanged = !settings.language().equals(newLanguage);
                persist(new Vision.Settings(activeDetector, active.backend(), action, percent / 100f,
                        newLanguage, detection, onlineDetection, act,
                        remoteModel.getText().toString().trim(), liveHttp.isChecked(),
                        online && onlineConsent.isChecked() ? HttpModel.onlineEndpoint(detection, act, onlineDetection) : ""),
                        (SpeechSpeed) speed.getSelectedItem(), baseDetector, draft.followsDefaultScore());
                if (languageChanged) {
                    objectNarration.clear();
                    lastWord = null;
                    lastVisualWord = null;
                    deferredNameRetry = null;
                    retryReplay = null;
                    setReplayError("");
                }
                clearScene();
                if (languageChanged) changeSpeechLanguage();
                showStatus("");
                dialog.dismiss();
                return;
            } catch (NumberFormatException exception) {
                setCaption(validation, "Enter a whole-number detection score between 10 and 99.");
            } catch (IllegalArgumentException exception) {
                setCaption(validation, exception.getMessage());
            }
            advancedToggle.setChecked(true);
            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        }));
        dialog.setOnDismissListener(ignored -> {
            configuring = false;
            updateReplayPanel();
            speakNextName();
            updateLessonHint();
        });
        configuring = true;
        stopSpeech();
        renderWords();
        dialog.show();
    }

    private Switch onlineConsent(LinearLayout container, EditText standaloneDetection, EditText standaloneAction,
                                 EditText endpoint) {
        TextView disclosure = label("", 13, MUTED, false);
        container.addView(disclosure, spaced(8));

        Switch consent = new Switch(this);
        consent.setText(R.string.online_vision_snapshot_consent);
        consent.setChecked(HttpModel.canUploadOnline(settings));
        consent.setMinHeight(dp(48));
        container.addView(consent, spaced(0));

        Supplier<String> draftDestination = () -> HttpModel.onlineEndpoint(
                standaloneDetection.getText().toString(), standaloneAction.getText().toString(),
                endpoint.getText().toString().trim());
        String initialEndpoint = draftDestination.get();
        disclosure.setText(onlineDisclosure(initialEndpoint));
        consent.setEnabled(!initialEndpoint.isBlank());
        TextWatcher endpointChanged = new TextWatcher() {
            private String destination = initialEndpoint;

            @Override public void beforeTextChanged(CharSequence value, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence value, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable value) {
                String updated = draftDestination.get();
                if (destination.equals(updated)) return;
                destination = updated;
                consent.setChecked(false);
                consent.setEnabled(!updated.isBlank());
                disclosure.setText(onlineDisclosure(updated));
            }
        };
        standaloneDetection.addTextChangedListener(endpointChanged);
        standaloneAction.addTextChangedListener(endpointChanged);
        endpoint.addTextChangedListener(endpointChanged);
        return consent;
    }

    private String onlineDisclosure(String endpoint) {
        return endpoint.isBlank()
                ? getString(R.string.online_vision_missing_destination)
                : getString(R.string.online_vision_snapshot_disclosure, endpoint);
    }

    private static void checkUrl(String url, boolean required, String name) {
        if (url.isBlank() && !required) return;
        if (HttpModel.endpointUri(url) != null) return;
        throw new IllegalArgumentException("Enter a valid HTTP or HTTPS " + name + " endpoint.");
    }

    static String checkedActionEndpoint(String action, String url) {
        if (!Vision.REMOTE.equals(action)) return url;
        String activeUrl = url.trim();
        checkUrl(activeUrl, true, "action");
        return activeUrl;
    }

    private LinearLayout dialogBody() {
        LinearLayout body = column();
        body.setPadding(dp(22), dp(8), dp(22), dp(14));
        return body;
    }

    private ScrollView scroller(LinearLayout body) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body, new ScrollView.LayoutParams(-1, -2));
        return scroll;
    }

    private <T> Spinner field(LinearLayout container, String name, T[] options, int selected) {
        TextView title = label(name, 13, MUTED, true);
        container.addView(title, spaced(11));
        Spinner spinner = new Spinner(this);
        spinner.setId(View.generateViewId());
        spinner.setContentDescription(name);
        title.setLabelFor(spinner.getId());
        var adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, options);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selected);
        spinner.setMinimumHeight(dp(48));
        container.addView(spinner, spaced(1));
        return spinner;
    }

    private EditText edit(LinearLayout container, String name, String value, int type) {
        TextView title = label(name, 13, MUTED, true);
        container.addView(title, spaced(11));
        EditText field = new EditText(this);
        field.setId(View.generateViewId());
        title.setLabelFor(field.getId());
        field.setTextSize(15);
        field.setInputType(type);
        field.setSingleLine(true);
        field.setMinHeight(dp(48));
        field.setText(value);
        container.addView(field, spaced(1));
        return field;
    }

    private static int index(String value, String[] options) {
        for (int i = 0; i < options.length; i++) if (value.equals(options[i])) return i;
        return 0;
    }

    private int dp(float value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setBaselineAligned(false);
        return layout;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1);
    }

    private LinearLayout.LayoutParams sized(int width, int height) {
        return new LinearLayout.LayoutParams(width < 0 ? width : dp(width), height < 0 ? height : dp(height));
    }

    private LinearLayout.LayoutParams spaced(int margin) {
        var params = sized(-1, -2);
        params.topMargin = dp(margin);
        return params;
    }

    private void addEqual(LinearLayout row, Button left, Button right) {
        var first = weight();
        first.rightMargin = dp(8);
        row.addView(left, first);
        row.addView(right, weight());
    }

    private TextView label(String text, int size, int color, boolean strong) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create(strong ? "sans-serif-medium" : "sans-serif", Typeface.NORMAL));
        view.setIncludeFontPadding(false);
        return view;
    }

    private Button button(String text, boolean primary, Runnable click) {
        Button button = new Button(this);
        int textColor = primary ? ON_ACCENT : TEXT;
        button.setText(text);
        button.setTextSize(13);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setAllCaps(false);
        button.setLetterSpacing(0f);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setMinWidth(dp(52));
        button.setMinimumWidth(dp(52));
        button.setPadding(dp(10), dp(5), dp(10), dp(5));
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[]{}},
                new int[]{0xff929d92, textColor}));
        var backgrounds = new android.graphics.drawable.StateListDrawable();
        backgrounds.addState(new int[]{-android.R.attr.state_enabled}, fill(0xff28312a, 12, 0));
        backgrounds.addState(new int[]{}, ripple(primary ? ACCENT : PANEL, 12, primary ? 0 : BORDER));
        button.setStateListAnimator(null);
        button.setBackground(backgrounds);
        button.setOnClickListener(view -> click.run());
        return button;
    }

    private GradientDrawable fill(int color, int corner, int stroke) {
        var background = new GradientDrawable();
        background.setColor(color);
        background.setCornerRadius(dp(corner));
        if (stroke != 0) background.setStroke(dp(1), stroke);
        return background;
    }

    private RippleDrawable ripple(int color, int radius, int stroke) {
        return new RippleDrawable(ColorStateList.valueOf(0x3399ab94), fill(color, radius, stroke), null);
    }

    @Override
    protected void onStart() {
        super.onStart();
        paused = false;
        recheckManualVoiceSetup();
        updateReplayPanel();
        renderOnlineStatus();
        if (cameraEnabled) camera.start();
        updateLessonHint();
    }

    @Override
    protected void onStop() {
        paused = true;
        if (cameraEnabled) camera.stop();
        clearScene();
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        lessonHint.removeCallbacks(showLessonHint);
        camera.close();
        inference.execute(vision::close);
        inference.shutdown();
        owlInference.execute(owlVision::close);
        owlInference.shutdown();
        onlineRequests.close();
        liveActions.shutdownNow();
        viewport.removeCallbacks(speechInitTimeout);
        ++speechGeneration;
        if (speech != null) speech.shutdown();
        super.onDestroy();
    }
}
