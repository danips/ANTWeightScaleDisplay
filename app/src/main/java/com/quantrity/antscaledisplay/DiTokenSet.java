package com.quantrity.antscaledisplay;

/** A complete set returned by Garmin's DI exchange or renewal endpoint. */
final class DiTokenSet {
    final String accessToken;
    final long accessExpiry;
    final String refreshToken;
    final String clientId;

    private DiTokenSet(String accessToken, long accessExpiry, String refreshToken, String clientId) {
        this.accessToken = accessToken;
        this.accessExpiry = accessExpiry;
        this.refreshToken = refreshToken;
        this.clientId = clientId;
    }

    static DiTokenSet fromResponse(String accessToken, long now, long lifetime,
                                   String refreshToken, String clientId) {
        if (!hasValue(accessToken) || !hasValue(refreshToken) || !hasValue(clientId)
                || now < 0 || lifetime <= 0 || lifetime > Long.MAX_VALUE - now) return null;
        return new DiTokenSet(accessToken, now + lifetime, refreshToken, clientId);
    }

    void applyTo(User user) {
        user.clearLegacyGarminTokens();
        user.garminOauth2Token = accessToken;
        user.garminOauth2ExpiryTimestamp = accessExpiry;
        user.garminDiRefreshToken = refreshToken;
        user.garminDiClientId = clientId;
    }

    static boolean hasValue(String value) {
        return value != null && !value.trim().isEmpty();
    }
}
