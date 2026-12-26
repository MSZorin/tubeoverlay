package dev.tubeoverlay.youtube;

import dev.tubeoverlay.TubeOverlayClient;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Chooses the search backend. The YouTube Data API is the default. When yt-dlp search is
 * enabled in Settings, the search runs through the external yt-dlp program and needs no account.
 * If an API search fails on its first page, for example because the key was revoked or the daily
 * quota is used up, the search is retried with yt-dlp instead of failing outright.
 */
public final class SearchService {
    private static final int YTDLP_RESULTS = 20;

    /**
     * API search call. Package-private so tests can supply a fake backend without an HTTP client.
     */
    @FunctionalInterface
    interface ApiSearch {
        CompletableFuture<YouTubeClient.SearchPage> search(String query, String pageToken);
    }

    /**
     * yt-dlp search call. Package-private so tests can record and fake the external tool.
     */
    @FunctionalInterface
    interface YtDlpRunner {
        YouTubeClient.SearchPage search(
                String ytDlpPath, String query, int limit, String cookiesBrowser, String cookiesFile);
    }

    private final ApiSearch apiSearch;
    private final YtDlpRunner ytDlpRunner;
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
        this(
                youtube == null
                        ? (query, pageToken) -> CompletableFuture.failedFuture(
                                new YouTubeClient.YouTubeException("Search is not configured."))
                        : youtube::search,
                YtDlpSearch::search,
                ytDlpMode,
                ytDlpPath,
                cookiesBrowser,
                cookiesFile,
                executor);
    }

    SearchService(
            ApiSearch apiSearch,
            YtDlpRunner ytDlpRunner,
            BooleanSupplier ytDlpMode,
            Supplier<String> ytDlpPath,
            Supplier<String> cookiesBrowser,
            Supplier<String> cookiesFile,
            Executor executor
    ) {
        this.apiSearch = apiSearch;
        this.ytDlpRunner = ytDlpRunner;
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
        if (usesYtDlp()) {
            return searchWithYtDlp(query, pageToken);
        }
        CompletableFuture<YouTubeClient.SearchPage> api = apiSearch.search(query, pageToken);
        if (pageToken != null && !pageToken.isBlank()) {
            // yt-dlp cannot continue an API page token, so only first pages can fall back.
            return api;
        }
        return api.exceptionallyCompose(error -> {
            Throwable cause = unwrap(error);
            if (!(cause instanceof YouTubeClient.YouTubeException)) {
                return CompletableFuture.failedFuture(error);
            }
            String apiMessage = message(cause);
            if (apiMessage.contains("Enter a search query")) {
                return CompletableFuture.failedFuture(error);
            }
            // An API key can be revoked or hit its daily quota. yt-dlp search needs no key and
            // no quota, so a failed first page is retried there instead of leaving the user stuck.
            TubeOverlayClient.LOGGER.warn("YouTube API search failed ({}). Falling back to yt-dlp search.", apiMessage);
            return searchWithYtDlp(query, "").handle((page, fallbackError) -> {
                if (fallbackError == null) {
                    return page;
                }
                Throwable fallbackCause = unwrap(fallbackError);
                String fallbackMessage = message(fallbackCause);
                throw new YouTubeClient.YouTubeException(
                        "YouTube API search failed: " + apiMessage
                                + " The yt-dlp fallback also failed: " + fallbackMessage,
                        fallbackCause);
            });
        });
    }

    private CompletableFuture<YouTubeClient.SearchPage> searchWithYtDlp(String query, String pageToken) {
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
                () -> ytDlpRunner.search(tool, cleaned, YTDLP_RESULTS, browser, file), executor);
    }

    private static Throwable unwrap(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private static String message(Throwable error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.isBlank() ? "unknown error" : message;
    }
}
