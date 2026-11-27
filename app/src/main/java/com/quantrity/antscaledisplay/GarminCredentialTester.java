package com.quantrity.antscaledisplay;

/** Tests freshly entered Garmin credentials without reading or writing the app's saved users. */
final class GarminCredentialTester {
    static final class Attempt {
        final GarminAuthenticator.SignInReport report;
        final DiTokenSet tokens;

        Attempt(GarminAuthenticator.SignInReport report, DiTokenSet tokens) {
            this.report = report;
            this.tokens = report.isSuccess() ? tokens : null;
        }
    }

    private final GarminHttpClient http;
    private final MfaCodeProvider mfaProvider;
    private final GarminAuthenticator.Clock clock;

    GarminCredentialTester(GarminHttpClient http, MfaCodeProvider mfaProvider) {
        this(http, mfaProvider, () -> System.currentTimeMillis() / 1000);
    }

    GarminCredentialTester(GarminHttpClient http, MfaCodeProvider mfaProvider,
                           GarminAuthenticator.Clock clock) {
        this.http = http;
        this.mfaProvider = mfaProvider;
        this.clock = clock;
    }

    Attempt test(String username, String password) {
        MemoryTokenStore store = new MemoryTokenStore();
        GarminAuthenticator authenticator = new GarminAuthenticator(http, store, mfaProvider, clock);
        return new Attempt(authenticator.signInDetailed(username, password, true), store.tokens);
    }

    private static final class MemoryTokenStore implements GarminAuthenticator.TokenStore {
        private DiTokenSet tokens;

        @Override public GarminAuthenticator.SavedSession savedSession() {
            return new GarminAuthenticator.SavedSession(null, -1, null, null, false);
        }

        @Override public GarminAuthenticator.TokenWrite discardLegacySession() {
            return GarminAuthenticator.TokenWrite.SAVED;
        }

        @Override public GarminAuthenticator.TokenWrite storeDi(DiTokenSet replacement,
                                                                 GarminAuthenticator.Persistence mode) {
            tokens = replacement;
            return GarminAuthenticator.TokenWrite.SAVED;
        }

        @Override public void scheduleRefresh() {}
    }
}
