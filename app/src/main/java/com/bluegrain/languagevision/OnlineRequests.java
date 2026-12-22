package com.bluegrain.languagevision;

import android.os.SystemClock;
import android.util.Log;

import java.net.HttpURLConnection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Admits snapshots on the camera's UI callback without queuing frames behind a busy transport.
 * The activity owns admission and reset on the UI thread. Worker completions are dispatched there
 * as well so a scene reset and its status updates are ordered with result delivery.
 */
final class OnlineRequests implements AutoCloseable {
    sealed interface Result permits Success, Failure, Expired {}
    record Success(List<Vision.Detection> detections) implements Result {}
    enum Failure implements Result { INSTANCE }
    enum Expired implements Result { INSTANCE }

    interface SnapshotSender {
        Optional<List<Vision.Detection>> send(Vision.Settings settings, Vision.Frame frame, Upload upload) throws Exception;
    }

    static final class Upload {
        private final BooleanSupplier fresh;
        private HttpURLConnection connection;
        private boolean cancelled;
        private boolean bodyCommitted;

        Upload(BooleanSupplier fresh) {
            this.fresh = fresh;
        }

        synchronized boolean canPrepare() {
            return !cancelled && fresh.getAsBoolean();
        }

        synchronized boolean attach(HttpURLConnection request) {
            if (!canPrepare()) return false;
            connection = request;
            return true;
        }

        synchronized boolean commitBody() {
            if (!canPrepare() || bodyCommitted) return false;
            // Commitment and cancellation share this lock. I/O runs outside it.
            bodyCommitted = true;
            return true;
        }

        synchronized boolean cancelled() {
            return cancelled;
        }

        synchronized HttpURLConnection cancel() {
            if (cancelled) return null;
            cancelled = true;
            return connection;
        }
    }

    private static final long INTERVAL_MS = 3000;
    private static final long REQUEST_DEADLINE_MS = 8000;
    private static final int MAX_UPLOAD_WORKERS = 2;
    // Count each admitted frame until its worker returns, including retired transports.
    private final ThreadPoolExecutor network = new ThreadPoolExecutor(MAX_UPLOAD_WORKERS, MAX_UPLOAD_WORKERS,
            30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(MAX_UPLOAD_WORKERS));
    private final ThreadPoolExecutor disconnects = new ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS,
            new SynchronousQueue<>(), new ThreadPoolExecutor.DiscardPolicy());
    private final ScheduledThreadPoolExecutor deadlines = new ScheduledThreadPoolExecutor(1);
    private final Executor dispatch;
    private final LongSupplier clock;
    private final SnapshotSender sender;
    private final Runnable workerAvailable;
    private final long requestDeadlineMs;
    private final Consumer<HttpURLConnection> abortConnection;
    private int occupiedWorkers;
    private Upload active;
    private ScheduledFuture<?> deadline;
    private long nextRequest;
    private boolean closed;

    OnlineRequests(Executor dispatch) {
        this(dispatch, () -> {});
    }

    OnlineRequests(Executor dispatch, Runnable workerAvailable) {
        this(dispatch, SystemClock::elapsedRealtime, HttpModel::onlineDetect, workerAvailable,
                REQUEST_DEADLINE_MS, HttpURLConnection::disconnect);
    }

    OnlineRequests(Executor dispatch, LongSupplier clock, SnapshotSender sender) {
        this(dispatch, clock, sender, () -> {}, REQUEST_DEADLINE_MS, HttpURLConnection::disconnect);
    }

    OnlineRequests(Executor dispatch, LongSupplier clock, SnapshotSender sender, Runnable workerAvailable,
                   long requestDeadlineMs, Consumer<HttpURLConnection> abortConnection) {
        this.dispatch = dispatch;
        this.clock = clock;
        this.sender = sender;
        this.workerAvailable = workerAvailable;
        this.requestDeadlineMs = requestDeadlineMs;
        this.abortConnection = abortConnection;
        network.allowCoreThreadTimeOut(true);
        deadlines.setRemoveOnCancelPolicy(true);
    }

    synchronized boolean waitingForWorker() {
        return active == null && occupiedWorkers == MAX_UPLOAD_WORKERS;
    }

    synchronized long nextTime() {
        return closed || active != null || waitingForWorker() ? Long.MAX_VALUE : nextRequest;
    }

    synchronized boolean offer(Vision.Settings settings, Vision.Frame frame, Consumer<Result> completed) {
        long now = clock.getAsLong();
        if (now < nextTime() || !fresh(frame) || !HttpModel.canUploadOnline(settings)) return false;

        var upload = new Upload(() -> fresh(frame));
        active = upload;
        occupiedWorkers++;
        network.execute(() -> send(settings, frame, upload, completed));
        deadline = deadlines.schedule(() -> timeOut(upload, frame, completed), requestDeadlineMs, TimeUnit.MILLISECONDS);
        return true;
    }

    private void send(Vision.Settings settings, Vision.Frame frame, Upload upload, Consumer<Result> completed) {
        Result result;
        try {
            synchronized (this) {
                if (active != upload) return;
                nextRequest = clock.getAsLong() + INTERVAL_MS;
            }
            result = sender.send(settings, frame, upload).<Result>map(Success::new).orElse(Expired.INSTANCE);
        } catch (Exception failure) {
            if (!upload.cancelled()) Log.w("OnlineVision", "Detection adapter request failed", failure);
            result = Failure.INSTANCE;
        } finally {
            releaseWorker();
        }
        Result outcome = result;
        dispatch.execute(() -> complete(upload, frame, outcome, completed));
    }

    private void releaseWorker() {
        boolean wakeCamera;
        synchronized (this) {
            wakeCamera = !closed && waitingForWorker();
            occupiedWorkers--;
        }
        if (wakeCamera) dispatch.execute(workerAvailable);
    }

    private void timeOut(Upload upload, Vision.Frame frame, Consumer<Result> completed) {
        synchronized (this) {
            if (active != upload) return;
            disconnectInBackground(upload.cancel());
        }
        dispatch.execute(() -> complete(upload, frame, Failure.INSTANCE, completed));
    }

    private void complete(Upload upload, Vision.Frame frame, Result outcome, Consumer<Result> completed) {
        synchronized (this) {
            // Only the active token owns admission, pacing and status. Retired completions are silent.
            if (active != upload) return;
            deadline.cancel(false);
            deadline = null;
            active = null;
        }
        if (upload.cancelled() || outcome == Failure.INSTANCE) {
            completed.accept(Failure.INSTANCE);
        } else {
            completed.accept(fresh(frame) ? outcome : Expired.INSTANCE);
        }
    }

    synchronized void reset() {
        nextRequest = 0;
        if (active == null) return;
        disconnectInBackground(active.cancel());
        active = null;
        deadline.cancel(false);
        deadline = null;
    }

    private void disconnectInBackground(HttpURLConnection connection) {
        if (connection != null) disconnects.execute(() -> abortConnection.accept(connection));
    }

    private boolean fresh(Vision.Frame frame) {
        return clock.getAsLong() - frame.timeMs() <= OnlineTracks.MAX_AGE_MS;
    }

    @Override
    public synchronized void close() {
        closed = true;
        reset();
        deadlines.shutdownNow();
        network.shutdownNow();
        disconnects.shutdown();
    }
}
