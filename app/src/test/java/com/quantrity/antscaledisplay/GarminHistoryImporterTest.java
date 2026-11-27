package com.quantrity.antscaledisplay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public class GarminHistoryImporterTest {
    private static final long DUPLICATE_WINDOW_MILLIS = 2 * 60 * 60 * 1000L;

    @Test
    public void returnsOnlyNewMeasurements() throws Exception {
        User user = user("user-one");
        Weight duplicate = weight("user-one", 1_000_000L, 70);
        duplicate.percentFat = 20;
        duplicate.percentHydration = 55;
        duplicate.visceralFatRating = 8;
        duplicate.physiqueRating = 5;
        duplicate.muscleMass = 50;
        duplicate.boneMass = 3;
        ArrayList<String> progress = new ArrayList<>();

        GarminHistoryImporter.Result result = new GarminHistoryImporter().importHistory(
                historyJson(), user, Arrays.asList(duplicate),
                (completed, total) -> progress.add(completed + "/" + total));

        assertEquals(3, result.received);
        assertEquals(1, result.candidates.size());
        assertEquals(1, result.comparisons);
        Weight imported = result.candidates.get(0);
        assertEquals(20_000_000L, imported.date);
        assertEquals("user-one", imported.uuid);
        assertEquals(71.25, imported.weight, 0.001);
        assertEquals(30, imported.metabolicAge);
        assertEquals(50.5, imported.muscleMass, 0.001);
        assertEquals(3.1, imported.boneMass, 0.001);
        assertEquals(180, imported.height, 0.001);
        assertEquals(42, imported.age);
        assertEquals(Arrays.asList("1/3", "2/3", "3/3"), progress);
    }

    @Test
    public void comparesVisceralFatWhenBodyFatIsMissing() throws Exception {
        Weight existing = weight("user-one", 1_000_000L, 70);
        existing.visceralFatRating = 7;

        GarminHistoryImporter.Result result = importOne(
                measurement(1_000_001L, 70, ",\"visceralFat\":8"),
                Collections.singletonList(existing));

        assertEquals(1, result.candidates.size());
    }

    @Test
    public void keepsOptionalVisceralFatToleranceForMissingCandidateValue() throws Exception {
        Weight existing = weight("user-one", 1_000_000L, 70);
        existing.visceralFatRating = 8;

        GarminHistoryImporter.Result missingCandidate = importOne(
                measurement(1_000_000L, 70, ""), Collections.singletonList(existing));
        GarminHistoryImporter.Result missingExisting = importOne(
                measurement(1_000_001L, 70, ",\"visceralFat\":8"),
                Collections.singletonList(weight("user-one", 1_000_000L, 70)));

        assertEquals(0, missingCandidate.candidates.size());
        assertEquals(1, missingExisting.candidates.size());
    }

    @Test
    public void metabolicAgeToleranceIsSymmetric() throws Exception {
        Weight youngerExisting = weight("user-one", 1_000_000L, 70);
        youngerExisting.metabolicAge = 28;
        Weight olderExisting = weight("user-one", 1_000_000L, 70);
        olderExisting.metabolicAge = 30;

        GarminHistoryImporter.Result olderCandidate = importOne(
                measurement(1_000_001L, 70, metabolicAgeField(30)),
                Collections.singletonList(youngerExisting));
        GarminHistoryImporter.Result youngerCandidate = importOne(
                measurement(1_000_001L, 70, metabolicAgeField(28)),
                Collections.singletonList(olderExisting));
        GarminHistoryImporter.Result withinTolerance = importOne(
                measurement(1_000_001L, 70, metabolicAgeField(29)),
                Collections.singletonList(olderExisting));

        assertEquals(1, olderCandidate.candidates.size());
        assertEquals(1, youngerCandidate.candidates.size());
        assertEquals(0, withinTolerance.candidates.size());
    }

    @Test
    public void duplicateWindowIncludesBothExactBoundaries() throws Exception {
        long existingDate = 20_000_000L;
        Weight existing = weight("user-one", existingDate, 70);

        GarminHistoryImporter.Result earlierBoundary = importOne(
                measurement(existingDate - DUPLICATE_WINDOW_MILLIS, 70, ""),
                Collections.singletonList(existing));
        GarminHistoryImporter.Result laterBoundary = importOne(
                measurement(existingDate + DUPLICATE_WINDOW_MILLIS, 70, ""),
                Collections.singletonList(existing));
        GarminHistoryImporter.Result outsideBoundary = importOne(
                measurement(existingDate + DUPLICATE_WINDOW_MILLIS + 1, 70, ""),
                Collections.singletonList(existing));

        assertEquals(0, earlierBoundary.candidates.size());
        assertEquals(0, laterBoundary.candidates.size());
        assertEquals(1, outsideBoundary.candidates.size());
    }

    @Test
    public void duplicateDetectionDoesNotDependOnExistingSortOrder() throws Exception {
        Weight oldest = weight("user-one", 1_000_000L, 60);
        Weight matching = weight("user-one", 20_000_000L, 70);
        Weight newest = weight("user-one", 40_000_000L, 80);

        GarminHistoryImporter.Result result = importOne(
                measurement(20_000_000L, 70, ""),
                Arrays.asList(oldest, newest, matching));

        assertEquals(0, result.candidates.size());
    }

    @Test
    public void indexesOnlyTheSelectedUsersMeasurements() throws Exception {
        ArrayList<Weight> existing = new ArrayList<>();
        for (int index = 0; index < 1_000; index++) {
            existing.add(weight("other-user", 1_000_000L + index, 70));
        }
        existing.add(weight("user-one", 1_000_000L, 70));

        GarminHistoryImporter.Result result = importOne(
                measurement(1_000_000L, 70, ""), existing);

        assertEquals(0, result.candidates.size());
        assertEquals(1, result.comparisons);
    }

    @Test
    public void repeatedImportsAndRepeatedSummariesDoNotAddDuplicates() throws Exception {
        String repeated = history(
                measurement(1_000_000L, 70, ""),
                measurement(1_000_000L, 70, ""));
        GarminHistoryImporter importer = new GarminHistoryImporter();

        GarminHistoryImporter.Result first = importer.importHistory(
                repeated, user("user-one"), Collections.emptyList(), (completed, total) -> {});
        GarminHistoryImporter.Result second = importer.importHistory(
                repeated, user("user-one"), first.candidates, (completed, total) -> {});

        assertEquals(1, first.candidates.size());
        assertEquals(0, second.candidates.size());
    }

    @Test
    public void dateBucketsBoundComparisonsForLargeHistories() throws Exception {
        ArrayList<Weight> existing = new ArrayList<>();
        long day = 24 * 60 * 60 * 1000L;
        for (int index = 0; index < 10_000; index++) {
            existing.add(weight("user-one", index * day, 70));
        }

        GarminHistoryImporter.Result result = importOne(
                measurement(5_000 * day, 70, ""), existing);

        assertEquals(0, result.candidates.size());
        assertTrue("date index should inspect only nearby candidates", result.comparisons <= 3);
    }

    private static GarminHistoryImporter.Result importOne(
            String measurement, List<Weight> existing) throws Exception {
        return new GarminHistoryImporter().importHistory(
                history(measurement), user("user-one"), existing, (completed, total) -> {});
    }

    private static User user(String uuid) {
        User user = new User();
        user.uuid = uuid;
        user.setHeightCentimeters(180);
        user.birthdate = new java.util.GregorianCalendar(1928, java.util.Calendar.JANUARY, 1).getTimeInMillis();
        user.isMale = true;
        return user;
    }

    private static Weight weight(String uuid, long date, double kilograms) {
        Weight weight = new Weight();
        weight.uuid = uuid;
        weight.date = date;
        weight.weight = kilograms;
        return weight;
    }

    private static String history(String... measurements) {
        StringBuilder json = new StringBuilder("{\"dailyWeightSummaries\":[");
        for (int index = 0; index < measurements.length; index++) {
            if (index > 0) json.append(',');
            json.append("{\"latestWeight\":").append(measurements[index]).append('}');
        }
        return json.append("]}").toString();
    }

    private static String measurement(long date, double kilograms, String extraFields) {
        return "{\"timestampGMT\":" + date + ",\"weight\":"
                + Math.round(kilograms * 1000) + extraFields + "}";
    }

    private static String metabolicAgeField(int years) {
        return ",\"metabolicAge\":" + years * 365250L * 86400L;
    }

    private static String historyJson() {
        return "{\"dailyWeightSummaries\":["
                + "{\"latestWeight\":{\"timestampGMT\":1000000,\"weight\":70000,"
                + "\"bodyFat\":20,\"bodyWater\":55,\"visceralFat\":8,"
                + "\"physiqueRating\":5,\"muscleMass\":50000,\"boneMass\":3000}},"
                + "{\"latestWeight\":{\"date\":20000000,\"weight\":71250,"
                + "\"metabolicAge\":" + 30L * 365250 * 86400 + ",\"muscleMass\":50500,"
                + "\"boneMass\":3100}},"
                + "{\"latestWeight\":{\"weight\":80000}}]}";
    }
}
