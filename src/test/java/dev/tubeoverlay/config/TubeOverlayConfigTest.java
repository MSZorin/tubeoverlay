package dev.tubeoverlay.config;

import dev.tubeoverlay.overlay.OverlayLayout;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TubeOverlayConfigTest {
    private static final double EPSILON = 1.0e-9;

    @Test
    void defaultsMatchTheRequestedBehaviour() {
        TubeOverlayConfig config = new TubeOverlayConfig();

        assertFalse(config.experimentalDirectOverlay, "direct in-game playback must be off by default");
        assertFalse(config.ytDlpSearch, "yt-dlp search must be off by default");
        assertTrue(config.showOnHud);
        assertTrue(config.showOnPauseScreen);
        assertFalse(config.audioOnly);
        assertFalse(config.hasOAuthCredentials());
        assertEquals("yt-dlp", config.ytDlpPath);
        assertEquals("ffmpeg", config.ffmpegPath);
        assertEquals(480, config.directMaxHeight);

        OverlayLayout layout = config.layout();
        assertEquals(0.5, layout.x(), EPSILON);
        assertEquals(0.0, layout.y(), EPSILON);
        assertEquals(0.5, layout.w(), EPSILON);
        assertEquals(0.5, layout.h(), EPSILON);
    }

    @Test
    void sanitizeClampsLayoutPathsAndSettings() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        config.googleClientId = "  client-id  ";
        config.googleClientSecret = "  secret  ";
        config.overlayX = 5.0;
        config.overlayY = -2.0;
        config.overlayWidth = 7.0;
        config.overlayHeight = 0.001;
        config.ytDlpPath = "   ";
        config.ffmpegPath = null;
        config.directMaxHeight = 5000;

        config.sanitize();

        assertEquals("client-id", config.googleClientId);
        assertEquals("secret", config.googleClientSecret);
        assertTrue(config.hasOAuthCredentials());
        OverlayLayout layout = config.layout();
        assertEquals(0.0, layout.x(), EPSILON);
        assertEquals(0.0, layout.y(), EPSILON);
        assertEquals(1.0, layout.w(), EPSILON);
        assertEquals(OverlayLayout.MIN_FRACTION, layout.h(), EPSILON);
        assertEquals("yt-dlp", config.ytDlpPath);
        assertEquals("ffmpeg", config.ffmpegPath);
        assertEquals(1080, config.directMaxHeight);
    }

    @Test
    void clientIdAloneIsEnoughForSignIn() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        config.googleClientId = "only-id";
        config.googleClientSecret = "   ";
        config.directMaxHeight = 10;

        config.sanitize();

        // Google no longer gives a secret to new Desktop app clients, so the secret is optional.
        assertTrue(config.hasOAuthCredentials());
        assertEquals("", config.googleClientSecret);
        assertEquals(240, config.directMaxHeight);

        config.googleClientId = "  ";
        config.sanitize();
        assertFalse(config.hasOAuthCredentials());
    }

    @Test
    void apiKeyIsTrimmedAndDetected() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        assertFalse(config.hasApiKey());

        config.youtubeApiKey = "  AIzaSyExample  ";
        config.sanitize();

        assertEquals("AIzaSyExample", config.youtubeApiKey);
        assertTrue(config.hasApiKey());

        config.youtubeApiKey = null;
        config.sanitize();
        assertEquals("", config.youtubeApiKey);
        assertFalse(config.hasApiKey());
    }

    @Test
    void cookiesBrowserIsSanitized() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        assertEquals("", config.ytDlpCookiesBrowser);

        config.ytDlpCookiesBrowser = "  Firefox ";
        config.sanitize();
        assertEquals("firefox", config.ytDlpCookiesBrowser);

        config.ytDlpCookiesBrowser = "netscape";
        config.sanitize();
        assertEquals("", config.ytDlpCookiesBrowser);
    }

    @Test
    void cookiesFileIsTrimmedAndDefaultsToEmpty() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        assertEquals("", config.ytDlpCookiesFile);

        config.ytDlpCookiesFile = "  C:/cookies/cookies.txt  ";
        config.sanitize();
        assertEquals("C:/cookies/cookies.txt", config.ytDlpCookiesFile);

        config.ytDlpCookiesFile = null;
        config.sanitize();
        assertEquals("", config.ytDlpCookiesFile);
    }

    @Test
    void looksLikeCookieFileContentsDistinguishesPathsFromPastedCookies() {
        assertFalse(TubeOverlayConfig.looksLikeCookieFileContents(null));
        assertFalse(TubeOverlayConfig.looksLikeCookieFileContents("   "));
        assertFalse(TubeOverlayConfig.looksLikeCookieFileContents("C:/cookies/cookies.txt"));
        assertFalse(TubeOverlayConfig.looksLikeCookieFileContents("C:\\Users\\me\\cookies.txt"));
        assertTrue(TubeOverlayConfig.looksLikeCookieFileContents(
                "# Netscape HTTP Cookie File\n.youtube.com\tTRUE\t/\tTRUE\t0\tSID\tabc"));
        assertTrue(TubeOverlayConfig.looksLikeCookieFileContents(".youtube.com\tTRUE\t/\tTRUE\t0\tSID\tabc"));
        assertTrue(TubeOverlayConfig.looksLikeCookieFileContents("# HTTP Cookie File"));
        assertTrue(TubeOverlayConfig.looksLikeCookieFileContents("line one\nline two"));
        assertTrue(TubeOverlayConfig.looksLikeCookieFileContents("x".repeat(513)));
    }

    @Test
    void sanitizeClearsPastedCookieContentsButKeepsAPath() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        config.ytDlpCookiesFile = ".youtube.com\tTRUE\t/\tTRUE\t0\tSID\tsecret";
        config.sanitize();
        assertEquals("", config.ytDlpCookiesFile);

        config.ytDlpCookiesFile = "  C:/cookies/cookies.txt  ";
        config.sanitize();
        assertEquals("C:/cookies/cookies.txt", config.ytDlpCookiesFile);
    }

    @Test
    void sanitizeStripsQuotesAroundExecutablePaths() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        config.ytDlpPath = "\"C:\\Tools\\yt-dlp.exe\"";
        config.ffmpegPath = "\"C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe\"";
        config.sanitize();
        assertEquals("C:\\Tools\\yt-dlp.exe", config.ytDlpPath);
        assertEquals("C:\\Program Files\\ffmpeg\\bin\\ffmpeg.exe", config.ffmpegPath);
    }

    @Test
    void setLayoutAndResetLayoutUpdateNormalizedValues() {
        TubeOverlayConfig config = new TubeOverlayConfig();
        config.setLayout(new OverlayLayout(0.25, 0.25, 0.5, 0.25));
        assertEquals(0.25, config.overlayX, EPSILON);
        assertEquals(0.25, config.overlayY, EPSILON);
        assertEquals(0.5, config.overlayWidth, EPSILON);
        assertEquals(0.25, config.overlayHeight, EPSILON);

        config.setLayout(new OverlayLayout(0.9, 0.9, 0.5, 0.5));
        assertEquals(0.5, config.overlayX, EPSILON);
        assertEquals(0.5, config.overlayY, EPSILON);

        config.resetLayout();
        assertEquals(0.5, config.overlayX, EPSILON);
        assertEquals(0.0, config.overlayY, EPSILON);
        assertEquals(0.5, config.overlayWidth, EPSILON);
        assertEquals(0.5, config.overlayHeight, EPSILON);
    }
}
