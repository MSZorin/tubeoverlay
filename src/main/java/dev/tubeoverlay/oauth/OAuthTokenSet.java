package dev.tubeoverlay.oauth;

/**
 * Persisted OAuth token data. Field names are kept simple for Gson.
 */
public final class OAuthTokenSet {
    public String accessToken = "";
    public String refreshToken = "";
    public String tokenType = "Bearer";
    public String scope = "";
    public long expiresAtEpochMs = 0L;

    public OAuthTokenSet() {
    }

    public OAuthTokenSet(String accessToken, String refreshToken, String tokenType, String scope, long expiresAtEpochMs) {
        this.accessToken = accessToken == null ? "" : accessToken;
        this.refreshToken = refreshToken == null ? "" : refreshToken;
        this.tokenType = tokenType == null || tokenType.isBlank() ? "Bearer" : tokenType;
        this.scope = scope == null ? "" : scope;
        this.expiresAtEpochMs = expiresAtEpochMs;
    }

    public boolean hasAccessToken() {
        return accessToken != null && !accessToken.isBlank();
    }

    public boolean hasRefreshToken() {
        return refreshToken != null && !refreshToken.isBlank();
    }

    public boolean isAccessTokenFresh(long nowMs) {
        return hasAccessToken() && expiresAtEpochMs - 60_000L > nowMs;
    }

    public OAuthTokenSet withRefreshTokenFrom(OAuthTokenSet previous) {
        String refresh = hasRefreshToken() || previous == null ? refreshToken : previous.refreshToken;
        return new OAuthTokenSet(accessToken, refresh, tokenType, scope, expiresAtEpochMs);
    }
}
