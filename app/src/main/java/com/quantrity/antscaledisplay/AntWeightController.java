package com.quantrity.antscaledisplay;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.RemoteException;

import com.dsi.ant.IAnt_6;

import java.lang.ref.WeakReference;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Coordinates the pure ANT session, Android service client, persistence, and UI events. */
final class AntWeightController implements AntServiceClient.Listener {
    private static final byte CHANNEL = 0;
    private static final byte CHANNEL_TYPE = 0;
    private static final byte NETWORK = 1;
    private static final byte FREQUENCY = 0x39;
    private static final int PERIOD = 8192;
    private static final int DEVICE_NUMBER = 0;
    private static final byte DEVICE_TYPE = 0x77;
    private static final byte TX_TYPE = 0;

    private final Context context;
    private WeakReference<AntWeightListener> listenerRef;
    private final AntServiceClient service;
    private final ScheduledExecutorService scheduler =
            Executors.newSingleThreadScheduledExecutor();
    private AntWeightSession session;
    private IAnt_6 receiver;
    private ScheduledFuture<?> timeout;
    private boolean profileSent;
    private boolean compositionUnavailable;
    private boolean finished;
    private boolean saved;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final CompletionDelivery completionDelivery = new CompletionDelivery();
    private AntWeightSession.Progress currentProgress;

    Weight weight = new Weight();
    User user;

    AntWeightController(Context context, AntWeightListener listener) {
        this.context = context.getApplicationContext();
        listenerRef = new WeakReference<>(listener);
        service = new AntServiceClient(this.context, this);
    }

    void setProfile(User user) { this.user = user; }
    synchronized void attachListener(AntWeightListener listener) {
        listenerRef = new WeakReference<>(listener);
        if (session != null && session.deviceInfo().hasAnyInfo()) {
            listener.onAntDeviceInfo(session.deviceInfo());
        }
        deliverCompletion();
    }
    synchronized void detachListener(AntWeightListener listener) {
        if (listenerRef.get() == listener) listenerRef.clear();
    }
    boolean isRunning() { return session != null && !finished; }
    boolean hasDisplayableWeight() { return weight != null && weight.weight != -1; }
    synchronized boolean hasSavedWeight() { return saved; }
    synchronized boolean completionDelivered() { return completionDelivery.wasClaimed(); }
    AntWeightSession.Progress progress() { return currentProgress; }

    synchronized void start() {
        if (finished || session != null || user == null) return;
        session = new AntWeightSession(user);
        weight = session.weight();
        schedule(5, () -> {
            if (session != null && session.state() == AntWeightSession.State.STARTING
                    && !service.antPermissionsGranted()) {
                fail(AntWeightSession.Failure.PERMISSION, null);
            } else {
                fail(AntWeightSession.Failure.SEARCH_TIMEOUT, null);
            }
        });
        if (!service.start()) fail(AntWeightSession.Failure.BIND, null);
    }

    synchronized void cancel() { fail(AntWeightSession.Failure.CANCELLED, null); }
    void registerReceivers() { service.registerReceivers(); }
    void unregisterReceivers() { service.unregisterReceivers(); }
    AntWeightSession.State state() {
        return session == null ? AntWeightSession.State.IDLE : session.state();
    }
    synchronized AntDeviceInfo deviceInfo() {
        return session == null ? new AntDeviceInfo() : session.deviceInfo();
    }

    @Override
    public synchronized void onAntServiceConnected(IAnt_6 receiver) {
        if (finished) return;
        this.receiver = receiver;
        try {
            if (!receiver.claimInterface()) {
                fail(AntWeightSession.Failure.CONFIGURATION, "claimInterface");
                return;
            }
            if (!receiver.isEnabled() && !receiver.enable()) {
                fail(AntWeightSession.Failure.CONFIGURATION, "enable");
                return;
            }
            notifyProgress(AntWeightSession.Progress.SEARCHING);
            session.start();
            try {
                receiver.ANTResetSystem();
            } catch (Exception ignored) {
                // The legacy ANT service throws after a successful reset.
            }
        } catch (RemoteException exception) {
            fail(AntWeightSession.Failure.CONFIGURATION, "enable/reset");
        }
    }

    @Override public void onAntServiceDisconnected() {
        fail(AntWeightSession.Failure.DISCONNECTED, null);
    }
    @Override public void onAntBindFailed() { fail(AntWeightSession.Failure.BIND, null); }

    @Override
    public synchronized void onAntMessage(byte[] message) {
        if (finished || session == null) return;
        execute(session.onMessage(message));
        if (AntMessageParser.isCommonDataPage(message)) notifyDeviceInfo();
    }

