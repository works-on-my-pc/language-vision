package com.bluegrain.languagevision;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

final class ConfigureChecks {
    private static final String STANDALONE_URL = "https://detector.example/detect";
    private static final String ONLINE_URL = "https://vision.example/detect";

    static void run(Context context) throws Exception {
        customScoreKeepsItsMeaningAcrossModes();
        defaultScoreTracksActiveDetector();
        restoresViableDetectorWithUploadsOff();
        restoresViableDetectorWithoutEndpoint();
        restoresViableDetectorWhenGpuIsSelected();
        enteringOnlineResetsEarlierOfflineSelections();
        stillRejectsExplicitUnsupportedDetector();
        validatesOnlyActiveActionEndpoints();
        detectionEndpointPreferencesStaySeparate(context);
        defaultsOnlineOnlyWithoutStandaloneEndpoint();
        routesRequestsToTheirSavedEndpoints(context);
        speechTimeoutCalculationAccountsForSpeed();
    }

    private static void customScoreKeepsItsMeaningAcrossModes() {
        var draft = new ConfigureDraft(settings(Vision.OWL, "CPU", .29f, false), Vision.OWL, false);
        String onlineScore = draft.updateScore("29", Vision.ONLINE);
        check("29".equals(onlineScore) && !draft.followsDefaultScore(), "A custom score stays custom in Online Vision");
        check("29".equals(draft.updateScore(onlineScore, Vision.OWL)), "Turning Online Vision off preserves the custom score");

        draft = new ConfigureDraft(settings(Vision.ONLINE, "CPU", .29f, false), Vision.OWL, draft.followsDefaultScore());
        check("29".equals(draft.updateScore("29", Vision.OWL)), "A rehydrated draft honors the custom score flag");
    }

    private static void defaultScoreTracksActiveDetector() {
        var draft = new ConfigureDraft(settings(Vision.OWL, "CPU", .35f, false), Vision.OWL, true);
        check("29".equals(draft.updateScore("35", Vision.ONLINE)), "Online Vision selects its own default");
        check("35".equals(draft.updateScore("29", Vision.OWL)), "Returning to OWLv2 restores its default");
        check("29".equals(draft.updateScore("29", Vision.ONLINE)) && !draft.followsDefaultScore(),
                "An explicitly edited score preserves custom provenance even when it matches the next default");
    }

    private static void restoresViableDetectorWithUploadsOff() {
        var draft = new ConfigureDraft(settings(Vision.ONLINE, "Auto", .29f, false), Vision.REMOTE, true);
        var local = draft.chooseDetector(false, Vision.REMOTE, "Auto", false, STANDALONE_URL);
        check(Vision.YOLO.equals(local.detector()) && local.error().isBlank() && !local.notice().isBlank(),
                "Turning descriptions off with uploads disabled uses YOLO with a visible explanation");
        local = draft.chooseDetector(false, Vision.REMOTE, "CPU", false, STANDALONE_URL);
        check(Vision.YOLO.equals(local.detector()) && local.error().isBlank(),
                "Changing compute does not reselect the remembered HTTP detector");
        var remote = draft.chooseDetector(false, Vision.REMOTE, "CPU", true, STANDALONE_URL);
        check(Vision.REMOTE.equals(remote.detector()) && "CPU".equals(remote.backend()) && remote.error().isBlank(),
                "The remembered HTTP detector returns when the learner allows uploads");

        draft = new ConfigureDraft(settings(Vision.YOLO, "Auto", .29f, false), Vision.REMOTE, true);
        local = draft.chooseDetector(false, Vision.REMOTE, "Auto", false, STANDALONE_URL);
        check(Vision.YOLO.equals(local.detector()) && local.error().isBlank(),
                "Reopening Configure while using the fallback does not block other settings");

        draft = new ConfigureDraft(settings(Vision.ONLINE, "GPU", .29f, false), Vision.REMOTE, true);
        local = draft.chooseDetector(false, Vision.REMOTE, "GPU", false, STANDALONE_URL);
        check(Vision.YOLO.equals(local.detector()) && "Auto".equals(local.backend())
                && local.notice().contains("Auto compute"), "The upload fallback can use CPU if the GPU delegate fails");

        var chosen = draft.chooseDetector(false, Vision.YOLO, "GPU", false, STANDALONE_URL);
        check(Vision.YOLO.equals(chosen.detector()) && "GPU".equals(chosen.backend()) && chosen.notice().isBlank(),
                "Explicitly choosing YOLO keeps its requested GPU backend");
    }

