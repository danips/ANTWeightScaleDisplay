package com.quantrity.antscaledisplay;

import android.content.Context;

import androidx.annotation.NonNull;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.Serializable;
import java.util.Calendar;
import java.util.Locale;
import java.util.Objects;

public class User {
    public enum MassUnit implements Serializable {
        KG, LB, ST;

        public String getStatus() {
            return this.name();
        }
    }

    String uuid;
    String name;
    boolean isMale;
    long birthdate;
    private enum HeightUnit { CENTIMETERS, FEET_AND_INCHES }
    private HeightUnit heightUnit = HeightUnit.FEET_AND_INCHES;
    private long heightHundredthsCm;
    int activity_level;
    boolean isLifetimeAthlete;
    MassUnit mass_unit;
    boolean autoupload;
    boolean show_fat_mass;

    String gc_user;
    String gc_pass;
    String garminOauth1Token;
    String garminOauth1TokenSecret;
    String garminOauth1MfaToken;
    long garminOauth1MfaExpirationTimestamp;
    String garminOauth2Token;
    long garminOauth2ExpiryTimestamp;
    String garminDiRefreshToken;
    String garminDiClientId;
    String email_to;

    public User() {}

    public User(JSONObject obj) throws JSONException {
        deserializeFromObj(obj);
    }

    /** Explicit complete copy used by repository mutation snapshots. */
    User copy() {
        User copy = new User();
        copy.uuid = uuid;
        copy.name = name;
        copy.isMale = isMale;
        copy.birthdate = birthdate;
        copy.heightHundredthsCm = heightHundredthsCm;
        copy.heightUnit = heightUnit;
        copy.activity_level = activity_level;
        copy.isLifetimeAthlete = isLifetimeAthlete;
        copy.mass_unit = mass_unit;
        copy.autoupload = autoupload;
        copy.show_fat_mass = show_fat_mass;
        copy.gc_user = gc_user;
        copy.gc_pass = gc_pass;
        copy.copyGarminTokensFrom(this);
        copy.email_to = email_to;
        return copy;
    }

    boolean hasSameProfile(User other) {
        return Objects.equals(uuid, other.uuid) && Objects.equals(name, other.name)
                && isMale == other.isMale && birthdate == other.birthdate
                && heightHundredthsCm == other.heightHundredthsCm && heightUnit == other.heightUnit
                && activity_level == other.activity_level && isLifetimeAthlete == other.isLifetimeAthlete
                && mass_unit == other.mass_unit && autoupload == other.autoupload
                && show_fat_mass == other.show_fat_mass && Objects.equals(email_to, other.email_to)
                && hasSameGarminLogin(other);
    }

    boolean hasSameGarminLogin(User other) {
        return Objects.equals(gc_user, other.gc_user) && Objects.equals(gc_pass, other.gc_pass);
    }

    boolean hasSameGarminTokens(User other) {
        return Objects.equals(garminOauth1Token, other.garminOauth1Token)
                && Objects.equals(garminOauth1TokenSecret, other.garminOauth1TokenSecret)
                && Objects.equals(garminOauth1MfaToken, other.garminOauth1MfaToken)
                && garminOauth1MfaExpirationTimestamp == other.garminOauth1MfaExpirationTimestamp
                && Objects.equals(garminOauth2Token, other.garminOauth2Token)
                && garminOauth2ExpiryTimestamp == other.garminOauth2ExpiryTimestamp
                && Objects.equals(garminDiRefreshToken, other.garminDiRefreshToken)
                && Objects.equals(garminDiClientId, other.garminDiClientId);
    }

    void clearLegacyGarminTokens() {
        garminOauth1Token = null;
        garminOauth1TokenSecret = null;
        garminOauth1MfaToken = null;
        garminOauth1MfaExpirationTimestamp = -1;
    }

