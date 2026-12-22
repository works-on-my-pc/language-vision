package com.bluegrain.languagevision;

final class ConfigureDraft {
    record DetectorChoice(String detector, String backend, String notice, String error) {}

    private boolean restoringDetector;
    private String preferred;
    private String backend;
    private boolean selectedDetectorOffline;
    private boolean selectedBackendOffline;

    private String score;
    private String scoreDetector;
    private boolean followsDefaultScore;

    ConfigureDraft(Vision.Settings initial, String preferred, boolean followsDefaultScore) {
        this.preferred = preferred;
        restoringDetector = Vision.ONLINE.equals(initial.detector()) || !preferred.equals(initial.detector());
        backend = initial.backend();
        score = Integer.toString(Math.round(initial.threshold() * 100));
        scoreDetector = initial.detector();
        this.followsDefaultScore = followsDefaultScore;
    }

    DetectorChoice chooseDetector(boolean online, String preferred, String backend, boolean allowUploads,
                                  String detectionUrl) {
        if (!preferred.equals(this.preferred)) selectedDetectorOffline = !online;
        if (!backend.equals(this.backend)) selectedBackendOffline = !online;
        this.preferred = preferred;
        this.backend = backend;

        if (online) {
            restoringDetector = true;
            selectedDetectorOffline = false;
            selectedBackendOffline = false;
            return new DetectorChoice(Vision.ONLINE, backend, "", "");
        }
        boolean restoringPreferred = restoringDetector && !selectedDetectorOffline;
        if (Vision.REMOTE.equals(preferred)) {
            if (!allowUploads) {
                return unavailableDetector(restoringPreferred, "while uploads are off",
                        "Allow live frames to use an HTTP object detector.");
            }
            if (HttpModel.endpointUri(detectionUrl) == null) {
                return unavailableDetector(restoringPreferred,
                        "until the HTTP object detector has a valid endpoint in Advanced settings",
                        "Enter a valid HTTP or HTTPS detection endpoint.");
            }
        }
        if (Vision.OWL.equals(preferred) && "GPU".equals(backend)) {
            return unavailableDetector(restoringPreferred && !selectedBackendOffline,
                    "because OWLv2 requires Auto or CPU", "OWLv2 640 uses CPU. Choose Auto or CPU.");
        }
        return new DetectorChoice(preferred, backend, "", "");
    }

    private DetectorChoice unavailableDetector(boolean restoring, String reason, String error) {
        if (!restoring) return new DetectorChoice(preferred, backend, "", error);
        boolean forcedGpu = "GPU".equals(backend);
        String fallback = forcedGpu ? "YOLO26n with Auto compute" : "YOLO26n";
        return new DetectorChoice(Vision.YOLO, forcedGpu ? "Auto" : backend, "Using " + fallback + " " + reason + ".", "");
    }

    String updateScore(String enteredScore, String detector) {
        if (!score.equals(enteredScore)) {
            followsDefaultScore = scoreText(scoreDetector).equals(enteredScore);
        }
        scoreDetector = detector;
        score = followsDefaultScore ? scoreText(detector) : enteredScore;
        return score;
    }

    boolean followsDefaultScore() {
        return followsDefaultScore;
    }

    static float defaultScore(String detector) {
        return switch (detector) {
            case Vision.YOLO, Vision.PARALLEL, Vision.ONLINE -> Vision.YOLO_THRESHOLD;
            default -> Vision.OWL_THRESHOLD;
        };
    }

    private static String scoreText(String detector) {
        return Integer.toString(Math.round(defaultScore(detector) * 100));
    }
}
