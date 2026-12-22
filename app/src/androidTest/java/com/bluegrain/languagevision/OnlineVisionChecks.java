package com.bluegrain.languagevision;

import android.graphics.Bitmap;
import android.graphics.RectF;
import android.os.SystemClock;

import org.json.JSONObject;
import org.opencv.android.OpenCVLoader;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Size;
import org.opencv.imgproc.Imgproc;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

final class OnlineVisionChecks {
    private static final String STANDALONE_ENDPOINT = "http://127.0.0.1:8767/standalone";
    private static final RectF FIRST_CUP = new RectF(.08f, .23f, .28f, .52f);
    private static final RectF SECOND_CUP = new RectF(.38f, .25f, .58f, .55f);
    private static final RectF CALCULATOR = new RectF(.62f, .36f, .80f, .69f);

    static String run() throws Exception {
        check(OpenCVLoader.initLocal(), "OpenCV loads from the APK");
        Core.setNumThreads(1);
        checkRequestOutcomes();
        checkRevocationBeforeBody();
        checkRetiredWorkerDoesNotBlockNewRoute();
        checkSaturatedWorkersWakeOnReturn();
        checkActiveDeadlineAndRecovery();
        checkPacingStartsBeforeSetup();
        checkTrackingAndAdapter();
        return "Delayed adapter, scoped consent, failure and empty responses, one JPEG, matching, captions, "
                + "motion, loss, expiry and restart passed.";
    }