    void copyGarminTokensFrom(User source) {
        garminOauth1Token = source.garminOauth1Token;
        garminOauth1TokenSecret = source.garminOauth1TokenSecret;
        garminOauth1MfaToken = source.garminOauth1MfaToken;
        garminOauth1MfaExpirationTimestamp = source.garminOauth1MfaExpirationTimestamp;
        garminOauth2Token = source.garminOauth2Token;
        garminOauth2ExpiryTimestamp = source.garminOauth2ExpiryTimestamp;
        garminDiRefreshToken = source.garminDiRefreshToken;
        garminDiClientId = source.garminDiClientId;
    }

    void setHeightCentimeters(int centimeters) {
        heightHundredthsCm = 100L * centimeters;
        heightUnit = HeightUnit.CENTIMETERS;
    }

    void setHeightInFeetAndInches(int feet, int inches) {
        heightHundredthsCm = (12L * feet + inches) * 254;
        heightUnit = HeightUnit.FEET_AND_INCHES;
    }

    boolean usesCentimeters() { return heightUnit == HeightUnit.CENTIMETERS; }
    long heightCentimeters() { return heightHundredthsCm / 100; }
    long heightFeet() { return Math.round(heightHundredthsCm / 254.0) / 12; }
    long heightInches() { return Math.round(heightHundredthsCm / 254.0) % 12; }

    int ageAt(long date) { return calcAge(birthdate, date); }

    static int calcAge(long birth, long date) {
        Calendar dob = Calendar.getInstance();
        dob.setTimeInMillis(birth);
        Calendar when = Calendar.getInstance();
        when.setTimeInMillis(date);
        int age = when.get(Calendar.YEAR) - dob.get(Calendar.YEAR);
        int month = when.get(Calendar.MONTH);
        int birthMonth = dob.get(Calendar.MONTH);
        if (month < birthMonth || (month == birthMonth
                && when.get(Calendar.DAY_OF_MONTH) < dob.get(Calendar.DAY_OF_MONTH))) age--;
        return age;
    }

    private void deserializeFromObj(JSONObject obj) throws JSONException {
        this.uuid = obj.getString("uuid");
        this.name = obj.getString("name");
        this.isMale = obj.getBoolean("isMale");
        if (obj.has("birthdate")) this.birthdate = obj.getLong("birthdate");
        else {
            Calendar birthdate = Calendar.getInstance();
            int year  = birthdate.get(Calendar.YEAR) - obj.getInt("age");
            birthdate.set(year, Calendar.JANUARY, 1, 0, 0, 0);
            birthdate.set(Calendar.MILLISECOND, 0);
            this.birthdate = birthdate.getTimeInMillis();
        }

        try {
            this.mass_unit = MassUnit.valueOf(obj.getString("mass_unit"));
        } catch (JSONException e)
        {
            this.mass_unit = obj.getBoolean("usesKg") ? MassUnit.KG : MassUnit.LB;
        }
        if (obj.getBoolean("usesCm")) {
            setHeightCentimeters(obj.getInt("height_cm"));
        } else {
            setHeightInFeetAndInches(obj.getInt("height_ft"), obj.getInt("height_in"));
        }
        this.activity_level = obj.getInt("activity_level");
        this.isLifetimeAthlete = obj.getBoolean("isLifetimeAthlete");
        if (obj.has("gc_user")) this.gc_user = obj.getString("gc_user");
        if (obj.has("gc_pass")) this.gc_pass = obj.getString("gc_pass");
        if (obj.has("garminOauth1Token")) this.garminOauth1Token = obj.getString("garminOauth1Token");
        if (obj.has("garminOauth1TokenSecret")) this.garminOauth1TokenSecret = obj.getString("garminOauth1TokenSecret");
        if (obj.has("garminOauth1MfaToken")) this.garminOauth1MfaToken = obj.getString("garminOauth1MfaToken");
        if (obj.has("garminOauth1MfaExpirationTimestamp")) this.garminOauth1MfaExpirationTimestamp = obj.getLong("garminOauth1MfaExpirationTimestamp");
        if (obj.has("garminOauth2Token")) this.garminOauth2Token = obj.getString("garminOauth2Token");
        if (obj.has("garminOauth2ExpiryTimestamp")) this.garminOauth2ExpiryTimestamp = obj.getLong("garminOauth2ExpiryTimestamp");
        if (obj.has("garminDiRefreshToken")) this.garminDiRefreshToken = obj.getString("garminDiRefreshToken");
        if (obj.has("garminDiClientId")) this.garminDiClientId = obj.getString("garminDiClientId");
        if (obj.has("email_to")) this.email_to = obj.getString("email_to");

        this.autoupload = !obj.has("autoupload") || obj.getBoolean("autoupload");
        this.show_fat_mass = (obj.has("show_fat_mass")) && obj.getBoolean("show_fat_mass");
    }

