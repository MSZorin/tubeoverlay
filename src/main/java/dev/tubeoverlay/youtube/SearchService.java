package dev.tubeoverlay.youtube;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Chooses the search backend. The YouTube Data API is the default. When yt-dlp search is
 * enabled in Settings, the search runs through the external yt-dlp program and needs no account.
 */
public final class SearchService {
    private static final int YTDLP_RESULTS = 20;

    private final YouTubeClient youtube;
    private final BooleanSupplier ytDlpMode;
    private final Supplier<String> ytDlpPath;
    private final Supplier<String> cookiesBrowser;
    private final Supplier<String> cookiesFile;
    private final Executor executor;

    public SearchService(
            YouTubeClient youtube,
            BooleanSupplier ytDlpMode,
            Supplier<String> ytDlpPath,
            Supplier<String> cookiesBrowser,
            Supplier<String> cookiesFile,
            Executor executor
    ) {
        this.youtube = youtube;
        this.ytDlpMode = ytDlpMode;
        this.ytDlpPath = ytDlpPath;
        this.cookiesBrowser = cookiesBrowser;
        this.cookiesFile = cookiesFile;
        this.executor = executor;
    }

    public boolean usesYtDlp() {
        return ytDlpMode.getAsBoolean();
    }

    public CompletableFuture<YouTubeClient.SearchPage> search(String query) {
        return search(query, "");
    }

    public CompletableFuture<YouTubeClient.SearchPage> search(String query, String pageToken) {
        if (!usesYtDlp()) {
            return youtube.search(query, pageToken);
        }
        String cleaned = query == null ? "" : query.trim();
        if (cleaned.isEmpty()) {
            return CompletableFuture.failedFuture(
                    new YouTubeClient.YouTubeException("Enter a search query first."));
        }
        if (pageToken != null && !pageToken.isBlank()) {
            // yt-dlp search returns one fixed page of results and no next page token, so a
            // page request should explain that instead of silently returning an empty page.
            return CompletableFuture.failedFuture(new YouTubeClient.YouTubeException(
                    "yt-dlp search returns a single page of results. Start a new search to see other results."));
        }
        String tool = ytDlpPath.get();
        String browser = cookiesBrowser.get();
        String file = cookiesFile.get();
        return CompletableFuture.supplyAsync(
                () -> YtDlpSearch.search(tool, cleaned, YTDLP_RESULTS, browser, file), executor);
    }
}
