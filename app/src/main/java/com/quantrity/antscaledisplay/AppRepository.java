package com.quantrity.antscaledisplay;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class AppRepository {
    interface MutationCallback {
        void onComplete(RepositoryResult<Void> result);
    }

    interface GarminConnectionAction {
        boolean run(User user);
    }
    private static final String SELECTED_USER_KEY = "selected_user";
    private static final String SELECTED_USER_UUID_KEY = "selected_user_uuid";
    private static final String USERS_FILE_NAME = "users";
    private static final String HISTORY_FILE_NAME = "history";
    private static final String GOALS_FILE_NAME = "goals";
    private static volatile AppRepository instance;

    private final UserJsonCodec userCodec = new UserJsonCodec();
    private final WeightJsonCodec weightCodec = new WeightJsonCodec();
    private final GoalJsonCodec goalCodec = new GoalJsonCodec();
    private final AtomicJsonDataset dataset;
    private final ExecutorService writeExecutor;
    private final SelectionStore selectionStore;
    private final Object stateLock = new Object();
    private final ArrayList<User> users = new ArrayList<>();
    private final ArrayList<Weight> weights = new ArrayList<>();
    private final ArrayList<Goal> goals = new ArrayList<>();
    private final Map<String, ArrayList<Weight>> weightsByUser = new LinkedHashMap<>();
    private final Map<String, ArrayList<Goal>> goalsByUser = new LinkedHashMap<>();
    private String selectedUserUuid;
    private boolean stateLoaded;

    static AppRepository get(Context context) {
        if (instance == null) {
            synchronized (AppRepository.class) {
                if (instance == null) {
                    Context application = context.getApplicationContext();
                    SharedPreferences preferences = application.getSharedPreferences(
                            application.getPackageName() + "_preferences", Context.MODE_PRIVATE);
                    instance = new AppRepository(application.getFilesDir(),
                            new SharedPreferencesSelectionStore(preferences));
                }
            }
        }
        return instance;
    }

    AppRepository(File filesDirectory) {
        this(filesDirectory, null, null);
    }

    AppRepository(File filesDirectory, SelectionStore selectionStore) {
        this(filesDirectory, selectionStore, null);
    }

    AppRepository(File filesDirectory, SelectionStore selectionStore,
                  AtomicJsonDataset.CommitObserver commitObserver) {
        dataset = new AtomicJsonDataset(filesDirectory, BackupArchive.DATA_FILES, commitObserver);
        this.selectionStore = selectionStore;
        writeExecutor = Executors.newSingleThreadExecutor(runnable -> {
            Thread thread = new Thread(runnable, "app-repository-writes");
            thread.setDaemon(true);
            return thread;
        });
    }

    RepositoryResult<List<User>> loadUsers() {
        RepositoryResult<String> read = dataset.read(USERS_FILE_NAME);
        if (!read.isSuccess()) return RepositoryResult.failure(read.message, read.error);
        if (read.value == null || read.value.isEmpty()) return RepositoryResult.success(new ArrayList<>());
        return userCodec.decode(read.value);
    }

    RepositoryResult<List<Weight>> loadWeights() {
        RepositoryResult<String> read = dataset.read(HISTORY_FILE_NAME);
        if (!read.isSuccess()) return RepositoryResult.failure(read.message, read.error);
        if (read.value == null || read.value.isEmpty()) return RepositoryResult.success(new ArrayList<>());
        return weightCodec.decode(read.value);
    }

    RepositoryResult<List<Goal>> loadGoals() {
        RepositoryResult<String> read = dataset.read(GOALS_FILE_NAME);
        if (!read.isSuccess()) return RepositoryResult.failure(read.message, read.error);
        if (read.value == null || read.value.isEmpty()) return RepositoryResult.success(new ArrayList<>());
        return goalCodec.decode(read.value);
    }

    RepositoryResult<Void> reloadState() {
        return await(this::reloadStateOnExecutor);
    }

    private RepositoryResult<Void> reloadStateOnExecutor() {
        RepositoryResult<List<User>> loadedUsers = loadUsers();
        if (!loadedUsers.isSuccess()) return RepositoryResult.failure(loadedUsers.message, loadedUsers.error);
        RepositoryResult<List<Weight>> loadedWeights = loadWeights();
        if (!loadedWeights.isSuccess()) return RepositoryResult.failure(loadedWeights.message, loadedWeights.error);
        RepositoryResult<List<Goal>> loadedGoals = loadGoals();
        if (!loadedGoals.isSuccess()) return RepositoryResult.failure(loadedGoals.message, loadedGoals.error);

        synchronized (stateLock) {
            users.clear();
            users.addAll(loadedUsers.value);
            weights.clear();
            weights.addAll(loadedWeights.value);
            goals.clear();
            goals.addAll(loadedGoals.value);
            sortUsers(users);
            Collections.sort(weights, new Weight.DateComparator());
            rebuildWeightIndexLocked();
            rebuildGoalIndexLocked();
            selectedUserUuid = resolveSelectedUserUuid(users);
            stateLoaded = true;
        }
        return RepositoryResult.success(null);
    }

    boolean isStateLoaded() {
        synchronized (stateLock) {
            return stateLoaded;
        }
    }

    ArrayList<User> usersSnapshot() {
        synchronized (stateLock) {
            return copyUsers(users);
        }
    }

    ArrayList<Weight> weightsSnapshot() {
        synchronized (stateLock) {
            return copyWeights(weights);
        }
    }

    ArrayList<Goal> goalsSnapshot() {
        synchronized (stateLock) {
            return copyGoals(goals);
        }
    }

    User selectedUser() {
        synchronized (stateLock) {
            User user = findUser(users, selectedUserUuid);
            return user == null ? null : user.copy();
        }
    }

    void selectUser(String uuid) {
        synchronized (stateLock) {
            selectedUserUuid = findUser(users, uuid) == null ? null : uuid;
            persistSelectedUserUuid(selectedUserUuid);
        }
    }

    User findUser(String uuid) {
        synchronized (stateLock) {
            User user = findUser(users, uuid);
            return user == null ? null : user.copy();
        }
    }

    Weight findWeight(String userUuid, long date) {
        synchronized (stateLock) {
            if (userUuid == null) return null;
            List<Weight> selected = weightsByUser.get(userUuid);
            if (selected == null) return null;
            for (Weight weight : selected) {
                if (date == weight.date && userUuid.equals(weight.uuid)) return weight.copy();
            }
            return null;
        }
    }

    Goal findGoal(String userUuid, long startDate, Metric type) {
        synchronized (stateLock) {
            if (userUuid == null) return null;
            List<Goal> selected = goalsByUser.get(userUuid);
            if (selected == null) return null;
            for (Goal goal : selected) {
                if (startDate == goal.start_date && userUuid.equals(goal.uuid)
                        && goal.type == type) return goal.copy();
            }
            return null;
        }
    }

    ArrayList<Weight> selectedUserWeights() {
        synchronized (stateLock) {
            List<Weight> selected = weightsByUser.get(selectedUserUuid);
            return selected == null ? new ArrayList<>() : copyWeights(selected);
        }
    }

    ArrayList<Goal> selectedUserGoals() {
        synchronized (stateLock) {
            List<Goal> selected = goalsByUser.get(selectedUserUuid);
            return selected == null ? new ArrayList<>() : copyGoals(selected);
        }
    }

    Weight lastSelectedUserWeight() {
        synchronized (stateLock) {
            return latestWeightLocked(selectedUserUuid, null);
        }
    }

    Weight latestWeight(String userUuid, Long excludedDate) {
        synchronized (stateLock) {
            return latestWeightLocked(userUuid, excludedDate);
        }
    }

    private Weight latestWeightLocked(String userUuid, Long excludedDate) {
        List<Weight> rows = weightsByUser.get(userUuid);
        if (rows == null) return null;
        for (Weight weight : rows) {
            if (excludedDate == null || weight.date != excludedDate) return weight.copy();
        }
        return null;
    }

    void upsertUser(User user, MutationCallback callback) {
        upsertUser(user, null, callback);
    }

    void upsertUser(User user, User original, MutationCallback callback) {
        User requested = user.copy();
        User expected = original == null ? null : original.copy();
        execute(() -> {
            ArrayList<User> candidate;
            synchronized (stateLock) {
                candidate = new ArrayList<>(users);
            }
            User existing = findUser(candidate, requested.uuid);
            if (expected == null) {
                if (existing != null) return mutationConflict("The user already exists");
                candidate.add(requested);
            } else {
                if (existing == null || !existing.hasSameProfile(expected)) {
                    return mutationConflict("The user changed while it was being edited");
                }
                if (requested.hasSameGarminLogin(expected) && requested.hasSameGarminTokens(expected)) {
                    requested.copyGarminTokensFrom(existing);
                }
                candidate.set(candidate.indexOf(existing), requested);
            }
            sortUsers(candidate);

            RepositoryResult<Void> result = writeUsers(candidate);
            if (!result.isSuccess()) return result;

            synchronized (stateLock) {
                users.clear();
                users.addAll(candidate);
                selectedUserUuid = requested.uuid;
                persistSelectedUserUuid(selectedUserUuid);
            }
            return result;
        }, callback);
    }

    void upsertWeight(Weight weight, Weight original, MutationCallback callback) {
        Weight requested = weight.copy();
        Weight expected = original == null ? null : original.copy();
        execute(() -> {
            ArrayList<Weight> candidate;
            synchronized (stateLock) {
                candidate = new ArrayList<>(weights);
            }

            if (expected == null) {
                if (findWeight(candidate, requested.uuid, requested.date) != null) {
                    return mutationConflict("A weight already exists for the selected user and date");
                }
                candidate.add(requested);
            } else {
                Weight current = findWeight(candidate, expected.uuid, expected.date);
                if (current == null || !current.equals(expected)) {
                    return mutationConflict("The weight changed while it was being edited");
                }
                Weight collision = findWeight(candidate, requested.uuid, requested.date);
                if (collision != null && collision != current) {
                    return mutationConflict("A weight already exists for the selected user and date");
                }
                candidate.set(candidate.indexOf(current), requested);
            }
            Collections.sort(candidate, new Weight.DateComparator());

            RepositoryResult<Void> result = writeWeights(candidate);
            if (!result.isSuccess()) return result;
            synchronized (stateLock) {
                weights.clear();
                weights.addAll(candidate);
                rebuildWeightIndexLocked();
            }
            return result;
        }, callback);
    }

    void upsertGoal(Goal goal, Goal original, MutationCallback callback) {
        Goal requested = goal.copy();
        Goal expected = original == null ? null : original.copy();
        execute(() -> {
            ArrayList<Goal> candidate;
            synchronized (stateLock) {
                if (findUser(users, requested.uuid) == null) {
                    return mutationConflict("The goal profile no longer exists");
                }
                candidate = new ArrayList<>(goals);
            }
            int originalIndex = expected == null ? -1 : indexOfGoal(candidate, expected);
            if (expected != null && originalIndex < 0) {
                return mutationConflict("The goal changed while it was being edited");
            }
            if (expected == null || !requested.hasSameKey(expected)) {
                for (Goal existing : candidate) {
                    if (existing.hasSameKey(requested)) {
                        return mutationConflict("A goal already exists for this profile, date, and metric");
                    }
                }
            }
            if (originalIndex < 0) candidate.add(requested);
            else candidate.set(originalIndex, requested);

            RepositoryResult<Void> result = writeGoals(candidate);
            if (!result.isSuccess()) return result;
            synchronized (stateLock) {
                goals.clear();
                goals.addAll(candidate);
                rebuildGoalIndexLocked();
            }
            return result;
        }, callback);
    }

    void replaceWeights(List<Weight> replacement, MutationCallback callback) {
        ArrayList<Weight> requested = copyWeights(replacement);
        execute(() -> {
            ArrayList<Weight> candidate = new ArrayList<>(requested);
            Collections.sort(candidate, new Weight.DateComparator());

            RepositoryResult<Void> result = writeWeights(candidate);
            if (!result.isSuccess()) return result;
            synchronized (stateLock) {
                weights.clear();
                weights.addAll(candidate);
                rebuildWeightIndexLocked();
            }
            return result;
        }, callback);
    }

    void mergeGarminHistory(String userUuid, List<Weight> candidates, MutationCallback callback) {
        ArrayList<Weight> requested = copyWeights(candidates);
        execute(() -> {
            if (requested.isEmpty()) return RepositoryResult.success(null);

            ArrayList<Weight> candidate;
            GarminHistoryImporter.DuplicateIndex duplicates;
            synchronized (stateLock) {
                if (findUser(users, userUuid) == null) {
                    return mutationConflict("The Garmin history profile no longer exists");
                }
                candidate = new ArrayList<>(weights);
                List<Weight> current = weightsByUser.get(userUuid);
                duplicates = new GarminHistoryImporter.DuplicateIndex(userUuid,
                        current == null ? Collections.emptyList() : current);
            }

            int originalSize = candidate.size();
            for (Weight weight : requested) {
                if (!userUuid.equals(weight.uuid)) {
                    return mutationConflict("The Garmin history measurement belongs to another profile");
                }
                if (duplicates.contains(weight, weight.date)) continue;
                candidate.add(weight);
                duplicates.add(weight);
            }
            if (candidate.size() == originalSize) return RepositoryResult.success(null);

            Collections.sort(candidate, new Weight.DateComparator());
            RepositoryResult<Void> result = writeWeights(candidate);
            if (result.isSuccess()) {
                synchronized (stateLock) {
                    weights.clear();
                    weights.addAll(candidate);
                    rebuildWeightIndexLocked();
                }
            }
            return result;
        }, callback);
    }

    void deleteWeight(Weight weight, MutationCallback callback) {
        Weight expected = weight.copy();
        execute(() -> {
            ArrayList<Weight> candidate;
            synchronized (stateLock) {
                candidate = new ArrayList<>(weights);
            }
            int index = 0;
            while (index < candidate.size() && !candidate.get(index).equals(expected)) index++;
            if (index == candidate.size()) return mutationConflict("The weight changed before deletion");
            candidate.remove(index);

            RepositoryResult<Void> result = writeWeights(candidate);
            if (!result.isSuccess()) return result;
            synchronized (stateLock) {
                weights.clear();
                weights.addAll(candidate);
                rebuildWeightIndexLocked();
            }
            return result;
        }, callback);
    }

    void deleteGoal(Goal goal, MutationCallback callback) {
        Goal expected = goal.copy();
        execute(() -> {
            ArrayList<Goal> candidate;
            synchronized (stateLock) {
                candidate = new ArrayList<>(goals);
            }
            int index = indexOfGoal(candidate, expected);
            if (index < 0) return mutationConflict("The goal changed before deletion");
            candidate.remove(index);

            RepositoryResult<Void> result = writeGoals(candidate);
            if (!result.isSuccess()) return result;
            synchronized (stateLock) {
                goals.clear();
                goals.addAll(candidate);
                rebuildGoalIndexLocked();
            }
            return result;
        }, callback);
    }

    void deleteUser(User user, MutationCallback callback) {
        String userUuid = user.uuid;
        execute(() -> {
            ArrayList<User> userCandidate;
            ArrayList<Weight> weightCandidate;
            ArrayList<Goal> goalCandidate;
            synchronized (stateLock) {
                userCandidate = new ArrayList<>(users);
                weightCandidate = new ArrayList<>(weights);
                goalCandidate = new ArrayList<>(goals);
            }
            User candidateUser = findUser(userCandidate, userUuid);
            if (candidateUser != null) userCandidate.remove(candidateUser);
            for (Iterator<Weight> iterator = weightCandidate.iterator(); iterator.hasNext();) {
                if (userUuid.equals(iterator.next().uuid)) iterator.remove();
            }
            for (Iterator<Goal> iterator = goalCandidate.iterator(); iterator.hasNext();) {
                if (userUuid.equals(iterator.next().uuid)) iterator.remove();
            }
            RepositoryResult<Map<String, String>> encoded = encodeDataset(
                    userCandidate, weightCandidate, goalCandidate);
            if (!encoded.isSuccess()) {
                return RepositoryResult.failure(encoded.message, encoded.error);
            }
            RepositoryResult<Void> result = dataset.commit(encoded.value);
            if (!result.isSuccess()) return result;

            synchronized (stateLock) {
                users.clear();
                users.addAll(userCandidate);
                weights.clear();
                weights.addAll(weightCandidate);
                goals.clear();
                goals.addAll(goalCandidate);
                rebuildWeightIndexLocked();
                rebuildGoalIndexLocked();
                if (userUuid.equals(selectedUserUuid)) {
                    selectedUserUuid = userCandidate.isEmpty() ? null : userCandidate.get(0).uuid;
                }
                persistSelectedUserUuid(selectedUserUuid);
            }
            return result;
        }, callback);
    }

    RepositoryResult<Void> saveUsersSynchronously(List<User> users) {
        ArrayList<User> snapshot = copyUsers(users);
        return await(() -> writeUsers(snapshot));
    }

    RepositoryResult<Void> saveWeightsSynchronously(List<Weight> weights) {
        ArrayList<Weight> snapshot = copyWeights(weights);
        return await(() -> writeWeights(snapshot));
    }

    RepositoryResult<Void> saveGoalsSynchronously(List<Goal> goals) {
        ArrayList<Goal> snapshot = copyGoals(goals);
        return await(() -> writeGoals(snapshot));
    }

    RepositoryResult<Integer> createBackupSynchronously(OutputStream output) {
        return await(() -> {
            RepositoryResult<Map<String, String>> snapshot = dataset.snapshot();
            if (!snapshot.isSuccess()) {
                closeQuietly(output);
                return RepositoryResult.failure(snapshot.message, snapshot.error);
            }
            return BackupArchive.create(output, snapshot.value);
        });
    }

    RepositoryResult<Integer> restoreBackupSynchronously(InputStream input) {
        RepositoryResult<Map<String, String>> archive = BackupArchive.read(input);
        if (!archive.isSuccess()) {
            return RepositoryResult.failure(archive.message, archive.error);
        }
        return await(() -> restoreDataset(archive.value));
    }

    private RepositoryResult<Void> writeWeights(List<Weight> weights) {
        RepositoryResult<String> encoded = weightCodec.encode(weights);
        if (!encoded.isSuccess()) return RepositoryResult.failure(encoded.message, encoded.error);
        return dataset.write(HISTORY_FILE_NAME, encoded.value);
    }

    private RepositoryResult<Void> writeGoals(List<Goal> goals) {
        RepositoryResult<String> encoded = goalCodec.encode(goals);
        if (!encoded.isSuccess()) return RepositoryResult.failure(encoded.message, encoded.error);
        return dataset.write(GOALS_FILE_NAME, encoded.value);
    }

    RepositoryResult<User> storeGarminTokensSynchronously(User expected, DiTokenSet tokens) {
        User replacement = expected.copy();
        tokens.applyTo(replacement);
        return commitGarminConnection(expected, replacement);
    }

    RepositoryResult<User> discardLegacyGarminSessionSynchronously(User expected) {
        User replacement = expected.copy();
        replacement.clearLegacyGarminTokens();
        replacement.garminOauth2Token = null;
        replacement.garminOauth2ExpiryTimestamp = -1;
        return commitGarminConnection(expected, replacement);
    }

    /** A successful result with no user means the original connection was superseded. */
    private RepositoryResult<User> commitGarminConnection(User expected, User replacement) {
        User baseline = expected.copy();
        return await(() -> {
            RepositoryResult<List<User>> loaded = loadUsers();
            if (!loaded.isSuccess()) return RepositoryResult.failure(loaded.message, loaded.error);
            User target = findUser(loaded.value, baseline.uuid);
            if (!matchesGarminConnection(target, baseline)) return RepositoryResult.success(null);
            target.copyGarminTokensFrom(replacement);
            RepositoryResult<Void> result = writeUsers(loaded.value);
            if (!result.isSuccess()) return RepositoryResult.failure(result.message, result.error);
            synchronized (stateLock) {
                User stateUser = findUser(users, baseline.uuid);
                if (stateUser != null) {
                    User committed = stateUser.copy();
                    committed.copyGarminTokensFrom(target);
                    users.set(users.indexOf(stateUser), committed);
                }
            }
            return RepositoryResult.success(target);
        });
    }

    RepositoryResult<Boolean> withCurrentGarminConnection(User expected, GarminConnectionAction action) {
        User baseline = expected.copy();
        return await(() -> {
            RepositoryResult<List<User>> loaded = loadUsers();
            if (!loaded.isSuccess()) return RepositoryResult.failure(loaded.message, loaded.error);
            User current = findUser(loaded.value, baseline.uuid);
            if (!matchesGarminConnection(current, baseline)) return RepositoryResult.success(false);
            return action.run(current) ? RepositoryResult.success(true)
                    : RepositoryResult.failure("Could not schedule the Garmin refresh",
                            new IllegalStateException("Garmin job scheduling failed"));
        });
    }

    private static boolean matchesGarminConnection(User current, User expected) {
        return current != null && current.hasSameGarminLogin(expected)
                && current.hasSameGarminTokens(expected);
    }

    void close() {
        writeExecutor.shutdownNow();
    }

    private RepositoryResult<Void> writeUsers(List<User> users) {
        RepositoryResult<String> encoded = userCodec.encode(users);
        if (!encoded.isSuccess()) return RepositoryResult.failure(encoded.message, encoded.error);
        return dataset.write(USERS_FILE_NAME, encoded.value);
    }

    private RepositoryResult<Map<String, String>> encodeDataset(
            List<User> users, List<Weight> weights, List<Goal> goals) {
        RepositoryResult<String> encodedUsers = userCodec.encode(users);
        if (!encodedUsers.isSuccess()) {
            return RepositoryResult.failure(encodedUsers.message, encodedUsers.error);
        }
        RepositoryResult<String> encodedWeights = weightCodec.encode(weights);
        if (!encodedWeights.isSuccess()) {
            return RepositoryResult.failure(encodedWeights.message, encodedWeights.error);
        }
        RepositoryResult<String> encodedGoals = goalCodec.encode(goals);
        if (!encodedGoals.isSuccess()) {
            return RepositoryResult.failure(encodedGoals.message, encodedGoals.error);
        }
        Map<String, String> encoded = new LinkedHashMap<>();
        encoded.put(USERS_FILE_NAME, encodedUsers.value);
        encoded.put(HISTORY_FILE_NAME, encodedWeights.value);
        encoded.put(GOALS_FILE_NAME, encodedGoals.value);
        return RepositoryResult.success(encoded);
    }

    private RepositoryResult<Integer> restoreDataset(Map<String, String> archive) {
        RepositoryResult<List<User>> restoredUsers = userCodec.decode(archive.get(USERS_FILE_NAME));
        if (!restoredUsers.isSuccess()) {
            return RepositoryResult.failure(restoredUsers.message, restoredUsers.error);
        }
        RepositoryResult<List<Weight>> restoredWeights =
                weightCodec.decode(archive.get(HISTORY_FILE_NAME));
        if (!restoredWeights.isSuccess()) {
            return RepositoryResult.failure(restoredWeights.message, restoredWeights.error);
        }
        RepositoryResult<List<Goal>> restoredGoals = goalCodec.decode(archive.get(GOALS_FILE_NAME));
        if (!restoredGoals.isSuccess()) {
            return RepositoryResult.failure(restoredGoals.message, restoredGoals.error);
        }

        RepositoryResult<Void> committed = dataset.commit(archive);
        if (!committed.isSuccess()) {
            return RepositoryResult.failure(committed.message, committed.error);
        }

        ArrayList<User> newUsers = new ArrayList<>(restoredUsers.value);
        ArrayList<Weight> newWeights = new ArrayList<>(restoredWeights.value);
        ArrayList<Goal> newGoals = new ArrayList<>(restoredGoals.value);
        sortUsers(newUsers);
        Collections.sort(newWeights, new Weight.DateComparator());
        synchronized (stateLock) {
            users.clear();
            users.addAll(newUsers);
            weights.clear();
            weights.addAll(newWeights);
            goals.clear();
            goals.addAll(newGoals);
            rebuildWeightIndexLocked();
            rebuildGoalIndexLocked();
            selectedUserUuid = resolveSelectedUserUuid(users);
            stateLoaded = true;
        }
        return RepositoryResult.success(BackupArchive.DATA_FILES.size());
    }

    private static ArrayList<User> copyUsers(List<User> users) {
        ArrayList<User> copies = new ArrayList<>(users.size());
        for (User user : users) copies.add(user.copy());
        return copies;
    }

    private static ArrayList<Weight> copyWeights(List<Weight> weights) {
        ArrayList<Weight> copies = new ArrayList<>(weights.size());
        for (Weight weight : weights) copies.add(weight == null ? null : weight.copy());
        return copies;
    }

    private static ArrayList<Goal> copyGoals(List<Goal> goals) {
        ArrayList<Goal> copies = new ArrayList<>(goals.size());
        for (Goal goal : goals) copies.add(goal == null ? null : goal.copy());
        return copies;
    }

    private static int indexOfGoal(List<Goal> goals, Goal baseline) {
        for (int index = 0; index < goals.size(); index++) {
            if (goals.get(index).hasSameValues(baseline)) return index;
        }
        return -1;
    }

    private void rebuildWeightIndexLocked() {
        weightsByUser.clear();
        for (Weight weight : weights) {
            ArrayList<Weight> selected = weightsByUser.get(weight.uuid);
            if (selected == null) {
                selected = new ArrayList<>();
                weightsByUser.put(weight.uuid, selected);
            }
            selected.add(weight);
        }
    }

    private void rebuildGoalIndexLocked() {
        goalsByUser.clear();
        for (Goal goal : goals) {
            ArrayList<Goal> selected = goalsByUser.get(goal.uuid);
            if (selected == null) {
                selected = new ArrayList<>();
                goalsByUser.put(goal.uuid, selected);
            }
            selected.add(goal);
        }
    }

    private static RepositoryResult<Void> mutationConflict(String message) {
        return RepositoryResult.failure(message, new IllegalStateException(message));
    }

    private static User findUser(List<User> users, String uuid) {
        if (uuid == null) return null;
        for (User user : users) if (uuid.equals(user.uuid)) return user;
        return null;
    }

    private static Weight findWeight(List<Weight> weights, String userUuid, long date) {
        if (userUuid == null) return null;
        for (Weight weight : weights) {
            if (date == weight.date && userUuid.equals(weight.uuid)) return weight;
        }
        return null;
    }

    private static void sortUsers(List<User> users) {
        Collator collator = Collator.getInstance();
        Collections.sort(users, (first, second) -> collator.compare(first.name, second.name));
    }

    private String resolveSelectedUserUuid(List<User> loadedUsers) {
        if (loadedUsers.isEmpty()) {
            persistSelectedUserUuid(null);
            return null;
        }
        String uuid = selectionStore == null ? null : selectionStore.selectedUuid();
        if (findUser(loadedUsers, uuid) != null) return uuid;

        String legacyName = selectionStore == null ? null : selectionStore.legacySelectedName();
        if (legacyName != null) {
            for (User user : loadedUsers) {
                if (legacyName.equals(user.name)) {
                    persistSelectedUserUuid(user.uuid);
                    return user.uuid;
                }
            }
        }
        uuid = loadedUsers.get(0).uuid;
        persistSelectedUserUuid(uuid);
        return uuid;
    }

    private void persistSelectedUserUuid(String uuid) {
        if (selectionStore != null) selectionStore.saveSelectedUuid(uuid);
    }

    interface SelectionStore {
        String selectedUuid();
        String legacySelectedName();
        void saveSelectedUuid(String uuid);
    }

    private static final class SharedPreferencesSelectionStore implements SelectionStore {
        private final SharedPreferences preferences;

        SharedPreferencesSelectionStore(SharedPreferences preferences) {
            this.preferences = preferences;
        }

        @Override
        public String selectedUuid() {
            return preferences.getString(SELECTED_USER_UUID_KEY, null);
        }

        @Override
        public String legacySelectedName() {
            return preferences.getString(SELECTED_USER_KEY, null);
        }

        @Override
        public void saveSelectedUuid(String uuid) {
            SharedPreferences.Editor editor = preferences.edit().remove(SELECTED_USER_KEY);
            if (uuid == null) editor.remove(SELECTED_USER_UUID_KEY);
            else editor.putString(SELECTED_USER_UUID_KEY, uuid);
            editor.apply();
        }
    }

    private <T> RepositoryResult<T> await(Callable<RepositoryResult<T>> operation) {
        try {
            return writeExecutor.submit(operation).get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return RepositoryResult.failure("Interrupted while saving application data", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            Exception error = cause instanceof Exception ? (Exception) cause : e;
            return RepositoryResult.failure("Could not save application data", error);
        }
    }

    private static void closeQuietly(OutputStream output) {
        if (output == null) return;
        try {
            output.close();
        } catch (Exception ignored) { }
    }

    private void execute(Callable<RepositoryResult<Void>> operation, MutationCallback callback) {
        writeExecutor.submit(() -> {
            RepositoryResult<Void> result;
            try {
                result = operation.call();
            } catch (Exception e) {
                result = RepositoryResult.failure("Could not save application data", e);
            }
            callback.onComplete(result);
        });
    }
}
