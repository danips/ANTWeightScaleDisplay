package com.quantrity.antscaledisplay;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Garmin SSO/OAuth authentication independent of Android UI and persistence details. */
final class GarminAuthenticator {
    private static final String TAG = "GarminAuth";
    private static final String MOBILE_LOGIN_URL = "https://sso.garmin.com/mobile/api/login";
    private static final String MOBILE_MFA_URL =
            "https://sso.garmin.com/mobile/api/mfa/verifyCode";
    private static final String MOBILE_CLIENT_ID = "GCM_IOS_DARK";
    private static final String MOBILE_SERVICE_URL =
            "https://mobile.integration.garmin.com/gcm/ios";
    private static final String MOBILE_USER_AGENT =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_7 like Mac OS X) "
                    + "AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148";
    private static final String DI_TOKEN_URL =
            "https://diauth.garmin.com/di-oauth2-service/oauth/token";
    private static final String DI_GRANT_TYPE =
            "https://connectapi.garmin.com/di-oauth2-service/oauth/grant/service_ticket";
    private static final String[] DI_CLIENT_IDS = {
            "GARMIN_CONNECT_MOBILE_ANDROID_DI_2025Q2",
            "GARMIN_CONNECT_MOBILE_ANDROID_DI_2024Q4",
            "GARMIN_CONNECT_MOBILE_ANDROID_DI",
            "GARMIN_CONNECT_MOBILE_IOS_DI"
    };

    enum SignInResult { SUCCESS, CANCELLED, INVALID, RETRY }
    enum RenewalResult { SUCCESS, RETRY, INVALID, SUPERSEDED }
    enum FailureKind {
        NONE, INVALID_CREDENTIALS, RATE_LIMITED, NETWORK, SERVER, PROTOCOL, STORAGE, CANCELLED
    }
    enum Stage {
        INPUT, SAVED_ACCESS_TOKEN, SAVED_CONNECTION, CREDENTIALS, MFA,
        DI_EXCHANGE
    }

    static final class SignInReport {
        final SignInResult result;
        final FailureKind failure;
        final Stage stage;
        final int httpStatus;
        final String detail;
        final boolean usedMfa;

        private SignInReport(SignInResult result, FailureKind failure, Stage stage,
                             int httpStatus, String detail, boolean usedMfa) {
            this.result = result;
            this.failure = failure;
            this.stage = stage;
            this.httpStatus = httpStatus;
            this.detail = detail == null ? "" : detail;
            this.usedMfa = usedMfa;
        }

        boolean isSuccess() { return result == SignInResult.SUCCESS; }
    }

    private static final class RenewalAttempt {
        final RenewalResult result;
        final FailureKind failure;
        final int httpStatus;
        final String detail;

        RenewalAttempt(RenewalResult result, FailureKind failure, int httpStatus, String detail) {
            this.result = result;
            this.failure = failure;
            this.httpStatus = httpStatus;
            this.detail = detail;
        }
    }

    enum Persistence { FOREGROUND, BACKGROUND }
    enum TokenWrite { SAVED, SUPERSEDED, FAILED }

    /** Also represents older saved profiles with only access or only renewal credentials. */
    static final class SavedSession {
        final String accessToken;
        final long accessExpiry;
        final String refreshToken;
        final String clientId;
        final boolean legacyCredentials;

        SavedSession(String accessToken, long accessExpiry, String refreshToken,
                     String clientId, boolean legacyCredentials) {
            this.accessToken = accessToken;
            this.accessExpiry = accessExpiry;
            this.refreshToken = refreshToken;
            this.clientId = clientId;
            this.legacyCredentials = legacyCredentials;
        }

        boolean hasRenewal() {
            return DiTokenSet.hasValue(refreshToken) && DiTokenSet.hasValue(clientId);
        }
    }

    interface TokenStore {
        SavedSession savedSession();
        TokenWrite discardLegacySession();
        TokenWrite storeDi(DiTokenSet replacement, Persistence persistence);
        void scheduleRefresh();
    }

    private final GarminHttpClient http;
    private final TokenStore tokens;
    private final MfaCodeProvider mfaProvider;
    private final Clock clock;

    interface Clock { long epochSeconds(); }

    GarminAuthenticator(GarminHttpClient http, TokenStore tokens, MfaCodeProvider mfaProvider) {
        this(http, tokens, mfaProvider, () -> System.currentTimeMillis() / 1000);
    }

    GarminAuthenticator(GarminHttpClient http, TokenStore tokens, MfaCodeProvider mfaProvider,
                        Clock clock) {
        this.http = http;
        this.tokens = tokens;
        this.mfaProvider = mfaProvider;
        this.clock = clock;
    }

    SignInReport signInDetailed(String username, String password, boolean forceCredentials) {
        SavedSession saved = tokens.savedSession();
        if (saved.legacyCredentials && !saved.hasRenewal()) {
            TokenWrite discarded = tokens.discardLegacySession();
            if (discarded != TokenWrite.SAVED) {
                return report(discarded == TokenWrite.SUPERSEDED
                                ? SignInResult.INVALID : SignInResult.RETRY,
                        FailureKind.STORAGE, Stage.SAVED_CONNECTION, -1,
                        discarded == TokenWrite.SUPERSEDED ? "The Garmin connection changed"
                                : "Legacy Garmin tokens could not be discarded", false);
            }
            saved = tokens.savedSession();
        }
        if (!hasText(username) || !hasText(password)) {
            return report(SignInResult.INVALID, FailureKind.INVALID_CREDENTIALS, Stage.INPUT,
                    -1, "Garmin username and password are required", false);
        }
        if (!forceCredentials && hasValidAccessToken(saved, 0)) {
            tokens.scheduleRefresh();
            return report(SignInResult.SUCCESS, FailureKind.NONE, Stage.SAVED_ACCESS_TOKEN,
                    -1, "A saved Garmin access token is still valid", false);
        }
        boolean usedMfa = false;
        Stage currentStage = Stage.CREDENTIALS;
        try {
            http.resetSession();
            Map<String, String> mobileParameters = mobileParameters();
            Map<String, String> mobileHeaders = mobileHeaders();
            JSONObject login = new JSONObject();
            login.put("username", sanitize(username));
            login.put("password", sanitize(password));
            login.put("rememberMe", true);
            login.put("captchaToken", "");
            GarminHttpClient.Response response = http.executeJson(
                    "POST", MOBILE_LOGIN_URL, mobileParameters, login, mobileHeaders, true);
            traceMobile(Stage.CREDENTIALS, response);
            if (response.code == 400 || response.code == 401
                    || response.code == 403) {
                return responseFailure(Stage.CREDENTIALS, response, true, false);
            }
            if (response.code == 429 || response.code >= 500) {
                return responseFailure(Stage.CREDENTIALS, response, false, false);
            }
            if (response.code != 200) {
                return responseFailure(Stage.CREDENTIALS, response, false, false);
            }

            JSONObject loginResult;
            try {
                loginResult = new JSONObject(response.body);
            } catch (Exception exception) {
                return report(SignInResult.INVALID, FailureKind.PROTOCOL, Stage.CREDENTIALS,
                        response.code, responseDetail(response,
                                "Garmin mobile login returned a non-JSON response"), false);
            }
            String responseType = mobileResponseType(loginResult);
            if ("INVALID_USERNAME_PASSWORD".equals(responseType)) {
                return report(SignInResult.INVALID, FailureKind.INVALID_CREDENTIALS,
                        Stage.CREDENTIALS, response.code,
                        "Garmin rejected the username or password", false);
            }
            if ("CAPTCHA_REQUIRED".equals(responseType)) {
                return report(SignInResult.RETRY, FailureKind.PROTOCOL, Stage.CREDENTIALS,
                        response.code, "Garmin requires a CAPTCHA for this login attempt", false);
            }

            String ticket = "SUCCESSFUL".equals(responseType)
                    ? loginResult.optString("serviceTicketId", "") : "";
            if ("MFA_REQUIRED".equals(responseType)) {
                usedMfa = true;
                log("stage=MFA challenge=required");
                String code = mfaProvider == null ? null : mfaProvider.requestCode();
                if (!hasText(code)) {
                    return report(SignInResult.CANCELLED, FailureKind.CANCELLED, Stage.MFA,
                            response.code, "Garmin verification was cancelled", true);
                }
                JSONObject mfa = new JSONObject();
                JSONObject mfaInfo = loginResult.optJSONObject("customerMfaInfo");
                mfa.put("mfaMethod", mfaInfo == null
                        ? "email" : mfaInfo.optString("mfaLastMethodUsed", "email"));
                mfa.put("mfaVerificationCode", sanitize(code));
                mfa.put("rememberMyBrowser", true);
                mfa.put("reconsentList", new JSONArray());
                mfa.put("mfaSetup", false);
                currentStage = Stage.MFA;
                response = http.executeJson("POST", MOBILE_MFA_URL, mobileParameters, mfa,
                        mobileHeaders, true);
                traceMobile(Stage.MFA, response);
                if (response.code == 400 || response.code == 401 || response.code == 403
                        || response.code == 429 || response.code >= 500) {
                    return responseFailure(Stage.MFA, response, response.code != 429, true);
                }
                JSONObject mfaResult = new JSONObject(response.body);
                String mfaResponseType = mobileResponseType(mfaResult);
                if (!"SUCCESSFUL".equals(mfaResponseType)) {
                    return report(SignInResult.INVALID, FailureKind.INVALID_CREDENTIALS,
                            Stage.MFA, response.code,
                            "Garmin rejected the verification code ("
                                    + valueOr(mfaResponseType, "unknown response") + ")", true);
                }
                ticket = mfaResult.optString("serviceTicketId", "");
            } else if (!"SUCCESSFUL".equals(responseType)) {
                return report(SignInResult.INVALID, FailureKind.PROTOCOL, Stage.CREDENTIALS,
                        response.code, "Garmin mobile login returned "
                                + valueOr(responseType, "an unknown response"), false);
            }
            if (ticket.isEmpty()) {
                return report(SignInResult.INVALID, FailureKind.PROTOCOL,
                        usedMfa ? Stage.MFA : Stage.CREDENTIALS, response.code,
                        responseDetail(response, "Garmin did not return a service ticket"),
                        usedMfa);
            }

            currentStage = Stage.DI_EXCHANGE;
            RenewalAttempt exchange = exchangeServiceTicketDetailed(ticket);
            if (exchange.result == RenewalResult.SUCCESS) {
                return report(SignInResult.SUCCESS, FailureKind.NONE, Stage.DI_EXCHANGE,
                        exchange.httpStatus, usedMfa
                                ? "Garmin login and email/SMS verification succeeded"
                                : "Garmin login succeeded without a verification code", usedMfa);
            }
            return report(exchange.result == RenewalResult.RETRY
                            ? SignInResult.RETRY : SignInResult.INVALID,
                    exchange.failure, Stage.DI_EXCHANGE, exchange.httpStatus,
                    exchange.detail, usedMfa);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return report(SignInResult.CANCELLED, FailureKind.CANCELLED,
                    currentStage, -1,
                    "Garmin authentication was cancelled", usedMfa);
        } catch (Exception exception) {
            FailureKind failure = exception instanceof IOException
                    ? FailureKind.NETWORK : FailureKind.PROTOCOL;
            return report(SignInResult.RETRY, failure, currentStage, -1,
                    safeExceptionDetail(exception), usedMfa);
        }
    }

    RenewalResult renewInBackground() {
        return renewDetailed(tokens.savedSession(), Persistence.BACKGROUND).result;
    }

    String accessToken() {
        SavedSession saved = tokens.savedSession();
        if (hasValidAccessToken(saved, 60)) return saved.accessToken;
        return renewDetailed(saved, Persistence.FOREGROUND).result == RenewalResult.SUCCESS
                ? tokens.savedSession().accessToken : null;
    }

    private RenewalAttempt renewDetailed(SavedSession saved, Persistence persistence) {
        if (saved.hasRenewal()) return refreshDiDetailed(saved, persistence);
        return new RenewalAttempt(RenewalResult.INVALID, FailureKind.PROTOCOL, -1,
                "No saved Garmin DI renewal credentials are available");
    }

    private RenewalAttempt exchangeServiceTicketDetailed(String ticket) {
        GarminHttpClient.Response lastResponse = null;
        try {
            for (String clientId : DI_CLIENT_IDS) {
                Map<String, String> form = new HashMap<>();
                form.put("client_id", clientId);
                form.put("service_ticket", ticket);
                form.put("grant_type", DI_GRANT_TYPE);
                form.put("service_url", MOBILE_SERVICE_URL);
                GarminHttpClient.Response response = http.execute("POST", DI_TOKEN_URL,
                        null, form, diHeaders(clientId), true);
                trace(Stage.DI_EXCHANGE, response);
                lastResponse = response;
                if (response.code == 200) {
                    JSONObject json = new JSONObject(response.body);
                    String access = json.optString("access_token", "");
                    String refresh = json.optString("refresh_token", "");
                    DiTokenSet replacement = DiTokenSet.fromResponse(access, clock.epochSeconds(),
                            json.optLong("expires_in", 3600), refresh, clientId);
                    return persist(replacement, Persistence.FOREGROUND, response.code);
                }
                if (temporary(response.code)) return renewalFailure(Stage.DI_EXCHANGE, response);
            }
            return lastResponse == null
                    ? new RenewalAttempt(RenewalResult.INVALID, FailureKind.PROTOCOL, -1,
                            "No Garmin DI client configuration was available")
                    : renewalFailure(Stage.DI_EXCHANGE, lastResponse);
        } catch (Exception exception) {
            return new RenewalAttempt(RenewalResult.RETRY,
                    exception instanceof IOException ? FailureKind.NETWORK : FailureKind.PROTOCOL,
                    -1, safeExceptionDetail(exception));
        }
    }

    private RenewalAttempt refreshDiDetailed(SavedSession saved, Persistence persistence) {
        try {
            Map<String, String> form = new HashMap<>();
            form.put("grant_type", "refresh_token");
            form.put("client_id", saved.clientId);
            form.put("refresh_token", saved.refreshToken);
            GarminHttpClient.Response response = http.execute("POST", DI_TOKEN_URL,
                    null, form, diHeaders(saved.clientId), true);
            trace(Stage.DI_EXCHANGE, response);
            if (response.code != 200) return renewalFailure(Stage.DI_EXCHANGE, response);
            JSONObject json = new JSONObject(response.body);
            String access = json.optString("access_token", "");
            String refresh = json.optString("refresh_token", saved.refreshToken);
            DiTokenSet replacement = DiTokenSet.fromResponse(access, clock.epochSeconds(),
                    json.optLong("expires_in", 3600), refresh, saved.clientId);
            return persist(replacement, persistence, response.code);
        } catch (Exception exception) {
            return new RenewalAttempt(RenewalResult.RETRY,
                    exception instanceof IOException ? FailureKind.NETWORK : FailureKind.PROTOCOL,
                    -1, safeExceptionDetail(exception));
        }
    }

    private static RenewalAttempt renewalFailure(Stage stage,
                                                  GarminHttpClient.Response response) {
        FailureKind failure = classify(response, false);
        return new RenewalAttempt(temporary(response.code)
                ? RenewalResult.RETRY : RenewalResult.INVALID, failure, response.code,
                response.code == 429 ? rateLimitDetail(response)
                        : responseDetail(response, defaultResponseDetail(stage, response.code)));
    }

    private static Map<String, String> diHeaders(String clientId) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Authorization", "Basic " + base64Ascii(clientId + ":"));
        headers.put("Accept", "application/json,text/html;q=0.9,*/*;q=0.8");
        headers.put("Content-Type", "application/x-www-form-urlencoded");
        headers.put("Cache-Control", "no-cache");
        return headers;
    }

    private static String base64Ascii(String value) {
        final char[] alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
                .toCharArray();
        byte[] bytes = value.getBytes(StandardCharsets.US_ASCII);
        StringBuilder result = new StringBuilder((bytes.length + 2) / 3 * 4);
        for (int index = 0; index < bytes.length; index += 3) {
            int first = bytes[index] & 0xff;
            int second = index + 1 < bytes.length ? bytes[index + 1] & 0xff : 0;
            int third = index + 2 < bytes.length ? bytes[index + 2] & 0xff : 0;
            int block = (first << 16) | (second << 8) | third;
            result.append(alphabet[(block >>> 18) & 0x3f]);
            result.append(alphabet[(block >>> 12) & 0x3f]);
            result.append(index + 1 < bytes.length ? alphabet[(block >>> 6) & 0x3f] : '=');
            result.append(index + 2 < bytes.length ? alphabet[block & 0x3f] : '=');
        }
        return result.toString();
    }

    private boolean hasValidAccessToken(SavedSession saved, long safetySeconds) {
        return hasText(saved.accessToken) && saved.accessExpiry > clock.epochSeconds() + safetySeconds;
    }

    private RenewalAttempt persist(DiTokenSet replacement, Persistence persistence, int status) {
        if (replacement == null) {
            return new RenewalAttempt(RenewalResult.INVALID, FailureKind.PROTOCOL, status,
                    "Garmin's DI response contained incomplete or invalid tokens");
        }
        TokenWrite written = tokens.storeDi(replacement, persistence);
        if (written == TokenWrite.SAVED) {
            return new RenewalAttempt(RenewalResult.SUCCESS, FailureKind.NONE, status,
                    "Garmin DI tokens saved");
        }
        if (written == TokenWrite.SUPERSEDED) {
            return new RenewalAttempt(RenewalResult.SUPERSEDED, FailureKind.STORAGE, status,
                    "The Garmin connection changed");
        }
        return new RenewalAttempt(RenewalResult.RETRY, FailureKind.STORAGE, status,
                "Garmin tokens could not be saved");
    }

    private static boolean temporary(int code) { return code == 408 || code == 429 || code >= 500; }
    private static String sanitize(String value) {
        return value.trim().replaceAll("[\\n\\r]", "");
    }
    private static boolean hasText(String value) { return value != null && !value.isEmpty(); }
    private static String valueOr(String first, String second) {
        return hasText(first) ? first : second == null ? "" : second;
    }

    private static SignInReport responseFailure(Stage stage, GarminHttpClient.Response response,
                                                boolean credentialsRejected, boolean usedMfa) {
        FailureKind failure = classify(response, credentialsRejected);
        SignInResult result = temporary(response.code) || failure == FailureKind.NETWORK
                || failure == FailureKind.SERVER ? SignInResult.RETRY : SignInResult.INVALID;
        String detail = response.code == 429
                ? rateLimitDetail(response)
                : responseDetail(response, defaultResponseDetail(stage, response.code));
        return report(result, failure, stage, response.code,
                detail, usedMfa);
    }

    private static String rateLimitDetail(GarminHttpClient.Response response) {
        String retryAfter = response.firstHeader("Retry-After");
        if (!hasText(retryAfter)) {
            return "Garmin is temporarily rate-limiting login attempts. Wait several minutes "
                    + "before trying again; correct credentials will also be rejected meanwhile.";
        }
        String value = retryAfter.trim();
        if (value.matches("\\d+")) {
            return "Garmin is temporarily rate-limiting login attempts. Retry after "
                    + value + " seconds.";
        }
        return "Garmin is temporarily rate-limiting login attempts. Retry after "
                + sanitizeDetail(value) + ".";
    }

    private static FailureKind classify(GarminHttpClient.Response response,
                                        boolean credentialsRejected) {
        if (response.code == 429) return FailureKind.RATE_LIMITED;
        if (response.code == 408 || response.code >= 500) return FailureKind.SERVER;
        if (response.code == 403 && looksLikeBotChallenge(response.body)) {
            return FailureKind.PROTOCOL;
        }
        if (credentialsRejected && (response.code == 400 || response.code == 401
                || response.code == 403)) return FailureKind.INVALID_CREDENTIALS;
        return FailureKind.PROTOCOL;
    }

    private static String defaultResponseDetail(Stage stage, int code) {
        if (code == 429) return "Garmin rate-limited the authentication request";
        if (code == 408) return "Garmin timed out while processing the request";
        if (code >= 500) return "Garmin's authentication service returned a server error";
        if (code == 401) return "Garmin rejected the supplied authentication data";
        if (code == 403) return "Garmin refused the authentication request";
        return "Garmin returned an unexpected response during " + stage.name();
    }

    private static String responseDetail(GarminHttpClient.Response response, String fallback) {
        if (looksLikeBotChallenge(response.body)) {
            return "Garmin or its bot-protection service blocked the request";
        }
        try {
            JSONObject json = new JSONObject(response.body);
            String[] keys = {"error_description", "error", "message", "detail"};
            for (String key : keys) {
                String value = json.optString(key, "").trim();
                if (!value.isEmpty()) return sanitizeDetail(value);
            }
        } catch (Exception ignored) {
            // The response is commonly HTML rather than JSON.
        }
        String pageMessage = firstHtmlMessage(response.body);
        if (!pageMessage.isEmpty()) return pageMessage;
        Matcher title = Pattern.compile("(?is)<title[^>]*>(.*?)</title>").matcher(response.body);
        if (title.find()) {
            String value = title.group(1).replaceAll("<[^>]+>", " ")
                    .replaceAll("\\s+", " ").trim();
            String lower = value.toLowerCase(Locale.US);
            if (lower.contains("error") || lower.contains("denied")
                    || lower.contains("forbidden") || lower.contains("unavailable")) {
                return sanitizeDetail(value);
            }
        }
        return fallback;
    }

    private static boolean looksLikeBotChallenge(String body) {
        if (body == null) return false;
        String lower = body.toLowerCase(Locale.US);
        boolean challengeTitle = Pattern.compile(
                "(?is)<title[^>]*>\\s*just a moment(?:\\.{3})?\\s*</title>")
                .matcher(body).find();
        boolean hasLoginForm = Pattern.compile(
                "(?is)<input[^>]*\\sname=[\"'](?:username|password)[\"']")
                .matcher(body).find();
        boolean challengeAssets = lower.contains("cf-chl-")
                || lower.contains("/challenge-platform/")
                || lower.contains("cloudflare ray id");
        // Garmin's normal sign-in page loads Cloudflare challenge support pre-emptively. It is
        // only a challenge when the challenge page replaces the real username/password form.
        return challengeTitle || (challengeAssets && !hasLoginForm);
    }

    private static String safeExceptionDetail(Exception exception) {
        String type = exception.getClass().getSimpleName();
        String message = exception.getMessage();
        if (message == null || message.trim().isEmpty()) return type;
        return type + ": " + sanitizeDetail(message);
    }

    private static String sanitizeDetail(String value) {
        String sanitized = value.replaceAll(
                "(?i)(https?://[^\\s?]+)\\?[^\\s]+", "$1?<query-redacted>");
        sanitized = sanitized.replaceAll(
                "(?i)(password|ticket|token|secret|code|oauth_[a-z_]+)=([^&\\s]+)",
                "$1=<redacted>");
        sanitized = sanitized.replaceAll(
                "(?i)[a-z0-9.!#$%&'*+/=?^_`{|}~-]+@[a-z0-9.-]+\\.[a-z]{2,}",
                "<email-redacted>");
        return sanitized.length() > 240 ? sanitized.substring(0, 240) + "…" : sanitized;
    }

    private static void trace(Stage stage, GarminHttpClient.Response response) {
        log("stage=" + stage.name() + " http=" + response.code
                + " endpoint=" + safeEndpoint(response.url)
                + " responseBytes=" + response.body.length());
    }

    private static void traceMobile(Stage stage, GarminHttpClient.Response response) {
        trace(stage, response);
        try {
            String type = mobileResponseType(new JSONObject(response.body));
            if (!type.isEmpty()) log("stage=" + stage.name() + " responseType=" + type);
        } catch (Exception ignored) {
            // responseDetail reports non-JSON failures without logging response content.
        }
    }

    private static String mobileResponseType(JSONObject response) {
        JSONObject status = response.optJSONObject("responseStatus");
        return status == null ? "" : status.optString("type", "")
                .replaceAll("[^A-Za-z0-9_-]", "");
    }

    private static String firstHtmlMessage(String body) {
        Matcher matcher = messageElementMatcher(body);
        while (matcher.find()) {
            String value = cleanHtmlText(matcher.group(1));
            if (!value.isEmpty()) return value;
        }
        return "";
    }

    private static Matcher messageElementMatcher(String body) {
        Pattern element = Pattern.compile(
                "(?is)<(?:div|span|p|li)[^>]*(?:id|class)=[\"'][^\"']*"
                        + "(?:error|alert|message|validation|notification)[^\"']*[\"'][^>]*>"
                        + "(.*?)</(?:div|span|p|li)>");
        return element.matcher(body == null ? "" : body);
    }

    private static String cleanHtmlText(String value) {
        if (value == null) return "";
        return sanitizeDetail(value.replaceAll("<[^>]+>", " ")
                .replaceAll("\\s+", " ").trim());
    }

    private static String safeEndpoint(String value) {
        if (value == null || value.isEmpty()) return "unknown";
        try {
            URI uri = URI.create(value);
            return uri.getHost() + (uri.getPath() == null ? "" : uri.getPath());
        } catch (Exception ignored) {
            return "unparseable";
        }
    }

    private static SignInReport report(SignInResult result, FailureKind failure, Stage stage,
                                       int httpStatus, String detail, boolean usedMfa) {
        SignInReport report = new SignInReport(result, failure, stage, httpStatus,
                sanitizeDetail(detail), usedMfa);
        log("result=" + result.name() + " failure=" + failure.name()
                + " stage=" + stage.name() + " http=" + httpStatus
                + " mfa=" + usedMfa + " detail=" + report.detail);
        return report;
    }

    private static void log(String message) {
        try {
            Log.i(TAG, message);
        } catch (RuntimeException ignored) {
            // android.util.Log is unavailable in local JVM unit tests.
        }
    }

    private static Map<String, String> mobileParameters() {
        Map<String, String> values = new HashMap<>();
        values.put("clientId", MOBILE_CLIENT_ID);
        values.put("locale", "en-US");
        values.put("service", MOBILE_SERVICE_URL);
        return values;
    }

    private static Map<String, String> mobileHeaders() {
        Map<String, String> headers = new HashMap<>();
        headers.put("User-Agent", MOBILE_USER_AGENT);
        headers.put("Accept", "application/json, text/plain, */*");
        headers.put("Content-Type", "application/json");
        headers.put("Origin", "https://sso.garmin.com");
        return headers;
    }

}
