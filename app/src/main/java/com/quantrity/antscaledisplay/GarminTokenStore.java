package com.quantrity.antscaledisplay;

import android.content.Context;

/** Persists a session only while its original connection is still current. */
final class GarminTokenStore implements GarminAuthenticator.TokenStore {
    private final Context context;
    private final AppRepository repository;
    private User current;

    GarminTokenStore(Context context, User user) {
        this.context = context.getApplicationContext();
        repository = AppRepository.get(this.context);
        current = user == null ? null : user.copy();
    }

    @Override public GarminAuthenticator.SavedSession savedSession() {
        if (current == null) return new GarminAuthenticator.SavedSession(null, -1, null, null, false);
        boolean legacyCredentials = DiTokenSet.hasValue(current.garminOauth1Token)
                || DiTokenSet.hasValue(current.garminOauth1TokenSecret);
        return new GarminAuthenticator.SavedSession(current.garminOauth2Token,
                current.garminOauth2ExpiryTimestamp, current.garminDiRefreshToken,
                current.garminDiClientId, legacyCredentials);
    }

    @Override public GarminAuthenticator.TokenWrite discardLegacySession() {
        if (current == null) return GarminAuthenticator.TokenWrite.SUPERSEDED;
        GarminAuthenticator.TokenWrite written = acceptCommitted(
                repository.discardLegacyGarminSessionSynchronously(current));
        if (written == GarminAuthenticator.TokenWrite.SAVED) {
            repository.withCurrentGarminConnection(current, user -> {
                GarminTokenRefreshScheduler.cancel(context, user);
                return true;
            });
        }
        return written;
    }

    @Override public GarminAuthenticator.TokenWrite storeDi(DiTokenSet tokens,
                                                            GarminAuthenticator.Persistence mode) {
        if (current == null) return GarminAuthenticator.TokenWrite.SUPERSEDED;
        GarminAuthenticator.TokenWrite written = acceptCommitted(
                repository.storeGarminTokensSynchronously(current, tokens));
        if (written == GarminAuthenticator.TokenWrite.SAVED
                && mode == GarminAuthenticator.Persistence.FOREGROUND) {
            scheduleRefresh();
        }
        return written;
    }

    @Override public void scheduleRefresh() {
        if (current != null && savedSession().hasRenewal()) scheduleCurrentRefresh();
    }

    RepositoryResult<Boolean> scheduleCurrentRefresh() {
        return repository.withCurrentGarminConnection(current,
                user -> GarminTokenRefreshScheduler.schedule(context, user));
    }

    private GarminAuthenticator.TokenWrite acceptCommitted(RepositoryResult<User> result) {
        if (!result.isSuccess()) return GarminAuthenticator.TokenWrite.FAILED;
        if (result.value == null) return GarminAuthenticator.TokenWrite.SUPERSEDED;
        current = result.value;
        return GarminAuthenticator.TokenWrite.SAVED;
    }
}
