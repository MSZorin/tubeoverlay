package dev.tubeoverlay.oauth;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OAuthTokenSetTest {
    @Test
    void accessTokenFreshnessUsesOneMinuteSafetyMargin() {
        long now = 1_700_000_000_000L;
        OAuthTokenSet tokens = new OAuthTokenSet("access", "refresh", "Bearer", "scope", now + 61_000L);
        assertTrue(tokens.isAccessTokenFresh(now));

        OAuthTokenSet borderline = new OAuthTokenSet("access", "refresh", "Bearer", "scope", now + 60_000L);
        assertFalse(borderline.isAccessTokenFresh(now));

        OAuthTokenSet expired = new OAuthTokenSet("access", "refresh", "Bearer", "scope", now - 1_000L);
        assertFalse(expired.isAccessTokenFresh(now));

        OAuthTokenSet blank = new OAuthTokenSet("  ", "refresh", "Bearer", "scope", now + 3_600_000L);
        assertFalse(blank.hasAccessToken());
        assertFalse(blank.isAccessTokenFresh(now));
    }

    @Test
    void withRefreshTokenFromKeepsExistingRefreshTokenWhenResponseOmitsIt() {
        long now = 1_700_000_000_000L;
        OAuthTokenSet previous = new OAuthTokenSet("old-access", "stored-refresh", "Bearer", "scope", now);
        OAuthTokenSet refreshed = new OAuthTokenSet("new-access", "", "Bearer", "scope", now + 3_600_000L);

        OAuthTokenSet merged = refreshed.withRefreshTokenFrom(previous);
        assertEquals("new-access", merged.accessToken);
        assertEquals("stored-refresh", merged.refreshToken);
        assertEquals(now + 3_600_000L, merged.expiresAtEpochMs);
        assertTrue(merged.hasRefreshToken());
    }

    @Test
    void withRefreshTokenFromPrefersNewRefreshTokenAndHandlesNullPrevious() {
        OAuthTokenSet rotated = new OAuthTokenSet("new-access", "rotated-refresh", "Bearer", "scope", 42L);
        OAuthTokenSet previous = new OAuthTokenSet("old-access", "old-refresh", "Bearer", "scope", 1L);
        assertEquals("rotated-refresh", rotated.withRefreshTokenFrom(previous).refreshToken);
        assertEquals("rotated-refresh", rotated.withRefreshTokenFrom(null).refreshToken);
    }

    @Test
    void constructorNormalizesNullsAndBlankTokenType() {
        OAuthTokenSet tokens = new OAuthTokenSet(null, null, "  ", null, 7L);
        assertEquals("", tokens.accessToken);
        assertEquals("", tokens.refreshToken);
        assertEquals("Bearer", tokens.tokenType);
        assertEquals("", tokens.scope);
        assertFalse(tokens.hasAccessToken());
        assertFalse(tokens.hasRefreshToken());
    }
}