    private static void restoresViableDetectorWithoutEndpoint() throws Exception {
        var draft = new ConfigureDraft(settings(Vision.ONLINE, "GPU", .29f, true), Vision.REMOTE, true);
        for (String endpoint : new String[] {"", "https://", "https://user@detector.example/detect",
                "https://detector.example:0/detect", "https://detector.example:65536/detect"}) {
            var local = draft.chooseDetector(false, Vision.REMOTE, "GPU", true, endpoint);
            check(Vision.YOLO.equals(local.detector()) && "Auto".equals(local.backend())
                    && local.error().isBlank() && local.notice().contains("Auto compute") && local.notice().contains("endpoint"),
                    "A remembered HTTP detector with no valid endpoint falls back to local detection");
        }
        String uppercase = "HTTPS://detector.example/detect";
        var remote = draft.chooseDetector(false, Vision.REMOTE, "GPU", true, uppercase);
        check(Vision.REMOTE.equals(remote.detector()) && "GPU".equals(remote.backend())
                && remote.notice().isBlank() && remote.error().isBlank(),
                "Entering a valid uppercase endpoint restores the remembered detector in the same dialog");
        check("https".equals(HttpModel.endpointUri(uppercase).toURL().getProtocol()),
                "Android converts a URI with an uppercase scheme to a usable HTTPS URL");

        draft = new ConfigureDraft(settings(Vision.YOLO, "Auto", .29f, true), Vision.YOLO, true);
        draft.chooseDetector(true, Vision.YOLO, "Auto", true, "");
        draft.chooseDetector(true, Vision.REMOTE, "Auto", true, "");
        var local = draft.chooseDetector(false, Vision.REMOTE, "Auto", true, "");
        check(Vision.YOLO.equals(local.detector()) && local.error().isBlank(),
                "A detector picked while Online Vision is active is remembered and can fall back in the same dialog");
    }

    private static void enteringOnlineResetsEarlierOfflineSelections() {
        var draft = new ConfigureDraft(settings(Vision.YOLO, "Auto", .29f, true), Vision.YOLO, true);
        var remote = draft.chooseDetector(false, Vision.REMOTE, "Auto", true, STANDALONE_URL);
        check(Vision.REMOTE.equals(remote.detector()) && remote.error().isBlank(), "Select the configured HTTP detector");
        draft.chooseDetector(true, Vision.REMOTE, "Auto", true, STANDALONE_URL);
        draft.chooseDetector(true, Vision.REMOTE, "Auto", false, STANDALONE_URL);
        var local = draft.chooseDetector(false, Vision.REMOTE, "Auto", false, STANDALONE_URL);
        check(Vision.YOLO.equals(local.detector()) && local.error().isBlank(),
                "An earlier offline choice of HTTP uses the fallback after an online round trip");
        draft.chooseDetector(false, Vision.YOLO, "Auto", false, STANDALONE_URL);
        remote = draft.chooseDetector(false, Vision.REMOTE, "Auto", false, STANDALONE_URL);
        check(Vision.REMOTE.equals(remote.detector()) && !remote.error().isBlank(),
                "A new offline HTTP selection after the round trip requires upload permission");

        draft = new ConfigureDraft(settings(Vision.OWL, "CPU", .35f, false), Vision.OWL, true);
        var owl = draft.chooseDetector(false, Vision.OWL, "GPU", false, "");
        check(!owl.error().isBlank(), "Choosing GPU for OWLv2 while offline requires validation");
        draft.chooseDetector(true, Vision.OWL, "GPU", false, "");
        local = draft.chooseDetector(false, Vision.OWL, "GPU", false, "");
        check(Vision.YOLO.equals(local.detector()) && "Auto".equals(local.backend()) && local.error().isBlank(),
                "An earlier offline GPU choice uses the fallback after an online round trip");
        draft.chooseDetector(false, Vision.OWL, "CPU", false, "");
        owl = draft.chooseDetector(false, Vision.OWL, "GPU", false, "");
        check(Vision.OWL.equals(owl.detector()) && !owl.error().isBlank(),
                "A new offline GPU selection after the round trip still requires validation");
    }

