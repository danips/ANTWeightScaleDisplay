package com.quantrity.antscaledisplay;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Owns one lifecycle-bound interactive Garmin history workflow and its notification. */
final class GarminHistoryDownloadCoordinator implements DefaultLifecycleObserver {
    private static final String TAG = "GarminHistoryDownload";
    private static final String CHANNEL_ID = "GC";
    private static final int NOTIFICATION_ID = 0;

    interface Listener {
        void onHistoryImported(String userUuid, ArrayList<Weight> candidates);
        void onHistoryDownloadFailed(String message);
    }

    private final Context context;
    private final WeakReference<Activity> activityRef;
    private volatile Listener listener;
    private final GarminHistoryImporter importer;
    private final SecurityProviderCoordinator securityProvider;
    private final ExecutorService executor;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final NotificationManager notificationManager;
    private final NotificationCompat.Builder notification;
    private final ProgressUpdateThrottler progressUpdates = new ProgressUpdateThrottler();

    private Future<?> task;
    private SecurityProviderCoordinator.Request providerRequest;
    private volatile boolean running;
    private volatile boolean closed;

    GarminHistoryDownloadCoordinator(Activity activity, Listener listener,
                                     SecurityProviderCoordinator securityProvider) {
        this(activity, listener, new GarminHistoryImporter(), securityProvider);
    }

    GarminHistoryDownloadCoordinator(Activity activity, Listener listener,
                                     GarminHistoryImporter importer,
                                     SecurityProviderCoordinator securityProvider) {
        context = activity.getApplicationContext();
        activityRef = new WeakReference<>(activity);
        this.listener = listener;
        this.importer = importer;
        this.securityProvider = securityProvider;
        executor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "garmin-history-download");
            thread.setDaemon(true);
            return thread;
        });
        notificationManager = (NotificationManager) context.getSystemService(
                Context.NOTIFICATION_SERVICE);
        createNotificationChannel();
        notification = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setContentTitle(context.getString(
                        R.string.history_fragment_download,
                        context.getString(R.string.edit_user_fragment_garmin_connect_category)))
                .setContentText(context.getString(R.string.history_fragment_download_in_progress))
                .setSmallIcon(R.drawable.ic_gc)
                .setLargeIcon(drawableToBitmap(context, R.drawable.ic_gc))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true);
    }

    private static Bitmap drawableToBitmap(Context context, int resourceId) {
        Drawable drawable = ContextCompat.getDrawable(context, resourceId);
        if (drawable == null) return null;
        int width = Math.max(1, drawable.getIntrinsicWidth());
        int height = Math.max(1, drawable.getIntrinsicHeight());
        Bitmap bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, width, height);
        drawable.draw(new Canvas(bitmap));
        return bitmap;
    }

    synchronized boolean start(User user, ArrayList<User> users, List<Weight> existing) {
        if (closed || running || user == null) return false;
        Activity activity = activityRef.get();
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return false;

        running = true;
        progressUpdates.reset();
        showProgress(0, 1);
        ArrayList<Weight> historySnapshot = new ArrayList<>(existing);
        providerRequest = securityProvider.request(new SecurityProviderCoordinator.Callback() {
            @Override public void onReady() {
                beginDownload(user, users, historySnapshot);
            }

            @Override public void onUnavailable() {
                fail(context.getString(R.string.garmin_security_provider_unavailable));
            }
        });
        return true;
    }

    private synchronized void beginDownload(User user, ArrayList<User> users,
                                            ArrayList<Weight> existing) {
        if (closed || !running) return;
        providerRequest = null;
        task = executor.submit(() -> download(user, users, existing));
    }

    boolean isRunning() {
        return running;
    }

    @Override
    public void onDestroy(@NonNull LifecycleOwner owner) {
        close();
        owner.getLifecycle().removeObserver(this);
    }

    synchronized void close() {
        if (closed) return;
        closed = true;
        running = false;
        if (providerRequest != null) providerRequest.cancel();
        providerRequest = null;
        if (task != null) task.cancel(true);
        executor.shutdownNow();
        mainHandler.removeCallbacksAndMessages(null);
        listener = null;
        cancelNotification();
    }

    private void download(User user, ArrayList<User> users, ArrayList<Weight> existing) {
        try {
            Activity activity = activityRef.get();
            if (closed || activity == null || activity.isFinishing() || activity.isDestroyed()) {
                running = false;
                return;
            }
            GarminForegroundSession garmin = new GarminForegroundSession(user, users, activity);
            GarminAuthenticator.SignInReport signIn = garmin.signInDetailed();
            if (!signIn.isSuccess()) {
                if (!Thread.currentThread().isInterrupted()) {
                    fail(GarminAuthenticationMessages.failure(context, signIn));
                }
                return;
            }

            String json = garmin.downloadHistory();
            if (json == null || Thread.currentThread().isInterrupted()) {
                if (!Thread.currentThread().isInterrupted()) fail(downloadFailureMessage());
                return;
            }
            GarminHistoryImporter.Result result = importer.importHistory(
                    json, user, existing, this::showProgress);
            if (closed || Thread.currentThread().isInterrupted()) return;
            cancelNotification();
            mainHandler.post(() -> deliver(user.uuid, result));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            running = false;
        } catch (Exception exception) {
            Log.e(TAG, "Unable to download Garmin history", exception);
            if (!closed) fail(downloadFailureMessage());
            else running = false;
        }
    }

    private void deliver(String userUuid, GarminHistoryImporter.Result result) {
        running = false;
        if (closed) return;
        Listener currentListener = listener;
        if (currentListener != null) {
            currentListener.onHistoryImported(userUuid, result.candidates);
        }
    }

    private void fail(String message) {
        showFailure(message);
        mainHandler.post(() -> {
            running = false;
            if (closed) return;
            Listener currentListener = listener;
            if (currentListener != null) currentListener.onHistoryDownloadFailed(message);
        });
    }

    private String downloadFailureMessage() {
        String operation = context.getString(
                R.string.history_fragment_download,
                context.getString(R.string.edit_user_fragment_garmin_connect_category));
        return context.getString(R.string.weight_process_msg_problem_while, operation);
    }

    private void showProgress(int completed, int total) {
        if (closed || !canPostNotifications()
                || !progressUpdates.shouldReport(completed, total)) return;
        notification.setContentText(context.getString(R.string.history_fragment_download_in_progress))
                .setProgress(Math.max(total, 1), Math.max(completed, 0), false);
        notifySafely();
    }

    private void showFailure(String message) {
        if (closed || !canPostNotifications()) return;
        notification.setContentText(message).setProgress(0, 0, false);
        notifySafely();
    }

    private void notifySafely() {
        try {
            if (notificationManager != null) {
                notificationManager.notify(NOTIFICATION_ID, notification.build());
            }
        } catch (SecurityException exception) {
            Log.w(TAG, "Notification permission was not granted", exception);
        }
    }

    private void cancelNotification() {
        if (notificationManager != null) notificationManager.cancel(NOTIFICATION_ID);
    }

    private boolean canPostNotifications() {
        return Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
    }

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT < 26 || notificationManager == null) return;
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.edit_user_fragment_garmin_connect_category),
                NotificationManager.IMPORTANCE_LOW);
        notificationManager.createNotificationChannel(channel);
    }

}
