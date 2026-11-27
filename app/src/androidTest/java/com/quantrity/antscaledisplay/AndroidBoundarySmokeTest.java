package com.quantrity.antscaledisplay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.app.Notification;
import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.FeatureInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Color;
import android.net.Uri;
import android.os.StrictMode;
import android.security.NetworkSecurityPolicy;
import android.view.LayoutInflater;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.FrameLayout;
import android.widget.ArrayAdapter;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.core.app.NotificationCompat;
import androidx.core.view.GravityCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public class AndroidBoundarySmokeTest {
    @Test
    public void everyDrawerDestinationKeepsItsTitleAndCheckedRowAcrossRecreation()
            throws Exception {
        AppRepository repository = AppRepository.get(ApplicationProvider.getApplicationContext());
        assertTrue(repository.reloadState().isSuccess());
        awaitMutation(callback -> repository.upsertUser(user("drawer-qa-profile"), callback));

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            for (NavigationDestination destination : NavigationDestination.values()) {
                scenario.onActivity(activity -> {
                    DrawerLayout drawer = activity.findViewById(R.id.drawer_layout);
                    drawer.openDrawer(GravityCompat.START, false);
                    assertTrue(drawer.isDrawerOpen(GravityCompat.START));
                    assertTrue(activity.findViewById(destination.viewId).performClick());
                    assertDestination(activity, destination);
                });
                scenario.moveToState(Lifecycle.State.CREATED);
                scenario.moveToState(Lifecycle.State.RESUMED);
                scenario.recreate();
                scenario.onActivity(activity -> assertDestination(activity, destination));
            }
        }
    }

    private static void assertDestination(MainActivity activity, NavigationDestination expected) {
        activity.getSupportFragmentManager().executePendingTransactions();
        Fragment current = activity.getSupportFragmentManager().findFragmentById(R.id.content_frame);
        assertTrue(expected.name(), expected.matches(current));
        assertEquals(expected.name(), activity.getString(expected.titleResource),
                activity.getSupportActionBar().getTitle());
        for (NavigationDestination destination : NavigationDestination.values()) {
            CheckedTextView row = activity.findViewById(destination.viewId);
            assertNotNull(row.getCompoundDrawablesRelative()[0]);
            AccessibilityNodeInfo info = row.createAccessibilityNodeInfo();
            assertTrue(info.isCheckable());
            assertEquals(destination == expected, info.isChecked());
        }
    }

    @Test
    public void graphRendersHistoryAndMigratesSelectionsAcrossRecreation() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AppRepository repository = AppRepository.get(context);
        assertTrue(repository.reloadState().isSuccess());
        User owner = user("graph-qa-profile");
        awaitMutation(callback -> repository.upsertUser(owner, callback));
        Weight measurement = new Weight();
        measurement.uuid = owner.uuid;
        measurement.date = System.currentTimeMillis();
        measurement.weight = 75;
        measurement.muscleMass = 32;
        awaitMutation(callback -> repository.upsertWeight(measurement, null, callback));
        SharedPreferences preferences = context.getSharedPreferences(
                context.getPackageName() + "_preferences", Context.MODE_PRIVATE);
        String metricKey = "selected_graph_measurement";
        String periodKey = "selected_graph_period";
        preferences.edit().putInt(metricKey, Metric.MUSCLEMASS.getGraphId())
                .putInt(periodKey, GraphPeriod.MONTH.menuId).apply();

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.findViewById(R.id.nav_graphs).performClick();
                assertGraphRenders(activity);
            });
            assertEquals(Metric.MUSCLEMASS.name(), preferences.getString(metricKey, null));
            assertEquals(GraphPeriod.MONTH.name(), preferences.getString(periodKey, null));
            scenario.recreate();
            scenario.onActivity(AndroidBoundarySmokeTest::assertGraphRenders);
        } finally {
            preferences.edit().remove(metricKey).remove(periodKey).apply();
        }
    }

    private static void assertGraphRenders(MainActivity activity) {
        activity.getSupportFragmentManager().executePendingTransactions();
        android.view.ViewGroup graph = activity.findViewById(R.id.graph);
        assertNotNull(graph);
        assertEquals(1, graph.getChildCount());
    }

    @Test
    public void representativeLocalesResolveTranslatedNavigationLabels() {
        Context context = ApplicationProvider.getApplicationContext();
        String[] languages = {"en", "ar", "pt-PT", "ja"};
        String[] labels = {"Users", "المستخدمين", "Usuários", "ユーザー"};
        for (int index = 0; index < languages.length; index++) {
            Configuration configuration = new Configuration(context.getResources().getConfiguration());
            configuration.setLocale(Locale.forLanguageTag(languages[index]));
            Context localized = context.createConfigurationContext(configuration);
            assertEquals(labels[index], localized.getString(R.string.lateral_menu_option_users));
            assertEquals(index == 1 ? View.LAYOUT_DIRECTION_RTL : View.LAYOUT_DIRECTION_LTR,
                    localized.getResources().getConfiguration().getLayoutDirection());
        }
    }

    @Test
    public void editableUserAndGoalFieldsHaveExactlyOneProgrammaticLabel() {
        Context context = ApplicationProvider.getApplicationContext();
        LayoutInflater inflater = LayoutInflater.from(context);
        View goal = inflater.inflate(R.layout.fragment_edit_goal, null, false);
        View user = inflater.inflate(R.layout.fragment_edit_user, null, false);

        assertLabelFor(goal, R.id.tv_startdate, R.id.et_start_date);
        assertLabelFor(goal, R.id.tv_enddate, R.id.et_end_date);
        assertLabelFor(goal, R.id.tv_startValue, R.id.et_startValue00);
        assertLabelFor(goal, R.id.tv_startValue10, R.id.et_startValue10);
        assertLabelFor(goal, R.id.tv_startValue20, R.id.et_startValue20);
        assertLabelFor(goal, R.id.tv_startValue21, R.id.et_startValue21);
        assertLabelFor(goal, R.id.tv_endValue, R.id.et_endValue00);
        assertLabelFor(goal, R.id.tv_endValue10, R.id.et_endValue10);
        assertLabelFor(goal, R.id.tv_endValue20, R.id.et_endValue20);
        assertLabelFor(goal, R.id.tv_endValue21, R.id.et_endValue21);
        assertLabelFor(user, R.id.tv_name, R.id.et_name);
        assertLabelFor(user, R.id.tv_birthdate, R.id.et_birthdate);
    }

    @Test
    public void collapsedHistoryRowDefersAndExpansionPayloadBindsDetails() {
        Context context = ApplicationProvider.getApplicationContext();
        User user = user("history-expansion-user");
        user.birthdate = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(365 * 30L);
        Weight weight = new Weight();
        weight.uuid = user.uuid;
        weight.date = System.currentTimeMillis();
        weight.weight = 75;
        weight.height = 180;
        weight.boneMass = 3.2;
        HistoryAdapter adapter = new HistoryAdapter(
                new ArrayList<>(Collections.singletonList(weight)), context, user,
                new HistoryFragment());
        FrameLayout parent = new FrameLayout(context);
        HistoryAdapter.ViewHolder holder = adapter.onCreateViewHolder(parent, 0);
        holder.boneMassTV.setText("detail-not-bound");

        adapter.onBindViewHolder(holder, 0);

        assertEquals(View.GONE, holder.detailsContainer.getVisibility());
        assertEquals("detail-not-bound", holder.boneMassTV.getText().toString());
        holder.weightTV.setText("header-not-rebound");

        adapter.toggleExpanded(0);
        adapter.onBindViewHolder(holder, 0,
                Collections.singletonList(HistoryAdapter.EXPANSION_PAYLOAD));

        assertEquals(View.VISIBLE, holder.detailsContainer.getVisibility());
        assertEquals("header-not-rebound", holder.weightTV.getText().toString());
        assertFalse("detail-not-bound".contentEquals(holder.boneMassTV.getText()));
        assertFalse(holder.boneMassTV.getText().toString().isEmpty());

        adapter.toggleExpanded(0);
        adapter.onBindViewHolder(holder, 0,
                Collections.singletonList(HistoryAdapter.EXPANSION_PAYLOAD));
        assertEquals(View.GONE, holder.detailsContainer.getVisibility());

        Weight replacement = new Weight();
        replacement.uuid = user.uuid;
        replacement.date = weight.date + 1;
        replacement.weight = 76;
        replacement.height = 180;
        replacement.boneMass = 4.1;
        adapter.replaceAll(new ArrayList<>(Collections.singletonList(replacement)), user);
        holder.boneMassTV.setText("recycled-detail-not-bound");
        adapter.onBindViewHolder(holder, 0);
        assertEquals(View.GONE, holder.detailsContainer.getVisibility());
        assertEquals("recycled-detail-not-bound", holder.boneMassTV.getText().toString());

        adapter.toggleExpanded(0);
        adapter.onBindViewHolder(holder, 0,
                Collections.singletonList(HistoryAdapter.EXPANSION_PAYLOAD));
        assertEquals(View.VISIBLE, holder.detailsContainer.getVisibility());
        assertFalse("recycled-detail-not-bound".contentEquals(holder.boneMassTV.getText()));
    }

    @Test
    public void weightScreenShowsMuscleOnlySegmentData() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AppRepository repository = AppRepository.get(context);
        assertTrue(repository.reloadState().isSuccess());
        User user = user("muscle-only-segment-user");
        user.setHeightCentimeters(180);
        Weight weight = new Weight();
        weight.uuid = user.uuid;
        weight.date = System.currentTimeMillis();
        weight.weight = 75;
        weight.height = user.heightCentimeters();
        weight.leftArmMuscleMass = 3.2;
        awaitMutation(callback -> repository.upsertUser(user, callback));
        awaitMutation(callback -> repository.upsertWeight(weight, null, callback));
        repository.selectUser(user.uuid);

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.getSupportFragmentManager().executePendingTransactions();
                Fragment fragment = activity.getSupportFragmentManager()
                        .findFragmentById(R.id.content_frame);
                assertTrue(fragment instanceof WeightFragment);
                ((WeightFragment) fragment).updateUi();

                View segmentSection = activity.findViewById(R.id.cardSegmentalContainer);
                View leftArm = activity.findViewById(R.id.segLeftArm);
                TextView value = leftArm.findViewById(R.id.metricValue);
                assertEquals(View.VISIBLE, segmentSection.getVisibility());
                assertFalse(value.getText().toString().isEmpty());
                assertFalse("-".contentEquals(value.getText()));
            });
        }
    }

    @Test
    public void retainedAntControllerIsExposedOnlyForItsSelectedProfile() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AppRepository repository = AppRepository.get(context);
        assertTrue(repository.reloadState().isSuccess());
        User firstUser = user("ant-controller-first");
        User secondUser = user("ant-controller-second");
        awaitMutation(callback -> repository.upsertUser(firstUser, callback));
        awaitMutation(callback -> repository.upsertUser(secondUser, callback));

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                AppStateViewModel state = new ViewModelProvider(activity)
                        .get(AppStateViewModel.class);
                state.selectUser(firstUser);
                AntWeightController controller = state.newAntWeightController(null);
                controller.setProfile(firstUser);
                controller.weight.uuid = firstUser.uuid;
                controller.weight.weight = 75;

                assertSame(controller, state.selectedAntWeightController());

                state.selectUser(secondUser);
                assertNull(state.selectedAntWeightController());

                state.selectUser(firstUser);
                assertSame(controller, state.selectedAntWeightController());
            });
        }
    }

    @Test
    public void mergedManifestKeepsUsbHostOptionalAndCleartextDisabled() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        PackageInfo packageInfo = context.getPackageManager().getPackageInfo(
                context.getPackageName(), PackageManager.GET_CONFIGURATIONS);
        boolean foundUsbHost = false;

        assertNotNull(packageInfo.reqFeatures);
        for (FeatureInfo feature : packageInfo.reqFeatures) {
            assertFalse("USB accessory mode must not be required",
                    PackageManager.FEATURE_USB_ACCESSORY.equals(feature.name));
            if (PackageManager.FEATURE_USB_HOST.equals(feature.name)) {
                foundUsbHost = true;
                assertEquals("USB host support must remain optional", 0,
                        feature.flags & FeatureInfo.FLAG_REQUIRED);
            }
        }

        assertTrue("Optional USB host capability is missing", foundUsbHost);
        assertFalse("Cleartext traffic must remain disabled",
                NetworkSecurityPolicy.getInstance().isCleartextTrafficPermitted());
    }

    @Test
    public void cancellingTheWeightEditorDiscardsItsWorkingCopy() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        AppRepository repository = AppRepository.get(context);
        assertTrue(repository.reloadState().isSuccess());
        User user = user("editor-user");
        user.birthdate = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(365 * 30L);
        user.setHeightCentimeters(180);
        Weight persisted = new Weight();
        persisted.uuid = user.uuid;
        persisted.date = System.currentTimeMillis();
        persisted.weight = 75;
        persisted.height = user.heightCentimeters();
        persisted.age = 30;

        awaitMutation(callback -> repository.upsertUser(user, callback));
        awaitMutation(callback -> repository.upsertWeight(persisted, null, callback));

        long editedDate = persisted.date + TimeUnit.DAYS.toMillis(1);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                activity.openEditWeightFragment(persisted, user, true);
                activity.getSupportFragmentManager().executePendingTransactions();
                Fragment current = activity.getSupportFragmentManager()
                        .findFragmentById(R.id.content_frame);
                assertTrue(current instanceof EditWeightFragment);
                workingWeight((EditWeightFragment) current).date = editedDate;

                activity.getOnBackPressedDispatcher().onBackPressed();
                activity.getSupportFragmentManager().executePendingTransactions();
            });
        }

        assertNotNull(repository.findWeight(user.uuid, persisted.date));
        assertNull(repository.findWeight(user.uuid, editedDate));
    }

    @Test
    public void mainActivityKeepsAValidDestinationAcrossRecreation() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            assertCurrentDestinationExists(scenario);

            scenario.recreate();

            assertCurrentDestinationExists(scenario);
        }
    }

    @Test
    public void goalRowRebindsWhenTheSelectedUsersLatestWeightChanges() {
        Context context = ApplicationProvider.getApplicationContext();
        User firstUser = user("first-user");
        User secondUser = user("second-user");
        Goal goal = goal(firstUser.uuid);
        ArrayList<Goal> goals = new ArrayList<>(Collections.singletonList(goal));
        GoalAdapter adapter = new GoalAdapter(
                goals, context, firstUser, null, new GoalsFragment());
        FrameLayout parent = new FrameLayout(context);
        GoalAdapter.ViewHolder holder = adapter.onCreateViewHolder(parent, 0);

        adapter.onBindViewHolder(holder, 0);
        assertEquals(context.getString(R.string.goal_progress_unavailable),
                holder.totalProgressTV.getText().toString());

        Weight latest = new Weight();
        latest.uuid = secondUser.uuid;
        latest.date = System.currentTimeMillis();
        latest.weight = 80;
        goal.uuid = secondUser.uuid;
        adapter.replaceAll(goals, secondUser, latest);
        adapter.onBindViewHolder(holder, 0);

        String reboundProgress = holder.totalProgressTV.getText().toString();
        assertFalse(reboundProgress.equals(context.getString(R.string.goal_progress_unavailable)));
        assertTrue(reboundProgress.contains("-10"));
    }

    @Test
    public void searchingDuplicateUserNamesReturnsTheClickedUuid() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            AtomicReference<String> chosen = new AtomicReference<>();
            AtomicReference<ListView> rows = new AtomicReference<>();
            CountDownLatch filtered = new CountDownLatch(1);
            scenario.onActivity(activity -> {
                ArrayList<User> users = new ArrayList<>();
                for (int i = 0; i < 10; i++) users.add(user("another-profile-" + i));
                User first = user("first-match");
                first.name = "Same";
                User second = user("second-match");
                second.name = "same";
                users.add(first);
                users.add(second);
                SpinnerDialog dialog = new SpinnerDialog(activity, users, "Select user");
                dialog.bindOnSpinnerListener(chosen::set);
                AlertDialog window = dialog.showSpinnerDialog();
                ListView list = window.findViewById(R.id.list);
                rows.set(list);
                ((ArrayAdapter<?>) list.getAdapter()).getFilter().filter("same",
                        count -> filtered.countDown());
            });
            assertTrue(filtered.await(5, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                ListView list = rows.get();
                assertEquals(2, list.getCount());
                assertTrue(list.performItemClick(list.getChildAt(0), 0, list.getItemIdAtPosition(0)));
            });
            assertEquals("first-match", chosen.get());
        }
    }

    @Test
    public void existingGoalRestoresTypedMetricAfterRecreation() throws Exception {
        AppRepository repository = AppRepository.get(ApplicationProvider.getApplicationContext());
        assertTrue(repository.reloadState().isSuccess());
        User owner = user("typed-goal-owner");
        awaitMutation(callback -> repository.upsertUser(owner, callback));
        Goal existing = goal(owner.uuid);
        existing.type = Metric.goalMetrics().get(Metric.goalMetrics().size() - 1);
        awaitMutation(callback -> repository.upsertGoal(existing, null, callback));

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openEditGoalFragment(existing));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> assertGoalSelection(activity, existing.type));
            scenario.recreate();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> assertGoalSelection(activity, existing.type));
        }
    }

    private static void assertGoalSelection(MainActivity activity, Metric selectedMetric) {
        Spinner spinner = activity.findViewById(R.id.sp_type);
        assertNotNull(spinner);
        assertFalse(spinner.isEnabled());
        assertEquals(Metric.goalMetrics().size(), spinner.getCount());
        for (int i = 0; i < spinner.getCount(); i++) {
            EditGoalFragment.MetricOption option = (EditGoalFragment.MetricOption) spinner.getItemAtPosition(i);
            assertEquals(Metric.goalMetrics().get(i), option.metric);
            assertEquals(activity.getString(option.metric.getLabelRes()), option.toString());
        }
        assertEquals(selectedMetric, ((EditGoalFragment.MetricOption) spinner.getSelectedItem()).metric);
    }

    @Test
    public void cancellingRecreatedProfileEditorDiscardsItsDraft() throws Exception {
        AppRepository repository = AppRepository.get(ApplicationProvider.getApplicationContext());
        assertTrue(repository.reloadState().isSuccess());
        User original = user("cancel-recreated-profile");
        awaitMutation(callback -> repository.upsertUser(original, callback));

        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.openEditUserFragment(original));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> ((EditText) activity.findViewById(R.id.et_name))
                    .setText("Unsaved profile edit"));
            scenario.recreate();
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> {
                EditText name = activity.findViewById(R.id.et_name);
                assertEquals("Unsaved profile edit", name.getText().toString());
                activity.getOnBackPressedDispatcher().onBackPressed();
            });
        }
        assertTrue(repository.reloadState().isSuccess());
        assertEquals(original.name, repository.findUser(original.uuid).name);
    }

    @Test
    public void backupRestoreKeepsImperialHeightAndMeasurementHistory() throws Exception {
        AppRepository repository = AppRepository.get(ApplicationProvider.getApplicationContext());
        assertTrue(repository.reloadState().isSuccess());
        User owner = user("imperial-backup-owner");
        owner.setHeightInFeetAndInches(5, 11);
        awaitMutation(callback -> repository.upsertUser(owner, callback));
        Weight weight = new Weight();
        weight.uuid = owner.uuid;
        weight.date = System.currentTimeMillis();
        weight.weight = 72;
        weight.height = owner.heightCentimeters();
        awaitMutation(callback -> repository.upsertWeight(weight, null, callback));
        Goal savedGoal = goal(owner.uuid);
        awaitMutation(callback -> repository.upsertGoal(savedGoal, null, callback));
        ByteArrayOutputStream backup = new ByteArrayOutputStream();
        assertTrue(repository.createBackupSynchronously(backup).isSuccess());

        User original = repository.findUser(owner.uuid);
        User draft = original.copy();
        draft.setHeightCentimeters(160);
        awaitMutation(callback -> repository.upsertUser(draft, original, callback));
        assertEquals(160, repository.findUser(owner.uuid).heightCentimeters());
        assertTrue(repository.restoreBackupSynchronously(
                new ByteArrayInputStream(backup.toByteArray())).isSuccess());
        User restored = repository.findUser(owner.uuid);
        assertFalse(restored.usesCentimeters());
        assertEquals(5, restored.heightFeet());
        assertEquals(11, restored.heightInches());
        assertEquals(72, repository.findWeight(owner.uuid, weight.date).weight, 0);
        assertNotNull(repository.findGoal(owner.uuid, savedGoal.start_date, savedGoal.type));
    }

    @Test
    public void destroyingMfaHostReleasesWorkerAndClosesRequest() throws Exception {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            AtomicReference<DialogMfaCodeProvider> provider = new AtomicReference<>();
            scenario.onActivity(activity -> provider.set(new DialogMfaCodeProvider(activity)));
            FutureTask<String> request = new FutureTask<>(() -> provider.get().requestCode());
            Thread worker = new Thread(request, "mfa-smoke-worker");
            worker.start();
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (worker.getState() != Thread.State.WAITING && System.nanoTime() < deadline) {
                    Thread.sleep(10);
                }
                assertEquals(Thread.State.WAITING, worker.getState());
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scenario.recreate();
                assertNull(request.get(5, TimeUnit.SECONDS));
                assertFalse(NotificationRepository.getInstance().postMfaCode(
                        "123456", System.currentTimeMillis()));
            } finally {
                request.cancel(true);
            }
        }
    }

    @Test
    public void notificationListenerPublishesOnlyAFreshGarminMfaCode() {
        Context context = ApplicationProvider.getApplicationContext();
        Notification unrelated = new NotificationCompat.Builder(context, "mfa-test")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentText("Bank verification code: 111111")
                .build();
        Notification garmin = new NotificationCompat.Builder(context, "mfa-test")
                .setSmallIcon(R.drawable.ic_launcher)
                .setContentText("Garmin verification code: 123456")
                .build();
        AtomicReference<String> observed = new AtomicReference<>();
        long requestStartedAt = System.currentTimeMillis();
        NotificationRepository.MfaRequest request = NotificationRepository.getInstance()
                .registerMfaRequest(requestStartedAt, observed::set);
        NotificationListener listener = new NotificationListener();

        try {
            listener.processNotification(unrelated, requestStartedAt + 1);
            assertNull(observed.get());

            listener.processNotification(garmin, requestStartedAt - 1);
            assertNull(observed.get());

            listener.processNotification(garmin, requestStartedAt + 1);
            assertEquals("123456", observed.get());

            listener.processNotification(new NotificationCompat.Builder(context, "mfa-test")
                    .setSmallIcon(R.drawable.ic_launcher)
                    .setContentText("Garmin verification code: 654321")
                    .build(), requestStartedAt + 2);
            assertEquals("123456", observed.get());
        } finally {
            request.close();
        }
    }

    @Test
    public void csvProviderWorkIsNotStartedOnTheMainThread() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            Uri destination = Uri.parse("content://invalid.test/tree/root");
            scenario.onActivity(activity -> {
                AppStateViewModel state = new ViewModelProvider(activity)
                        .get(AppStateViewModel.class);
                StrictMode.ThreadPolicy original = StrictMode.getThreadPolicy();
                StrictMode.setThreadPolicy(new StrictMode.ThreadPolicy.Builder(original)
                        .detectDiskReads()
                        .detectDiskWrites()
                        .penaltyDeath()
                        .build());
                try {
                    state.exportCsv(activity.getContentResolver(), destination, "history.csv",
                            user("strict-mode-user"), Collections.emptyList());
                } finally {
                    StrictMode.setThreadPolicy(original);
                }
            });
        }
    }

    private static void assertCurrentDestinationExists(
            ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(activity -> {
            activity.getSupportFragmentManager().executePendingTransactions();
            Fragment fragment = activity.getSupportFragmentManager()
                    .findFragmentById(R.id.content_frame);
            assertNotNull(fragment);
            assertNotNull(NavigationDestination.forFragment(fragment));
        });
    }

    private static User user(String uuid) {
        User user = new User();
        user.uuid = uuid;
        user.name = uuid;
        user.mass_unit = User.MassUnit.KG;
        return user;
    }

    private static void assertLabelFor(View root, int labelId, int fieldId) {
        TextView label = root.findViewById(labelId);
        TextView field = root.findViewById(fieldId);
        assertNotNull(label);
        assertNotNull(field);
        assertEquals(fieldId, label.getLabelFor());
        assertNull(field.getHint());
    }

    private static Goal goal(String uuid) {
        Goal goal = new Goal();
        goal.uuid = uuid;
        goal.start_date = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1);
        goal.end_date = System.currentTimeMillis() + TimeUnit.DAYS.toMillis(1);
        goal.start_value = 90;
        goal.end_value = 70;
        goal.type = Metric.WEIGHT;
        goal.color = Color.BLUE;
        return goal;
    }

    private static Weight workingWeight(EditWeightFragment fragment) {
        try {
            Field field = EditWeightFragment.class.getDeclaredField("the_weight");
            field.setAccessible(true);
            return (Weight) field.get(fragment);
        } catch (ReflectiveOperationException exception) {
            throw new AssertionError("Unable to inspect the editor working copy", exception);
        }
    }

    private static void awaitMutation(MutationStarter starter) throws Exception {
        CountDownLatch complete = new CountDownLatch(1);
        AtomicReference<RepositoryResult<Void>> result = new AtomicReference<>();
        starter.start(value -> {
            result.set(value);
            complete.countDown();
        });
        assertTrue("Repository mutation timed out", complete.await(5, TimeUnit.SECONDS));
        assertNotNull(result.get());
        assertTrue(result.get().message, result.get().isSuccess());
    }

    private interface MutationStarter {
        void start(AppRepository.MutationCallback callback);
    }
}
