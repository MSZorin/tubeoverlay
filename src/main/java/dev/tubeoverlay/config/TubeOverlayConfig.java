package dev.tubeoverlay.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.tubeoverlay.TubeOverlayClient;
import dev.tubeoverlay.overlay.OverlayLayout;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Local settings for TubeOverlay. Stored in config/tubeoverlay.json.
 */
public final class TubeOverlayConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "tubeoverlay.json";
    public static final String[] COOKIES_BROWSERS = {"chrome", "firefox", "edge", "brave"};

    /**
     * Simple search credential. Works for public YouTube data and needs no sign-in.
     */
    public String youtubeApiKey = "";

    public String googleClientId = "";
    public String googleClientSecret = "";

    public double overlayX = 0.5;
    public double overlayY = 0.0;
    public double overlayWidth = 0.5;
    public double overlayHeight = 0.5;

    public boolean showOnHud = true;
    public boolean showOnPauseScreen = true;
    public boolean audioOnly = false;

    public boolean experimentalDirectOverlay = false;
    /**
     * Search with yt-dlp instead of the YouTube Data API. Needs no Google account.
     */
    public boolean ytDlpSearch = false;
    public String ytDlpPath = "yt-dlp";
    public String ffmpegPath = "ffmpeg";
    public String ytDlpCookiesBrowser = "";
    /**
     * Path to a cookies.txt file exported in Netscape format. Used only when no browser is set.
     */
    public String ytDlpCookiesFile = "";
    public int directMaxHeight = 480;

    public static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    public static TubeOverlayConfig load() {
        Path path = configPath();
        TubeOverlayConfig config = new TubeOverlayConfig();
        if (Files.isRegularFile(path)) {
            try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                TubeOverlayConfig loaded = GSON.fromJson(reader, TubeOverlayConfig.class);
                if (loaded != null) {
                    config = loaded;
                }
            } catch (Exception e) {
                TubeOverlayClient.LOGGER.warn("Could not read {}. Using defaults.", path, e);
            }
        }
        boolean existed = Files.isRegularFile(path);
        String originalCookiesFile = config.ytDlpCookiesFile;
        config.sanitize();
        boolean clearedSecretCookieFile = originalCookiesFile != null && !originalCookiesFile.isBlank()
                && config.ytDlpCookiesFile.isEmpty();
        if (!existed || clearedSecretCookieFile) {
            // Persist the cleaned config so pasted cookie file contents do not stay on disk.
            config.save();
        }
        return config;
    }

    public void sanitize() {
        youtubeApiKey = youtubeApiKey == null ? "" : youtubeApiKey.trim();
        googleClientId = googleClientId == null ? "" : googleClientId.trim();
        googleClientSecret = googleClientSecret == null ? "" : googleClientSecret.trim();
        ytDlpCookiesBrowser = sanitizeCookiesBrowser(ytDlpCookiesBrowser);
        ytDlpCookiesFile = sanitizeCookiesFile(ytDlpCookiesFile);
        OverlayLayout layout = new OverlayLayout(overlayX, overlayY, overlayWidth, overlayHeight).normalized();
        overlayX = layout.x();
        overlayY = layout.y();
        overlayWidth = layout.w();
        overlayHeight = layout.h();
        ytDlpPath = sanitizeExecutable(ytDlpPath, "yt-dlp");
        ffmpegPath = sanitizeExecutable(ffmpegPath, "ffmpeg");
        directMaxHeight = Math.max(240, Math.min(1080, directMaxHeight));
    }

    private static String sanitizeCookiesBrowser(String value) {
        if (value == null) {
            return "";
        }
        String cleaned = value.trim().toLowerCase(java.util.Locale.ROOT);
        for (String allowed : COOKIES_BROWSERS) {
            if (allowed.equals(cleaned)) {
                return cleaned;
            }
        }
        return "";
    }

    /**
     * The cookies file field must hold a path to a Netscape cookies.txt file, not the file
     * contents. Pasted contents contain line breaks or tabs and would otherwise be passed to
     * yt-dlp as a nonexistent path and stay on disk as plain text secrets. The rejected value
     * is never logged.
     */
    static String sanitizeCookiesFile(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        if (looksLikeCookieFileContents(trimmed)) {
            TubeOverlayClient.LOGGER.warn(
                    "The ytDlpCookiesFile setting is not a file path (it looks like cookie file contents). "
                            + "The invalid value was cleared. Export cookies to a cookies.txt file and enter its path instead.");
            return "";
        }
        return trimmed;
    }

    /**
     * True when a non-blank value has the shape of exported cookie file contents rather than a
     * path. Used to validate both loaded settings and the settings screen before saving.
     */
    public static boolean looksLikeCookieFileContents(String value) {
        if (value == null) {
            return false;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return false;
        }
        boolean hasControl = trimmed.indexOf('\n') >= 0 || trimmed.indexOf('\r') >= 0 || trimmed.indexOf('\t') >= 0;
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        return hasControl || trimmed.length() > 512
                || lower.startsWith("# netscape") || lower.contains("http cookie file");
    }

    private static String sanitizeExecutable(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String trimmed = value.trim();
        // A path pasted from Explorer's Copy as path is wrapped in double quotes.
        if (trimmed.length() >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
            trimmed = trimmed.substring(1, trimmed.length() - 1).trim();
        }
        return trimmed.isEmpty() ? fallback : trimmed;
    }

    public OverlayLayout layout() {
        return new OverlayLayout(overlayX, overlayY, overlayWidth, overlayHeight).normalized();
    }

    public void setLayout(OverlayLayout layout) {
        OverlayLayout normalized = layout.normalized();
        overlayX = normalized.x();
        overlayY = normalized.y();
        overlayWidth = normalized.w();
        overlayHeight = normalized.h();
    }

    public void resetLayout() {
        overlayX = 0.5;
        overlayY = 0.0;
        overlayWidth = 0.5;
        overlayHeight = 0.5;
    }

    /**
     * An API key alone is enough to search public videos. OAuth is optional.
     */
    public boolean hasApiKey() {
        return !youtubeApiKey.isBlank();
    }

    /**
     * Google no longer issues a client secret for new Desktop app clients, so only the
     * client ID is required. The secret is sent only when one is saved.
     */
    public boolean hasOAuthCredentials() {
        return !googleClientId.isBlank();
    }

    public void save() {
        Path path = configPath();
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        try {
            Files.createDirectories(path.getParent());
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                GSON.toJson(this, writer);
            }
            try {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailure) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            TubeOverlayClient.LOGGER.warn("Could not save {}", path, e);
        }
    }
}