    private static void restoresViableDetectorWhenGpuIsSelected() {
        var draft = new ConfigureDraft(settings(Vision.OWL, "CPU", .35f, false), Vision.OWL, true);
        draft.chooseDetector(true, Vision.OWL, "CPU", false, "");
        draft.chooseDetector(true, Vision.OWL, "GPU", false, "");
        var local = draft.chooseDetector(false, Vision.OWL, "GPU", false, "");
        check(Vision.YOLO.equals(local.detector()) && local.error().isBlank() && !local.notice().isBlank(),
                "Turning descriptions off honors the selected GPU with a viable local detector");
        var owl = draft.chooseDetector(false, Vision.OWL, "CPU", false, "");
        check(Vision.OWL.equals(owl.detector()) && owl.error().isBlank(),
                "The remembered OWLv2 detector returns when a compatible backend is selected");
    }

    private static void stillRejectsExplicitUnsupportedDetector() {
        var draft = new ConfigureDraft(settings(Vision.YOLO, "GPU", .29f, false), Vision.YOLO, true);
        var owl = draft.chooseDetector(false, Vision.OWL, "GPU", false, "");
        check(Vision.OWL.equals(owl.detector()) && !owl.error().isBlank(),
                "Choosing OWLv2 with GPU in Advanced requires a supported backend");
        var remote = draft.chooseDetector(false, Vision.REMOTE, "GPU", false, STANDALONE_URL);
        check(Vision.REMOTE.equals(remote.detector()) && !remote.error().isBlank(),
                "Choosing standalone HTTP in Advanced requires upload permission");
        remote = draft.chooseDetector(false, Vision.REMOTE, "GPU", true, "");
        check(Vision.REMOTE.equals(remote.detector()) && remote.error().contains("endpoint"),
                "Choosing standalone HTTP in Advanced requires a valid endpoint");

        draft = new ConfigureDraft(settings(Vision.ONLINE, "CPU", .29f, false), Vision.OWL, true);
        draft.chooseDetector(false, Vision.OWL, "CPU", false, "");
        owl = draft.chooseDetector(false, Vision.OWL, "GPU", false, "");
        check(Vision.OWL.equals(owl.detector()) && !owl.error().isBlank(),
                "Choosing GPU while OWLv2 is active still requires a supported backend");
    }