    private void execute(AntWeightSession.Action action) {
        try {
            switch (action.type) {
                case ASSIGN_CHANNEL:
                    require(receiver.ANTAssignChannel(CHANNEL, CHANNEL_TYPE, NETWORK),
                            "ANTAssignChannel");
                    require(receiver.ANTDisableEventBuffering(), "ANTDisableEventBuffering");
                    break;
                case SET_POWER:
                    require(receiver.ANTSetChannelTxPower(CHANNEL, (byte) 4),
                            "ANTSetChannelTxPower");
                    break;
                case SET_FREQUENCY:
                    require(receiver.ANTSetChannelRFFreq(CHANNEL, FREQUENCY),
                            "ANTSetChannelRFFreq");
                    break;
                case SET_PERIOD:
                    require(receiver.ANTSetChannelPeriod(CHANNEL, PERIOD), "ANTSetChannelPeriod");
                    break;
                case SET_ID:
                    require(receiver.ANTSetChannelId(CHANNEL, DEVICE_NUMBER, DEVICE_TYPE, TX_TYPE),
                            "ANTSetChannelId");
                    break;
                case SET_SEARCH_TIMEOUT:
                    require(receiver.ANTSetChannelSearchTimeout(CHANNEL, (byte) 10),
                            "ANTSetChannelSearchTimeout");
                    break;
                case OPEN_CHANNEL:
                    require(receiver.ANTTxMessage(new byte[]{0x01, 0x4b, 0x00}),
                            "ANTOpenChannel");
                    break;
                case SEARCH_STARTED:
                    schedule(10, () -> fail(AntWeightSession.Failure.SEARCH_TIMEOUT, null));
                    break;
                case SEND_PROFILE:
                    require(receiver.ANTTxMessage(session.profilePage(System.currentTimeMillis())), "ANTTxMessage");
                    if (!profileSent) {
                        cancelTimeout();
                        profileSent = true;
                        notifyProgress(AntWeightSession.Progress.FOUND);
                        schedule(25, () -> fail(AntWeightSession.Failure.WEIGHT_TIMEOUT, null));
                    } else {
                        notifyProgress(AntWeightSession.Progress.WAITING);
                    }
                    break;
                case MEASUREMENT_STARTED:
                    schedule(60, () -> fail(
                            AntWeightSession.Failure.MEASUREMENT_TIMEOUT, null));
                    break;
                case COMPLETE:
                    succeed();
                    break;
                case COMPLETE_WEIGHT_ONLY:
                    compositionUnavailable = true;
                    succeed();
                    break;
                case FAIL:
                    fail(action.failure, action.detail);
                    break;
                default:
                    break;
            }
        } catch (RemoteException | CommandFailedException exception) {
            fail(AntWeightSession.Failure.CONFIGURATION, action.type.name());
        }
    }

    private void require(boolean success, String operation) {
        if (!success) throw new CommandFailedException(operation);
    }

    private synchronized void succeed() {
        if (finished || !session.hasCompleteMeasurement()) return;
        Weight result = session.weight();
        int age = user.ageAt(result.date);
        if (result.percentFat == -1 && !compositionUnavailable) {
            result.percentFat = 1.2 * (result.weight / Math.pow(user.heightCentimeters() / 100.0, 2))
                    + 0.23 * age - (user.isMale ? 10.8 : 0) - 5.4;
        }
        result.activityLevel = user.activity_level + (user.isLifetimeAthlete ? 0x10 : 0);
        result.uuid = user.uuid;
        result.age = age;
        result.isMale = user.isMale;
        result.height = user.heightCentimeters();
        finished = true;
        cleanup();
        AppRepository.get(context).upsertWeight(result, null, this::onMeasurementPersisted);
    }

    private synchronized void onMeasurementPersisted(RepositoryResult<Void> result) {
        if (result.isSuccess()) {
            saved = true;
            completionDelivery.retain(listener -> listener.onAntSuccess(weight, user, compositionUnavailable));
        } else {
            weight = new Weight();
            completionDelivery.retain(listener -> listener.onAntPersistenceFailure(result.message));
        }
        dispatchCompletion();
    }

    private void dispatchCompletion() {
        if (Looper.myLooper() == Looper.getMainLooper()) deliverCompletion();
        else mainHandler.post(this::deliverCompletion);
    }

    private synchronized void deliverCompletion() {
        completionDelivery.deliverTo(listenerRef.get());
    }

    private synchronized void notifyDeviceInfo() {
        AntWeightListener listener = listenerRef.get();
        if (listener != null && session != null) listener.onAntDeviceInfo(session.deviceInfo());
    }

    private synchronized void fail(AntWeightSession.Failure failure, String detail) {
        if (finished) return;
        finished = true;
        weight = new Weight();
        if (session != null) session.finish();
        cleanup();
        completionDelivery.retain(listener -> listener.onAntFailure(failure, detail));
        dispatchCompletion();
    }

    private void cleanup() {
        cancelTimeout();
        service.stop();
        scheduler.shutdownNow();
        receiver = null;
    }

    private void schedule(long seconds, Runnable task) {
        cancelTimeout();
        timeout = scheduler.schedule(task, seconds, TimeUnit.SECONDS);
    }

    private void cancelTimeout() {
        if (timeout != null) timeout.cancel(false);
        timeout = null;
    }

    private void notifyProgress(AntWeightSession.Progress progress) {
        currentProgress = progress;
        AntWeightListener listener = listenerRef.get();
        if (listener != null) listener.onAntProgress(progress);
    }

    interface Completion {
        void deliver(AntWeightListener listener);
    }

    static final class CompletionDelivery {
        private Completion pending;
        private boolean delivered;

        void retain(Completion result) {
            if (pending == null && !delivered) pending = result;
        }

        void deliverTo(AntWeightListener listener) {
            if (listener == null || pending == null) return;
            Completion result = pending;
            pending = null;
            delivered = true;
            result.deliver(listener);
        }

        boolean wasClaimed() { return delivered; }
    }

    private static final class CommandFailedException extends RuntimeException {
        CommandFailedException(String operation) { super(operation); }
    }
}
