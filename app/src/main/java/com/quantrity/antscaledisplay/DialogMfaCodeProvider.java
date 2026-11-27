package com.quantrity.antscaledisplay;

import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.text.InputType;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;

import androidx.activity.ComponentActivity;
import androidx.annotation.NonNull;
import androidx.annotation.WorkerThread;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import java.lang.ref.WeakReference;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

/** Activity-backed MFA UI adapter; authentication itself has no Android UI dependency. */
final class DialogMfaCodeProvider implements MfaCodeProvider {
    private final WeakReference<ComponentActivity> activityRef;

    DialogMfaCodeProvider(ComponentActivity activity) {
        activityRef = new WeakReference<>(activity);
    }

    @Override
    @WorkerThread
    public String requestCode() throws InterruptedException {
        ComponentActivity activity = activityRef.get();
        if (activity == null) return null;
        Prompt prompt = new Prompt(activity);
        activity.runOnUiThread(prompt::show);
        try {
            prompt.finished.await();
            return prompt.code;
        } catch (InterruptedException exception) {
            prompt.complete(null);
            throw exception;
        } finally {
            activity.runOnUiThread(prompt::closeUi);
        }
    }

    private static final class Prompt implements DefaultLifecycleObserver {
        private final ComponentActivity activity;
        private final long startedAt = System.currentTimeMillis();
        private final AtomicBoolean completed = new AtomicBoolean();
        private final CountDownLatch finished = new CountDownLatch(1);
        private String code;
        private AlertDialog dialog;
        private NotificationRepository.MfaRequest notificationRequest;

        Prompt(ComponentActivity activity) {
            this.activity = activity;
        }

        void show() {
            if (completed.get() || activity.isFinishing() || activity.isDestroyed()) {
                complete(null);
                return;
            }
            activity.getLifecycle().addObserver(this);
            if (notificationAccessEnabled(activity)) {
                showInput();
            } else {
                dialog = new AlertDialog.Builder(activity)
                        .setTitle(R.string.auth_notification_permission_title)
                        .setMessage(R.string.auth_notification_permission_message)
                        .setPositiveButton(R.string.auth_notification_permission_enable,
                                (ignored, which) -> {
                                    if (!completed.get()) openNotificationSettings(activity);
                                })
                        .setNegativeButton(R.string.auth_notification_permission_skip, null)
                        .setOnDismissListener(ignored -> showInput())
                        .create();
                showDialog();
            }
        }

        private void showInput() {
            if (completed.get() || activity.isFinishing() || activity.isDestroyed()) {
                complete(null);
                return;
            }
            EditText input = new EditText(activity);
            input.setInputType(InputType.TYPE_CLASS_NUMBER);
            input.setHint(R.string.auth_garmin_verification_hint);
            dialog = new AlertDialog.Builder(activity)
                    .setTitle(R.string.auth_garmin_verification_title)
                    .setView(input)
                    .setMessage(R.string.auth_garmin_verification_message)
                    .setPositiveButton(R.string.auth_garmin_verification_submit,
                            (ignored, id) -> complete(input.getText().toString()))
                    .setNegativeButton(R.string.auth_garmin_verification_cancel,
                            (ignored, id) -> complete(null))
                    .create();
            dialog.setOnDismissListener(ignored -> {
                closeNotificationRequest();
                complete(null);
            });
            dialog.setOnShowListener(ignored -> {
                if (completed.get()) return;
                notificationRequest = NotificationRepository.getInstance().registerMfaRequest(
                        startedAt, value -> activity.runOnUiThread(() -> {
                            if (complete(value)) closeUi();
                        }));
                input.requestFocus();
                InputMethodManager keyboard = activity.getSystemService(InputMethodManager.class);
                if (keyboard != null) keyboard.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
            });
            showDialog();
            Window window = dialog == null ? null : dialog.getWindow();
            if (window != null) {
                window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
            }
        }

        private void showDialog() {
            try {
                dialog.show();
            } catch (WindowManager.BadTokenException exception) {
                complete(null);
                closeUi();
            }
        }

        boolean complete(String value) {
            if (!completed.compareAndSet(false, true)) return false;
            code = value;
            finished.countDown();
            return true;
        }

        @Override public void onDestroy(@NonNull LifecycleOwner owner) {
            complete(null);
            closeUi();
        }

        void closeUi() {
            activity.getLifecycle().removeObserver(this);
            closeNotificationRequest();
            AlertDialog current = dialog;
            dialog = null;
            if (current != null) current.dismiss();
        }

        private void closeNotificationRequest() {
            if (notificationRequest == null) return;
            notificationRequest.close();
            notificationRequest = null;
        }
    }

    private static boolean notificationAccessEnabled(Context context) {
        String enabled = Settings.Secure.getString(context.getContentResolver(),
                "enabled_notification_listeners");
        if (enabled == null || enabled.isEmpty()) return false;
        for (String name : enabled.split(":")) {
            ComponentName component = ComponentName.unflattenFromString(name);
            if (component != null && context.getPackageName().equals(component.getPackageName())) {
                return true;
            }
        }
        return false;
    }

    private static void openNotificationSettings(ComponentActivity activity) {
        Intent intent;
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS);
            ComponentName component = new ComponentName(activity, NotificationListener.class);
            intent.putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    component.flattenToString());
        } else {
            intent = new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS);
        }
        activity.startActivity(intent);
    }
}