    private static void validatesOnlyActiveActionEndpoints() {
        for (String oldUrl : new String[] {"http://127.0.0.1:0/action", "http://127.0.0.1:65536/action"}) {
            check(oldUrl.equals(MainActivity.checkedActionEndpoint(Vision.OFF, oldUrl))
                    && oldUrl.equals(MainActivity.checkedActionEndpoint(Vision.MOTION, oldUrl)),
                    "Inactive action endpoints are preserved while other settings can be applied");
            try {
                MainActivity.checkedActionEndpoint(Vision.REMOTE, oldUrl);
                throw new AssertionError("An invalid endpoint cannot be activated for HTTP action captions");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().contains("action endpoint"), "Explain which active endpoint needs repair");
            }
        }
        String activeUrl = "http://127.0.0.1:8767/action";
        check(activeUrl.equals(MainActivity.checkedActionEndpoint(Vision.REMOTE, " " + activeUrl + " ")),
                "Activating a valid HTTP action endpoint trims the input");
    }

    private static void detectionEndpointPreferencesStaySeparate(Context context) {
        String testPreferences = "configure_endpoint_checks";
        var preferences = context.getSharedPreferences(testPreferences, Context.MODE_PRIVATE);
        String legacy = "https://previous.example/detect";
        try {
            check(preferences.edit().clear().putString("detector", Vision.REMOTE)
                    .putString("detectionUrl", STANDALONE_URL).commit(), "Seed a legacy standalone endpoint");
            var settings = MainActivity.readSettings(preferences);
            check(STANDALONE_URL.equals(settings.detectionUrl()) && settings.onlineDetectionUrl().isBlank(),
                    "Legacy standalone detection endpoint is imported only for standalone detection");
            MainActivity.writeSettings(preferences, settings, MainActivity.SpeechSpeed.REGULAR, Vision.REMOTE, true);
            check(!preferences.contains("detectionUrl") && MainActivity.unassignedDetectionUrl(preferences).isBlank(),
                    "Saving a known standalone endpoint replaces its legacy key");
            check(STANDALONE_URL.equals(MainActivity.readSettings(preferences).detectionUrl()),
                    "Reopening after a save retains the migrated standalone endpoint");

            check(preferences.edit().clear().putString("detector", Vision.ONLINE)
                    .putString("detectionUrl", ONLINE_URL).commit(), "Seed a legacy Online Vision endpoint");
            settings = MainActivity.readSettings(preferences);
            check(ONLINE_URL.equals(settings.onlineDetectionUrl()) && settings.detectionUrl().isBlank(),
                    "Legacy Online Vision endpoint is imported only for Online Vision");
            MainActivity.writeSettings(preferences, settings, MainActivity.SpeechSpeed.REGULAR, Vision.YOLO, true);
            check(!preferences.contains("detectionUrl") && MainActivity.unassignedDetectionUrl(preferences).isBlank(),
                    "Saving a known Online Vision endpoint replaces its legacy key");
            check(ONLINE_URL.equals(MainActivity.readSettings(preferences).onlineDetectionUrl()),
                    "Reopening after a save retains the migrated Online Vision endpoint");

            check(preferences.edit().clear().putString("detector", Vision.YOLO)
                    .putString("detectionUrl", legacy).commit(), "Seed an ambiguous legacy endpoint");
            settings = MainActivity.readSettings(preferences);
            check(settings.detectionUrl().isBlank() && settings.onlineDetectionUrl().isBlank()
                    && legacy.equals(MainActivity.unassignedDetectionUrl(preferences)),
                    "An ambiguous legacy endpoint is recoverable without activating either route");
            MainActivity.writeSettings(preferences, settings(Vision.ONLINE, "Auto", .29f, true),
                    MainActivity.SpeechSpeed.REGULAR, Vision.YOLO, true);
            settings = MainActivity.readSettings(preferences);
            check(settings.detectionUrl().isBlank() && settings.onlineDetectionUrl().isBlank()
                    && !preferences.contains("detectionUrl") && legacy.equals(MainActivity.unassignedDetectionUrl(preferences)),
                    "Changing modes and saving keeps the ambiguous address out of both request paths");

            for (String detector : new String[] {Vision.ONLINE, Vision.REMOTE}) {
                MainActivity.writeSettings(preferences,
                        new Vision.Settings(detector, "Auto", Vision.OFF, .29f, "es", STANDALONE_URL, ONLINE_URL,
                                "", "", true), MainActivity.SpeechSpeed.SLOWER, Vision.REMOTE, false);
                var reopened = context.getSharedPreferences(testPreferences, Context.MODE_PRIVATE);
                settings = MainActivity.readSettings(reopened);
                check(detector.equals(settings.detector()) && ONLINE_URL.equals(settings.onlineDetectionUrl())
                        && STANDALONE_URL.equals(settings.detectionUrl())
                        && legacy.equals(MainActivity.unassignedDetectionUrl(reopened)),
                        "Save and reopen independent endpoints for " + detector);
                check("SLOWER".equals(reopened.getString("speechSpeed", ""))
                        && !reopened.getBoolean("followsDefaultScore", true), "Save speed and custom score provenance");
            }
            MainActivity.writeSettings(preferences, settings(Vision.YOLO, "Auto", .29f, true),
                    MainActivity.SpeechSpeed.REGULAR, Vision.REMOTE, true);
            var reopened = context.getSharedPreferences(testPreferences, Context.MODE_PRIVATE);
            settings = MainActivity.readSettings(reopened);
            String preferred = reopened.getString("detectorWithoutOnline", Vision.YOLO);
            check(Vision.YOLO.equals(settings.detector()) && Vision.REMOTE.equals(preferred),
                    "Saving a fallback preserves both the used detector and the preferred detector");
            var draft = new ConfigureDraft(settings, preferred, true);
            var remote = draft.chooseDetector(false, preferred, settings.backend(), settings.liveHttp(), STANDALONE_URL);
            check(Vision.REMOTE.equals(remote.detector()) && remote.error().isBlank(),
                    "Reopening settings after saving a fallback restores the preference when its endpoint is repaired");
        } finally {
            preferences.edit().clear().commit();
            context.deleteSharedPreferences(testPreferences);
        }
    }

    private static void defaultsOnlineOnlyWithoutStandaloneEndpoint() throws Exception {
        var legacy = settings(Vision.ONLINE, "Auto", .29f, true);
        check(!HttpModel.canUploadOnline(legacy), "Legacy generic consent cannot authorize snapshots to the default");
        var ordinary = new Vision.Settings(Vision.ONLINE, "Auto", Vision.OFF, .29f, "es",
                "", "", "", "", false, HttpModel.ONLINE_ENDPOINT);
        check(HttpModel.ONLINE_ENDPOINT.equals(HttpModel.onlineEndpoint(ordinary))
                && HttpModel.canUploadOnline(ordinary), "Blank Online Vision uses its approved default when no standalone address is saved");
        var standaloneDetection = new Vision.Settings(Vision.ONLINE, "Auto", Vision.OFF, .29f, "es",
                HttpModel.ONLINE_ENDPOINT, "", "", "", true, HttpModel.ONLINE_ENDPOINT);
        var standaloneAction = new Vision.Settings(Vision.ONLINE, "Auto", Vision.REMOTE, .29f, "es",
                "", "", "https://actions.example/action", "", true, HttpModel.ONLINE_ENDPOINT);
        var retainedAction = new Vision.Settings(Vision.ONLINE, "Auto", Vision.OFF, .29f, "es",
                "", "", standaloneAction.actionUrl(), "", false, HttpModel.ONLINE_ENDPOINT);
        var explicitOnline = new Vision.Settings(Vision.ONLINE, "Auto", Vision.REMOTE, .29f, "es",
                "", ONLINE_URL, standaloneAction.actionUrl(), "", false, ONLINE_URL);
        check(ONLINE_URL.equals(HttpModel.onlineEndpoint(explicitOnline)) && HttpModel.canUploadOnline(explicitOnline),
                "A granted explicit Online endpoint works independently of a standalone action endpoint");
        var image = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        try (var online = new OnlineRequests(Runnable::run)) {
            var frame = new Vision.Frame(image, SystemClock.elapsedRealtime());
            for (var saved : List.of(standaloneDetection, standaloneAction, retainedAction)) {
                check(HttpModel.onlineEndpoint(saved).isBlank() && !HttpModel.canUploadOnline(saved),
                        "A saved standalone detection or action address disables the implicit Online route");
                check(!online.offer(saved, frame, ignored -> {}), "No snapshot is scheduled without an Online endpoint");
                check(HttpModel.onlineDetect(saved, frame, new OnlineRequests.Upload(() -> true), () -> {
                    throw new AssertionError("No request can go to a standalone adapter");
                }).isEmpty(), "Online Vision leaves detection local until a separate endpoint is set");
            }
        } finally {
            image.recycle();
        }
    }

    private static void routesRequestsToTheirSavedEndpoints(Context context) throws Exception {
        String testPreferences = "configure_request_routing";
        var preferences = context.getSharedPreferences(testPreferences, Context.MODE_PRIVATE);
        var image = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        var workers = Executors.newFixedThreadPool(2);
        InetAddress loopback = InetAddress.getByName("127.0.0.1");
        try (var standaloneServer = new ServerSocket(0, 1, loopback);
             var onlineServer = new ServerSocket(0, 1, loopback)) {
            String standaloneUrl = "HTTP://127.0.0.1:" + standaloneServer.getLocalPort() + "/detect";
            String onlineUrl = "http://127.0.0.1:" + onlineServer.getLocalPort() + "/detect";
            var standaloneRequest = workers.submit(() -> receiveDetectionRequest(standaloneServer));
            var onlineRequest = workers.submit(() -> receiveDetectionRequest(onlineServer));

            var frame = new Vision.Frame(image, 0);
            MainActivity.writeSettings(preferences,
                    new Vision.Settings(Vision.ONLINE, "Auto", Vision.OFF, .29f, "es", standaloneUrl, onlineUrl,
                            "", "standalone-model", true, onlineUrl), MainActivity.SpeechSpeed.REGULAR, Vision.REMOTE, true);
            var savedOnline = MainActivity.readSettings(context.getSharedPreferences(testPreferences, Context.MODE_PRIVATE));
            HttpModel.onlineDetect(savedOnline, frame, new OnlineRequests.Upload(() -> true));
            check("gemini-3.1-flash-lite".equals(onlineRequest.get(5, TimeUnit.SECONDS).getString("model"))
                    && !standaloneRequest.isDone(), "Online Vision sends its request only to the online endpoint");

            MainActivity.writeSettings(preferences,
                    new Vision.Settings(Vision.REMOTE, "Auto", Vision.OFF, .29f, "es", savedOnline.detectionUrl(),
                            savedOnline.onlineDetectionUrl(), "", "standalone-model", true),
                    MainActivity.SpeechSpeed.REGULAR, Vision.REMOTE, true);
            var savedStandalone = MainActivity.readSettings(context.getSharedPreferences(testPreferences, Context.MODE_PRIVATE));
            HttpModel.detect(savedStandalone, frame, savedStandalone.threshold(), true);
            check("standalone-model".equals(standaloneRequest.get(5, TimeUnit.SECONDS).getString("model")),
                    "Standalone detection sends its request to the uppercase standalone endpoint after switching modes");
        } finally {
            workers.shutdownNow();
            image.recycle();
            preferences.edit().clear().commit();
            context.deleteSharedPreferences(testPreferences);
        }
    }

    private static JSONObject receiveDetectionRequest(ServerSocket server) throws Exception {
        try (var connection = server.accept()) {
            connection.setSoTimeout(5_000);
            var request = OnlineVisionChecks.readRequest(new BufferedInputStream(connection.getInputStream()));
            byte[] body = "{\"detections\":[]}".getBytes(StandardCharsets.UTF_8);
            var output = connection.getOutputStream();
            output.write(("HTTP/1.1 200 OK\r\nConnection: close\r\nContent-Length: " + body.length + "\r\n\r\n")
                    .getBytes(StandardCharsets.UTF_8));
            output.write(body);
            return request;
        }
    }

    private static void speechTimeoutCalculationAccountsForSpeed() {
        check(MainActivity.SpeechSpeed.REGULAR.timeoutMs() == 12_000, "Retain the regular speech watchdog");
        check(MainActivity.SpeechSpeed.FASTER.timeoutMs() == 12_000, "Retain the faster speech watchdog");
        check(MainActivity.SpeechSpeed.SLOWER.timeoutMs() >= 14_500, "Allow extra time for slower speech");
    }

    private static Vision.Settings settings(String detector, String backend, float threshold, boolean liveHttp) {
        return new Vision.Settings(detector, backend, Vision.OFF, threshold, "es", "", "", "", liveHttp);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
