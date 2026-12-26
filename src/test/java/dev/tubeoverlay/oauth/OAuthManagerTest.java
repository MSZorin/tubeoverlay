package dev.tubeoverlay.oauth;

import dev.tubeoverlay.config.TubeOverlayConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OAuthManagerTest {
    @Test
    void clientIdAloneIsAConfiguredClient(@TempDir Path dir) {
        TubeOverlayConfig config = new TubeOverlayConfig();
        config.googleClientId = "my-client-id.apps.googleusercontent.com";
        config.googleClientSecret = "";
        config.sanitize();

        OAuthManager manager = new OAuthManager(config, dir.resolve("tubeoverlay-tokens.json"), Runnable::run, uri -> {
        });
        try {
            assertTrue(manager.hasCredentials());
            assertEquals(OAuthManager.State.SIGNED_OUT, manager.status().state());
        } finally {
            manager.close();
        }
    }

    @Test
    void missingClientIdIsNotConfigured(@TempDir Path dir) {
        TubeOverlayConfig config = new TubeOverlayConfig();
        config.sanitize();

        OAuthManager manager = new OAuthManager(config, dir.resolve("tubeoverlay-tokens.json"), Runnable::run, uri -> {
        });
        try {
            assertFalse(manager.hasCredentials());
            assertEquals(OAuthManager.State.NOT_CONFIGURED, manager.status().state());
        } finally {
            manager.close();
        }
    }

    @Test
    void tokenFieldsOmitABlankClientSecret() {
        Map<String, String> withSecret = OAuthManager.tokenFields("id", "secret");
        assertEquals("id", withSecret.get("client_id"));
        assertEquals("secret", withSecret.get("client_secret"));

        Map<String, String> withoutSecret = OAuthManager.tokenFields("id", "   ");
        assertEquals("id", withoutSecret.get("client_id"));
        assertFalse(withoutSecret.containsKey("client_secret"));

        Map<String, String> nullSecret = OAuthManager.tokenFields("id", null);
        assertFalse(nullSecret.containsKey("client_secret"));
    }
}