    private static void checkTrackingAndAdapter() throws Exception {
        byte[] pixels = new byte[216 * 288];
        new Random(85).nextBytes(pixels);
        var scene = new Mat(288, 216, CvType.CV_8UC1);
        scene.put(0, 0, pixels);
        Imgproc.GaussianBlur(scene, scene, new Size(3, 3), .7);
        var snapshot = Bitmap.createBitmap(1280, 720, Bitmap.Config.ARGB_8888);
        var names = new ObjectNarration();
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var workers = Executors.newSingleThreadExecutor();
        var dispatch = new LinkedBlockingQueue<Runnable>();
        try (var tracker = new FocusTracker(); var online = new OnlineRequests(dispatch::add);
             var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            tracker.setOnline(true);
            var tracks = tracker.onlineTracks();
            long clock = SystemClock.elapsedRealtime();
            var frame = new Vision.Frame(snapshot, clock);
            String endpoint = "http://127.0.0.1:" + server.getLocalPort() + "/detect";
            var blocked = List.of(
                    settings(Vision.ONLINE, endpoint, false, ""),
                    settings(Vision.ONLINE, endpoint, true, ""),
                    settings(Vision.ONLINE, endpoint, true, endpoint + "/prior"),
                    settings(Vision.ONLINE, endpoint, true, STANDALONE_ENDPOINT),
                    settings(Vision.YOLO, endpoint, true, endpoint));
            for (var settings : blocked) {
                check(!online.offer(settings, frame, ignored -> {}),
                        "Admission rejects consent for another purpose or destination");
                check(HttpModel.onlineDetect(settings, frame, new OnlineRequests.Upload(() -> true), () -> {
                    throw new AssertionError("Uploading requires Online Vision and consent");
                }).isEmpty(), "Disabled online detection returns no result");
            }
            var active = settings(Vision.ONLINE, endpoint, false, endpoint);
            for (String blank : List.of("", "  ", "\u2003")) {
                var defaults = new Vision.Settings(Vision.ONLINE, "Auto", Vision.OFF, .29f, "en",
                        "", blank, "", "", false, HttpModel.ONLINE_ENDPOINT);
                check(HttpModel.canUploadOnline(defaults), "Consent for the default includes a blank endpoint field");
            }
            var retired = new OnlineRequests.Upload(() -> true);
            retired.cancel();
            check(HttpModel.onlineDetect(active, frame, retired, () -> {
                throw new AssertionError("A previous camera session cannot upload");
            }).isEmpty(), "Pre-restart request was skipped");

            var serve = workers.submit(() -> {
                try (var connection = server.accept()) {
                    connection.setSoTimeout(4000);
                    var input = new BufferedInputStream(connection.getInputStream());
                    var request = readRequest(input);
                    check(request.getString("model").equals("gemini-3.1-flash-lite"), "Model selection");
                    check(request.getString("language").equals("en"), "Selected language");
                    var frames = request.getJSONArray("frames");
                    check(frames.length() == 1, "Only one snapshot per request");
                    var image = frames.getJSONObject(0);
                    check(image.getInt("width") == 640 && image.getInt("height") == 360, "JPEG downscales proportionally");
                    byte[] jpeg = android.util.Base64.decode(image.getString("jpeg"), android.util.Base64.DEFAULT);
                    var options = new android.graphics.BitmapFactory.Options();
                    options.inJustDecodeBounds = true;
                    android.graphics.BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length, options);
                    check(options.outWidth == 640 && options.outHeight == 360 && "image/jpeg".equals(options.outMimeType),
                            "Snapshot bytes are a JPEG at the advertised resolution");
                    received.countDown();
                    check(release.await(3, TimeUnit.SECONDS), "Local scans finish while adapter waits");
                    var mug = new Vision.Detection("coffee mug", 1, FIRST_CUP, Map.of("en", "the mug"), "Red ceramic");
                    var calculator = new Vision.Detection("calculator", 1, CALCULATOR,
                            Map.of("en", "the calculator"), "Silver buttons");
                    var detections = new org.json.JSONArray()
                            .put(HttpModel.detection(mug).put("caption", mug.caption()))
                            .put(HttpModel.detection(calculator).put("caption", calculator.caption()));
                    writeResponse(connection, "200 OK", new JSONObject().put("detections", detections).toString());
                }
                return null;
            });
            tracker.frame(scene.clone(), clock);
            var pending = new CompletableFuture<OnlineRequests.Result>();
            check(online.offer(active, frame, pending::complete), "First frame starts the online pass");
            if (!received.await(12, TimeUnit.SECONDS)) {
                if (serve.isDone()) serve.get();
                if (!dispatch.isEmpty()) dispatch.remove().run();
                throw new AssertionError("Adapter did not receive the first snapshot");
            }
            check(online.nextTime() == Long.MAX_VALUE
                    && !online.offer(active, frame, ignored -> {}),
                    "A snapshot arriving during the in-flight request is skipped");
            for (int i = 0; i <= 20; i++) {
                long time = clock + i * 80L;
                if (i > 0) tracker.frame(pan(scene, i), time);
                if (i % 3 == 0) {
                    tracks.observeLocal(time, List.of(cup(FIRST_CUP, i), cup(SECOND_CUP, i)));
                }
                if (i != 0 && i != 6) continue;
                names.updateTracked(tracks.scene(), null);
                var target = names.next("en", false);
                check(target != null && target.object.label().equals("cup"), "YOLO names both separate cups");
                target.named = true;
                check(!pending.isDone(), "Local names advance without the delayed adapter");
            }
            release.countDown();
            var completed = dispatch.poll(8, TimeUnit.SECONDS);
            serve.get(8, TimeUnit.SECONDS);
            check(completed != null, "The online request finishes");
            completed.run();
            var response = pending.get(1, TimeUnit.SECONDS);
            check(response instanceof OnlineRequests.Success, "A usable response succeeds in the current session");
            List<Vision.Detection> detections = ((OnlineRequests.Success) response).detections();
            check(online.nextTime() >= clock + 3000, "Online requests start at least three seconds apart");
            long projectedAt = tracks.scene().timeMs();
            var projected = OnlineTracks.project(tracker, tracks.framesFrom(clock), detections);
            check(tracks.observeOnline(projectedAt, projected, Long.MAX_VALUE) == 2,
                    "Both delayed boxes align into the live scene");
            var objects = tracks.scene().objects();
            check(objects.size() == 3 && objects.get(0).object().label().equals("cup")
                    && objects.get(0).object().caption().equals("Red ceramic"),
                    "Alias attaches a caption and preserves the local name and identity");
            check(Math.abs(objects.get(2).object().box().centerX() - CALCULATOR.centerX() - 20f / 216) < .02f,
                    "The online-only box follows camera motion");
            names.updateTracked(tracks.scene(), null);
            var enriched = names.next("en", false);
            check(enriched != null && Words.noun(enriched.object, "en").equals("the calculator")
                    && enriched.object.caption().equals("Silver buttons"),
                    "An online-only object enters the speech queue with its localized name and caption");
            enriched.named = true;
            check(names.next("en", false) == null, "The overlapping alias is not spoken again");
            check(tracks.observeOnline(projectedAt, projected, SystemClock.elapsedRealtime() - 1) == 0,
                    "Expired results are discarded");
            tracker.frame(Mat.zeros(288, 216, CvType.CV_8UC1), projectedAt + 80);
            check(tracks.scene().objects().isEmpty(), "Tracking loss clears positions and captions");
            check(OnlineTracks.project(tracker, tracks.framesFrom(clock), detections).isEmpty(),
                    "An object that has left the scene cannot be inserted from an old snapshot");
            tracker.reset();
            tracker.frame(scene.clone(), projectedAt + 160);
            check(tracks.framesFrom(clock).isEmpty()
                    && tracks.observeOnline(projectedAt, projected, Long.MAX_VALUE) == 0,
                    "Pre-restart boxes have no frame history to align");

            server.close();
            try {
                HttpModel.onlineDetect(active, frame, new OnlineRequests.Upload(() -> true));
                throw new AssertionError("The adapter should fail when unavailable");
            } catch (IOException expected) {
                tracks.observeLocal(projectedAt + 160, List.of(cup(FIRST_CUP, 0)));
                check(tracks.scene().objects().size() == 1, "An adapter failure leaves local tracking available");
            }
        } finally {
            workers.shutdownNow();
            scene.release();
            snapshot.recycle();
        }
    }

    private enum ResponseAge { FRESH, BEFORE_RESPONSE, BEFORE_DELIVERY }

    private static void checkRequestOutcomes() throws Exception {
        String empty = "{\"detections\":[]}";
        String cup = "{\"detections\":[{\"label\":\"cup\",\"score\":0.9,\"box\":[0.1,0.2,0.3,0.4]}]}";
        var success = requestOutcome("200 OK", empty, true, ResponseAge.FRESH);
        check(success instanceof OnlineRequests.Success && ((OnlineRequests.Success) success).detections().isEmpty(),
                "An empty response from a reachable adapter is a success");
        var failure = requestOutcome("503 Service Unavailable", "{}", true, ResponseAge.FRESH);
        check(failure == OnlineRequests.Failure.INSTANCE, "An adapter error can be shown to the learner");
        var supersededFailure = requestOutcome("503 Service Unavailable", "{}", false, ResponseAge.FRESH);
        check(supersededFailure == null,
                "An earlier camera session's failure cannot change current status");
        var supersededSuccess = requestOutcome("200 OK", cup, false, ResponseAge.BEFORE_DELIVERY);
        check(supersededSuccess == null,
                "A queued success superseded by a settings change cannot update status or boxes");
        var expired = requestOutcome("200 OK", cup, true, ResponseAge.BEFORE_DELIVERY);
        check(expired == OnlineRequests.Expired.INSTANCE,
                "A late response in the active session signals unavailability without delivering expired boxes");
        var lateFailure = requestOutcome("503 Service Unavailable", "{}", true, ResponseAge.BEFORE_RESPONSE);
        check(lateFailure == OnlineRequests.Failure.INSTANCE,
                "A failure received by the worker after the frame expires still reflects active adapter health");
    }

    private static OnlineRequests.Result requestOutcome(String status, String body, boolean sameSession,
                                                        ResponseAge age) throws Exception {
        var workers = Executors.newSingleThreadExecutor();
        var dispatch = new LinkedBlockingQueue<Runnable>();
        var outcome = new CompletableFuture<OnlineRequests.Result>();
        var snapshot = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        long captureTime = 10_000L;
        long expiredTime = captureTime + OnlineTracks.MAX_AGE_MS + 1;
        var clock = new AtomicLong(captureTime);
        try (var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
             var online = new OnlineRequests(dispatch::add, clock::get, HttpModel::onlineDetect, () -> {},
                     TimeUnit.DAYS.toMillis(1), HttpURLConnection::disconnect)) {
            server.setSoTimeout(8000);
            String endpoint = "http://127.0.0.1:" + server.getLocalPort() + "/detect";
            var serve = workers.submit(() -> {
                try (var connection = server.accept()) {
                    connection.setSoTimeout(4000);
                    readRequest(new BufferedInputStream(connection.getInputStream()));
                    if (age == ResponseAge.BEFORE_RESPONSE) clock.set(expiredTime);
                    writeResponse(connection, status, body);
                }
                return null;
            });
            var frame = new Vision.Frame(snapshot, captureTime);
            check(online.offer(settings(Vision.ONLINE, endpoint, false, endpoint), frame, outcome::complete),
                    "Scoped consent admits a snapshot independently of generic HTTP consent");
            var complete = dispatch.poll(8, TimeUnit.SECONDS);
            serve.get(8, TimeUnit.SECONDS);
            check(complete != null, "The adapter's response is ready to deliver");
            if (!sameSession) online.reset();
            if (age == ResponseAge.BEFORE_DELIVERY) clock.set(expiredTime);
            complete.run();
            return outcome.getNow(null);
        } finally {
            workers.shutdownNow();
            snapshot.recycle();
        }
    }

    private static void checkRevocationBeforeBody() throws Exception {
        var workers = Executors.newSingleThreadExecutor();
        var dispatch = new LinkedBlockingQueue<Runnable>();
        var ready = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var outcome = new CompletableFuture<OnlineRequests.Result>();
        var discardedAtCommitment = new AtomicBoolean();
        long clock = 10_000L;
        var abortRequested = new CountDownLatch(1);
        var snapshot = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        try (var server = loopbackServer();
             var online = new OnlineRequests(dispatch::add, () -> clock, (settings, frame, upload) -> {
                 var result = HttpModel.onlineDetect(settings, frame, upload, () -> {
                     ready.countDown();
                     await(release);
                 });
                 discardedAtCommitment.set(result.isEmpty());
                 return result;
             }, () -> {}, TimeUnit.DAYS.toMillis(1), connection -> abortRequested.countDown())) {
            // The abort hook leaves the connection open so only the production commitment gate can skip the body.
            String endpoint = url(server);
            var received = workers.submit(() -> {
                try (var connection = server.accept()) {
                    connection.setSoTimeout(4000);
                    return new String(connection.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                }
            });
            var frame = new Vision.Frame(snapshot, clock);
            check(online.offer(settings(Vision.ONLINE, endpoint, false, endpoint), frame, outcome::complete),
                    "Admit an authorized snapshot for preparation");
            check(ready.await(4, TimeUnit.SECONDS), "Reach the actual transport commitment with the socket open");
            online.reset();
            check(abortRequested.await(4, TimeUnit.SECONDS), "Invalidation requests a transport abort");
            release.countDown();
            deliver(dispatch);
            check(discardedAtCommitment.get(), "The revoked token rejects the actual body commitment before I/O");
            check(!outcome.isDone(), "Invalidating the admitted token suppresses completion");
            String request = received.get(8, TimeUnit.SECONDS);
            int boundary = request.indexOf("\r\n\r\n");
            check(boundary < 0 || boundary + 4 == request.length(), "Revoked token sends no snapshot body");
        } finally {
            release.countDown();
            workers.shutdownNow();
            snapshot.recycle();
        }
    }

    private static void checkRetiredWorkerDoesNotBlockNewRoute() throws Exception {
        var servers = Executors.newFixedThreadPool(2);
        var dispatch = new LinkedBlockingQueue<Runnable>();
        var oldResponse = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var clock = new AtomicLong(10_000L);
        var oldOutcome = new CompletableFuture<OnlineRequests.Result>();
        var newOutcome = new CompletableFuture<OnlineRequests.Result>();
        var snapshot = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        try (var oldServer = loopbackServer(); var newServer = loopbackServer();
             var online = new OnlineRequests(dispatch::add, clock::get, (settings, frame, upload) -> {
                 if (!settings.onlineDetectionUrl().equals(url(oldServer))) {
                     return HttpModel.onlineDetect(settings, frame, upload);
                 }
                 try {
                     return HttpModel.onlineDetect(settings, frame, upload);
                 } finally {
                     // Keep the old worker occupied even if disconnect interrupts its read.
                     await(release);
                 }
             })) {
            var oldRoute = servers.submit(() -> {
                try (var connection = oldServer.accept()) {
                    connection.setSoTimeout(4000);
                    readRequest(new BufferedInputStream(connection.getInputStream()));
                    connection.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: 64\r\n\r\n{")
                            .getBytes(StandardCharsets.UTF_8));
                    connection.getOutputStream().flush();
                    oldResponse.countDown();
                    await(release);
                }
                return null;
            });
            var newRoute = servers.submit(() -> {
                try (var connection = newServer.accept()) {
                    connection.setSoTimeout(4000);
                    var request = readRequest(new BufferedInputStream(connection.getInputStream()));
                    writeResponse(connection, "200 OK", "{\"detections\":[]}");
                    return request.getString("model");
                }
            });
            String oldUrl = url(oldServer);
            String newUrl = url(newServer);
            var oldFrame = new Vision.Frame(snapshot, clock.get());
            check(online.offer(settings(Vision.ONLINE, oldUrl, false, oldUrl), oldFrame, oldOutcome::complete),
                    "Admit a request whose response never finishes");
            check(oldResponse.await(4, TimeUnit.SECONDS), "Old adapter has begun a response");
            online.reset();
            clock.incrementAndGet();
            var freshFrame = new Vision.Frame(snapshot, clock.get());
            check(online.offer(settings(Vision.ONLINE, newUrl, false, newUrl), freshFrame, newOutcome::complete),
                    "A new approved route is eligible immediately, including before the old cooldown ends");
            deliver(dispatch);
            check(newOutcome.getNow(null) instanceof OnlineRequests.Success && !oldOutcome.isDone()
                            && "gemini-3.1-flash-lite".equals(newRoute.get(1, TimeUnit.SECONDS)),
                    "The healthy destination finishes while the retired worker remains occupied");
            long nextRequest = online.nextTime();
            release.countDown();
            oldRoute.get(4, TimeUnit.SECONDS);
            deliver(dispatch);
            check(!oldOutcome.isDone() && online.nextTime() == nextRequest,
                    "The retired worker cannot overwrite status or pacing");
        } finally {
            release.countDown();
            servers.shutdownNow();
            snapshot.recycle();
        }
    }

    private static void checkSaturatedWorkersWakeOnReturn() throws Exception {
        var servers = Executors.newSingleThreadExecutor();
        var dispatch = new LinkedBlockingQueue<Runnable>();
        var firstEntered = new CountDownLatch(1);
        var secondEntered = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        var wakeups = new AtomicInteger();
        var clock = new AtomicLong(10_000L);
        var healthyOutcome = new CompletableFuture<OnlineRequests.Result>();
        var snapshot = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        try (var server = loopbackServer(); var online = new OnlineRequests(dispatch::add, clock::get,
                (settings, frame, upload) -> {
                    String endpoint = settings.onlineDetectionUrl();
                    if (endpoint.equals(url(server))) return HttpModel.onlineDetect(settings, frame, upload);
                    boolean first = endpoint.endsWith("/first");
                    (first ? firstEntered : secondEntered).countDown();
                    // No connection is attached yet, as during an uncancellable lookup.
                    await(first ? releaseFirst : releaseSecond);
                    return Optional.empty();
                }, wakeups::incrementAndGet, TimeUnit.DAYS.toMillis(1), HttpURLConnection::disconnect)) {
            var healthyRoute = servers.submit(() -> {
                try (var connection = server.accept()) {
                    connection.setSoTimeout(4000);
                    var request = readRequest(new BufferedInputStream(connection.getInputStream()));
                    writeResponse(connection, "200 OK", "{\"detections\":[]}");
                    return request.getString("model");
                }
            });
            String endpoint = url(server);
            String first = endpoint + "/first";
            String second = endpoint + "/second";
            var retired = new CompletableFuture<OnlineRequests.Result>();
            var frame = new Vision.Frame(snapshot, clock.get());
            check(online.offer(settings(Vision.ONLINE, first, false, first), frame, retired::complete),
                    "Admit the first route before it retires");
            check(firstEntered.await(4, TimeUnit.SECONDS), "The first worker is occupied");
            online.reset();
            check(online.offer(settings(Vision.ONLINE, second, false, second), frame, retired::complete),
                    "Admit the second route while the first worker retires");
            check(secondEntered.await(4, TimeUnit.SECONDS), "The second worker is occupied");
            online.reset();

            clock.addAndGet(10_000);
            var healthy = settings(Vision.ONLINE, endpoint, false, endpoint);
            var fresh = new Vision.Frame(snapshot, clock.get());
            check(online.waitingForWorker() && online.nextTime() == Long.MAX_VALUE && dispatch.isEmpty(),
                    "Two retired transports disable Online-only snapshot scheduling without a polling timer");
            check(!online.offer(healthy, fresh, healthyOutcome::complete) && !healthyRoute.isDone(),
                    "A locally captured frame cannot queue an upload behind both retired workers");

            releaseFirst.countDown();
            deliver(dispatch);
            check(wakeups.get() == 1 && !online.waitingForWorker() && online.nextTime() <= clock.get(),
                    "The first returning worker wakes frame scheduling immediately");
            check(online.offer(healthy, fresh, healthyOutcome::complete),
                    "The newly approved route uses the available worker");
            deliver(dispatch); // Ignore the retired request's queued completion.
            deliver(dispatch);
            check(healthyOutcome.getNow(null) instanceof OnlineRequests.Success && !retired.isDone()
                            && "gemini-3.1-flash-lite".equals(healthyRoute.get(1, TimeUnit.SECONDS)),
                    "The healthy endpoint succeeds while the other retired transport is still blocked");
            releaseSecond.countDown();
            deliver(dispatch);
            check(wakeups.get() == 1 && !retired.isDone(), "Another idle worker needs no extra camera wakeup");
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            servers.shutdownNow();
            snapshot.recycle();
        }
    }

    private static void checkActiveDeadlineAndRecovery() throws Exception {
        var dispatch = new LinkedBlockingQueue<Runnable>();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var clock = new AtomicLong(10_000L);
        var blocked = new AtomicReference<OnlineRequests.Upload>();
        var firstCallbacks = new AtomicInteger();
        var nextCallbacks = new AtomicInteger();
        var firstResult = new CompletableFuture<OnlineRequests.Result>();
        var nextResult = new CompletableFuture<OnlineRequests.Result>();
        var snapshot = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        try (var online = new OnlineRequests(dispatch::add, clock::get, (settings, frame, upload) -> {
            if (blocked.compareAndSet(null, upload)) {
                entered.countDown();
                await(release);
                check(!upload.commitBody(), "An attempt cannot commit its body after the active deadline");
                return Optional.empty();
            }
            check(upload.commitBody(), "A new attempt can commit");
            return Optional.of(List.of());
        }, () -> {}, 750, HttpURLConnection::disconnect)) {
            String endpoint = HttpModel.ONLINE_ENDPOINT;
            var settings = settings(Vision.ONLINE, endpoint, false, endpoint);
            check(online.offer(settings, new Vision.Frame(snapshot, clock.get()), result -> {
                firstCallbacks.incrementAndGet();
                firstResult.complete(result);
            }), "Admit the attempt before its deadline");
            check(entered.await(4, TimeUnit.SECONDS), "The first attempt is blocked in setup");
            deliver(dispatch);
            check(firstResult.getNow(null) == OnlineRequests.Failure.INSTANCE && blocked.get().cancelled()
                            && online.nextTime() == 13_000L,
                    "The active deadline reports failure while the worker remains blocked and preserves pacing");
            clock.set(13_000L);
            check(online.offer(settings, new Vision.Frame(snapshot, clock.get()), result -> {
                nextCallbacks.incrementAndGet();
                nextResult.complete(result);
            }), "Admission reopens when the cooldown ends");
            deliver(dispatch);
            check(nextResult.getNow(null) instanceof OnlineRequests.Success, "Online recovers before the retired worker returns");
            release.countDown();
            deliver(dispatch); // Run the posted completion from the retired worker before observing callback counts.
            check(firstCallbacks.get() == 1 && nextCallbacks.get() == 1,
                    "The deadline's retired worker cannot deliver another callback");
        } finally {
            release.countDown();
            snapshot.recycle();
        }
    }

    private static void checkPacingStartsBeforeSetup() throws Exception {
        var dispatch = new LinkedBlockingQueue<Runnable>();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var clock = new AtomicLong(10_000L);
        var outcome = new CompletableFuture<OnlineRequests.Result>();
        var snapshot = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888);
        try (var online = new OnlineRequests(dispatch::add, clock::get, (settings, frame, upload) -> {
            entered.countDown();
            await(release);
            check(upload.commitBody(), "Request continues to the body after delayed setup");
            return Optional.of(List.of());
        })) {
            String endpoint = HttpModel.ONLINE_ENDPOINT;
            var settings = settings(Vision.ONLINE, endpoint, false, endpoint);
            check(online.offer(settings, new Vision.Frame(snapshot, clock.get()), outcome::complete),
                    "Admit first attempt at the start of the pacing interval");
            check(entered.await(4, TimeUnit.SECONDS), "Enter setup on the worker");
            clock.set(12_500L);
            release.countDown();
            deliver(dispatch);
            check(outcome.getNow(null) instanceof OnlineRequests.Success && online.nextTime() == 13_000L,
                    "Slow setup does not move the next eligible time");
            clock.set(12_999L);
            check(!online.offer(settings, new Vision.Frame(snapshot, clock.get()), ignored -> {}),
                    "Reject another attempt before three seconds");
            clock.set(13_000L);
            check(online.offer(settings, new Vision.Frame(snapshot, clock.get()), ignored -> {}),
                    "Admit the next attempt at the three-second boundary");
            deliver(dispatch);
        } finally {
            release.countDown();
            snapshot.recycle();
        }
    }

    private static void deliver(LinkedBlockingQueue<Runnable> dispatch) throws InterruptedException {
        Runnable completion = dispatch.poll(8, TimeUnit.SECONDS);
        check(completion != null, "The worker queued its completion");
        completion.run();
    }

    private static void await(CountDownLatch latch) {
        try {
            check(latch.await(6, TimeUnit.SECONDS), "Release the controlled transport checkpoint");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static ServerSocket loopbackServer() throws IOException {
        var server = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
        server.setSoTimeout(8000);
        return server;
    }

    private static String url(ServerSocket server) {
        return "http://127.0.0.1:" + server.getLocalPort() + "/detect";
    }

    private static void writeResponse(Socket connection, String status, String body) throws IOException {
        byte[] response = body.getBytes(StandardCharsets.UTF_8);
        var output = connection.getOutputStream();
        output.write(("HTTP/1.1 " + status + "\r\nContent-Length: " + response.length + "\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8));
        output.write(response);
    }

    static JSONObject readRequest(BufferedInputStream input) throws Exception {
        int length = 0;
        var header = new ByteArrayOutputStream();
        for (int value; (value = input.read()) != -1;) {
            if (value == '\n') {
                String line = header.toString(StandardCharsets.UTF_8.name()).trim();
                if (line.isEmpty()) break;
                if (line.regionMatches(true, 0, "Content-Length:", 0, 15)) {
                    length = Integer.parseInt(line.substring(15).trim());
                }
                header.reset();
            } else {
                header.write(value);
            }
        }
        check(length > 0, "Adapter request has a body");
        return new JSONObject(new String(input.readNBytes(length), StandardCharsets.UTF_8));
    }

    private static Vision.Settings settings(String detector, String endpoint, boolean liveHttp, String consent) {
        return new Vision.Settings(detector, "Auto", Vision.OFF, .29f, "en", STANDALONE_ENDPOINT, endpoint, "", "", liveHttp, consent);
    }

    private static Mat pan(Mat scene, int offset) {
        var transform = new Mat(2, 3, CvType.CV_64F);
        var result = new Mat();
        try {
            transform.put(0, 0, 1, 0, offset, 0, 1, 0);
            Imgproc.warpAffine(scene, result, transform, scene.size());
            return result;
        } finally {
            transform.release();
        }
    }

    private static Vision.Detection cup(RectF box, int offset) {
        var shifted = new RectF(box);
        shifted.offset(offset / 216f, 0);
        return new Vision.Detection("cup", .9f, shifted, Map.of());
    }

    private static void check(boolean success, String message) {
        if (!success) throw new AssertionError(message);
    }
}