    JSONObject serializeToObj() throws JSONException {
        JSONObject serializedObj = new JSONObject();

        serializedObj.put("uuid", this.uuid);
        serializedObj.put("name", this.name);
        serializedObj.put("isMale", this.isMale);
        serializedObj.put("birthdate", this.birthdate);
        if (usesCentimeters()) {
            serializedObj.put("height_cm", heightCentimeters());
        } else {
            serializedObj.put("height_ft", heightFeet());
            serializedObj.put("height_in", heightInches());
        }
        serializedObj.put("activity_level", this.activity_level);
        serializedObj.put("isLifetimeAthlete", this.isLifetimeAthlete);
        serializedObj.put("usesCm", usesCentimeters());
        serializedObj.put("mass_unit", this.mass_unit.getStatus());
        serializedObj.put("gc_user", this.gc_user);
        serializedObj.put("garminOauth1Token",this.garminOauth1Token);
        serializedObj.put("garminOauth1TokenSecret",this.garminOauth1TokenSecret);
        serializedObj.put("garminOauth1MfaToken",this.garminOauth1MfaToken);
        serializedObj.put("garminOauth1MfaExpirationTimestamp",this.garminOauth1MfaExpirationTimestamp);
        serializedObj.put("garminOauth2Token",this.garminOauth2Token);
        serializedObj.put("garminOauth2ExpiryTimestamp",this.garminOauth2ExpiryTimestamp);
        serializedObj.put("garminDiRefreshToken", this.garminDiRefreshToken);
        serializedObj.put("garminDiClientId", this.garminDiClientId);
        serializedObj.put("gc_pass", this.gc_pass);
        serializedObj.put("email_to", this.email_to);

        serializedObj.put("autoupload", this.autoupload);
        serializedObj.put("show_fat_mass", this.show_fat_mass);

        return serializedObj;
    }

    @NonNull
    public String toString() {
        return name;
    }

    String printMass(Context c, double mass) {
        return printMass(c, mass, true, false);
    }

    String printMass(Context c, double mass, boolean show_units, boolean ignore_stones) {
        int format = R.string.edit_user_fragment_units_tag_kg;
        double value = mass;
        if ((this.mass_unit == User.MassUnit.LB) ||
                (ignore_stones && this.mass_unit == User.MassUnit.ST)) {
            format = R.string.edit_user_fragment_units_tag_lb;
            value = MassConverter.kilogramsToPounds(mass);
        } else if (this.mass_unit == User.MassUnit.ST) {
            MassConverter.StonePounds stonePounds = MassConverter.toStonePounds(mass);
            if (!show_units)
            {
                return String.format(Locale.getDefault(),"%1$.1f", stonePounds.stones);
            }

            if (stonePounds.stones == 0)
            {
                format = R.string.edit_user_fragment_units_tag_lb;
                value = MassConverter.kilogramsToPounds(mass);
            }
            else
            {
                return String.format(c.getString(R.string.edit_user_fragment_units_tag_st),
                        stonePounds.stones, stonePounds.pounds);
            }
        }
        if (show_units)
        {
            return String.format(c.getString(format), value);
        }
        else
        {
            return String.format(Locale.getDefault(),"%1$.1f", value);
        }
    }

}
