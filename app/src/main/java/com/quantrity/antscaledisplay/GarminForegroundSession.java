package com.quantrity.antscaledisplay;

import android.content.Context;

import androidx.activity.ComponentActivity;

import java.io.File;

/** Composes interactive authentication and weight operations for one foreground workflow. */
final class GarminForegroundSession {
    private final User user;
    private final GarminAuthenticator authenticator;
    private final GarminWeightService weightService;

    GarminForegroundSession(User user, ComponentActivity activity) {
        this(user, activity, new DialogMfaCodeProvider(activity));
    }

    GarminForegroundSession(User user, Context context,
                            MfaCodeProvider mfaCodeProvider) {
        User latest = user == null ? null : AppRepository.get(context).findUser(user.uuid);
        this.user = latest != null && latest.hasSameGarminLogin(user) ? latest : null;
        GarminHttpClient http = new GarminHttpClient();
        GarminTokenStore tokenStore = new GarminTokenStore(
                context.getApplicationContext(), this.user);
        authenticator = new GarminAuthenticator(
                http, tokenStore, mfaCodeProvider);
        weightService = new GarminWeightService(http, authenticator);
    }

    GarminAuthenticator.SignInReport signInDetailed() {
        if (user == null) return authenticator.signInDetailed(null, null, false);
        return authenticator.signInDetailed(user.gc_user, user.gc_pass, false);
    }

    String upload(File fitFile) {
        return weightService.upload(fitFile);
    }

    String downloadHistory() {
        return weightService.downloadHistory();
    }
}
