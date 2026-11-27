package com.quantrity.antscaledisplay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.junit.Test;

import java.util.Collections;

public class PersistenceCharacterizationTest {
    @Test
    public void currentAndLegacyUsersSurviveRoundTrip() throws Exception {
        JSONArray fixture = new JSONArray(FixtureLoader.load("users.json"));

        User current = new User(fixture.getJSONObject(0));
        User currentReloaded = roundTrip(current);
        assertEquals("user-current-001", currentReloaded.uuid);
        assertEquals(User.MassUnit.KG, currentReloaded.mass_unit);
        assertEquals(168, currentReloaded.heightCentimeters());
        assertTrue(currentReloaded.autoupload);
        assertTrue(currentReloaded.show_fat_mass);
        assertEquals("oauth1-token-placeholder", currentReloaded.garminOauth1Token);
        assertEquals("oauth2-access-placeholder", currentReloaded.garminOauth2Token);
        assertEquals("di-refresh-placeholder", currentReloaded.garminDiRefreshToken);
        assertEquals("GARMIN_CONNECT_MOBILE_ANDROID_DI_2025Q2",
                currentReloaded.garminDiClientId);

        User legacy = new User(fixture.getJSONObject(1));
        assertEquals(User.MassUnit.LB, legacy.mass_unit);
        assertEquals(180, legacy.heightCentimeters());
        assertTrue(legacy.autoupload);
        assertFalse(legacy.show_fat_mass);

        User legacyReloaded = roundTrip(legacy);
        assertEquals("user-legacy-002", legacyReloaded.uuid);
        assertEquals(User.MassUnit.LB, legacyReloaded.mass_unit);
        assertEquals(5, legacyReloaded.heightFeet());
        assertEquals(11, legacyReloaded.heightInches());
        assertTrue(legacyReloaded.isLifetimeAthlete);
    }

    @Test
    public void heightAndUnitPreferenceRoundTripForAllProfileUnits() throws Exception {
        User user = new User(new JSONArray(FixtureLoader.load("users.json")).getJSONObject(0));
        for (User.MassUnit massUnit : User.MassUnit.values()) {
            user.mass_unit = massUnit;
            user.setHeightCentimeters(168);
            User metric = roundTrip(user);
            assertEquals(massUnit, metric.mass_unit);
            assertTrue(metric.usesCentimeters());
            assertEquals(168, metric.heightCentimeters());

            user.setHeightInFeetAndInches(5, 11);
            User imperial = roundTrip(user);
            assertEquals(massUnit, imperial.mass_unit);
            assertFalse(imperial.usesCentimeters());
            assertEquals(5, imperial.heightFeet());
            assertEquals(11, imperial.heightInches());
            assertEquals(180, imperial.heightCentimeters());
        }
    }

    @Test
    public void currentAndLegacyWeightsSurviveRoundTrip() throws Exception {
        JSONArray fixture = new JSONArray(FixtureLoader.load("history.json"));

        Weight current = new Weight(fixture.getJSONObject(0));
        Weight currentReloaded = roundTrip(current);
        assertTrue(current.equals(currentReloaded));
        assertEquals(25.1, currentReloaded.trunkPercentFat, 0.0001);
        assertEquals(45.1, currentReloaded.muscleMass, 0.0001);

        Weight legacy = new Weight(fixture.getJSONObject(1));
        assertEquals(1750.0, legacy.basalMet, 0.0001);
        assertEquals(-1.0, legacy.activeMet, 0.0001);

        Weight legacyReloaded = roundTrip(legacy);
        assertTrue(legacy.equals(legacyReloaded));
    }

    @Test
    public void goalsSurviveRoundTrip() throws Exception {
        JSONArray fixture = new JSONArray(FixtureLoader.load("goals.json"));
        for (int i = 0; i < fixture.length(); i++) {
            Goal original = new Goal(fixture.getJSONObject(i));
            Goal reloaded = roundTrip(original);
            assertEquals(original.uuid, reloaded.uuid);
            assertEquals(original.start_date, reloaded.start_date);
            assertEquals(original.end_date, reloaded.end_date);
            assertEquals(original.start_value, reloaded.start_value, 0.0001);
            assertEquals(original.end_value, reloaded.end_value, 0.0001);
            assertEquals(original.type, reloaded.type);
            assertEquals(original.color, reloaded.color);
            assertEquals(original.show_fat_mass, reloaded.show_fat_mass);
        }
    }

    private static User roundTrip(User user) {
        UserJsonCodec codec = new UserJsonCodec();
        return codec.decode(codec.encode(Collections.singletonList(user)).value).value.get(0);
    }

    private static Weight roundTrip(Weight weight) {
        WeightJsonCodec codec = new WeightJsonCodec();
        return codec.decode(codec.encode(Collections.singletonList(weight)).value).value.get(0);
    }

    private static Goal roundTrip(Goal goal) {
        GoalJsonCodec codec = new GoalJsonCodec();
        return codec.decode(codec.encode(Collections.singletonList(goal)).value).value.get(0);
    }
}
