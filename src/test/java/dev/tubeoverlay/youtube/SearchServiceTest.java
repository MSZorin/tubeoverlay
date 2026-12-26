package dev.tubeoverlay.youtube;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SearchServiceTest {
    private static SearchService ytDlpService(String path, String browser, String file, AtomicInteger calls) {
        return new SearchService(
                null,
                () -> true,
                () -> path,
                () -> browser,
                () -> file,
                runnable -> {
                    calls.incrementAndGet();
                    runnable.run();
                });
    }

    private static SearchService apiService(
            SearchService.ApiSearch api,
            SearchService.YtDlpRunner ytDlp,
            String browser,
            String file) {
        return new SearchService(
                api,
                ytDlp,
                () -> false,
                () -> "C:/tools/yt-dlp.exe",
                () -> browser,
                () -> file,
                Runnable::run);
    }

    private static YouTubeClient.SearchPage page(String videoId) {
        return new YouTubeClient.SearchPage("q", List.of(new YouTubeClient.SearchResult(
                videoId, "Title", "Channel", "", "", "", 12L, 34L)), "");
    }

    private static Throwable root(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    @Test
    void ytDlpModeRejectsAPageTokenWithAnExplanation() {
        AtomicInteger calls = new AtomicInteger();
        SearchService service = ytDlpService("yt-dlp", "", "", calls);

        CompletableFuture<YouTubeClient.SearchPage> future = service.search("lofi", "CAoQAA");

        CompletionException error = assertThrows(CompletionException.class, future::join);
        assertTrue(error.getCause() instanceof YouTubeClient.YouTubeException);
        assertTrue(error.getCause().getMessage().contains("single page"));
        assertEquals(0, calls.get());
    }

    @Test
    void ytDlpModeRejectsABlankQueryBeforeRunningTheTool() {
        AtomicInteger calls = new AtomicInteger();
        SearchService service = ytDlpService("yt-dlp", "", "", calls);

        CompletionException error = assertThrows(CompletionException.class,
                () -> service.search("   ").join());

        assertEquals("Enter a search query first.", error.getCause().getMessage());
        assertEquals(0, calls.get());
    }

    @Test
    void apiSuccessDoesNotRunYtDlp() {
        AtomicInteger ytDlpCalls = new AtomicInteger();
        SearchService service = apiService(
                (query, token) -> CompletableFuture.completedFuture(page("apiresult123")),
                (tool, query, limit, browser, file) -> {
                    ytDlpCalls.incrementAndGet();
                    return page("ytdlpresult1");
                },
                "chrome",
                "C:/cookies.txt");

        YouTubeClient.SearchPage result = service.search("aria math").join();

        assertEquals("apiresult123", result.results().get(0).videoId());
        assertEquals(0, ytDlpCalls.get());
    }

    @Test
    void apiFailureFallsBackToYtDlpWithTheConfiguredSettings() {
        AtomicInteger apiCalls = new AtomicInteger();
        AtomicInteger ytDlpCalls = new AtomicInteger();
        AtomicReference<String> seenTool = new AtomicReference<>();
        AtomicReference<String> seenQuery = new AtomicReference<>();
        AtomicReference<String> seenBrowser = new AtomicReference<>();
        AtomicReference<String> seenFile = new AtomicReference<>();
        AtomicInteger seenLimit = new AtomicInteger();
        SearchService service = apiService(
                (query, token) -> {
                    apiCalls.incrementAndGet();
                    return CompletableFuture.failedFuture(
                            new YouTubeClient.YouTubeException("YouTube API key is not valid."));
                },
                (tool, query, limit, browser, file) -> {
                    ytDlpCalls.incrementAndGet();
                    seenTool.set(tool);
                    seenQuery.set(query);
                    seenLimit.set(limit);
                    seenBrowser.set(browser);
                    seenFile.set(file);
                    return page("ytdlpresult1");
                },
                "chrome",
                "C:/cookies.txt");

        YouTubeClient.SearchPage result = service.search("  aria math  ").join();

        assertEquals("ytdlpresult1", result.results().get(0).videoId());
        assertEquals(1, apiCalls.get());
        assertEquals(1, ytDlpCalls.get());
        assertEquals("C:/tools/yt-dlp.exe", seenTool.get());
        assertEquals("aria math", seenQuery.get());
        assertEquals(20, seenLimit.get());
        assertEquals("chrome", seenBrowser.get());
        assertEquals("C:/cookies.txt", seenFile.get());
    }

    @Test
    void blankQueryErrorFromTheApiDoesNotRunYtDlp() {
        AtomicInteger ytDlpCalls = new AtomicInteger();
        SearchService service = apiService(
                (query, token) -> CompletableFuture.failedFuture(
                        new YouTubeClient.YouTubeException("Enter a search query first.")),
                (tool, query, limit, browser, file) -> {
                    ytDlpCalls.incrementAndGet();
                    return page("ytdlpresult1");
                },
                "",
                "");

        CompletionException error = assertThrows(CompletionException.class, () -> service.search("   ").join());

        assertEquals("Enter a search query first.", root(error).getMessage());
        assertEquals(0, ytDlpCalls.get());
    }

    @Test
    void pageTokenFailuresAreNotRetriedWithYtDlp() {
        AtomicInteger ytDlpCalls = new AtomicInteger();
        SearchService service = apiService(
                (query, token) -> CompletableFuture.failedFuture(
                        new YouTubeClient.YouTubeException("YouTube API key is not valid.")),
                (tool, query, limit, browser, file) -> {
                    ytDlpCalls.incrementAndGet();
                    return page("ytdlpresult1");
                },
                "",
                "");

        CompletionException error = assertThrows(CompletionException.class,
                () -> service.search("lofi", "CAoQAA").join());

        assertEquals("YouTube API key is not valid.", root(error).getMessage());
        assertEquals(0, ytDlpCalls.get());
    }

    @Test
    void failedFallbackReportsBothErrors() {
        SearchService service = apiService(
                (query, token) -> CompletableFuture.failedFuture(
                        new YouTubeClient.YouTubeException("YouTube API key is not valid.")),
                (tool, query, limit, browser, file) -> {
                    throw new YtDlpSearch.YtDlpSearchException("yt-dlp was not found at 'yt-dlp'.");
                },
                "",
                "");

        CompletionException error = assertThrows(CompletionException.class, () -> service.search("lofi").join());
        Throwable cause = root(error);

        assertTrue(cause instanceof YouTubeClient.YouTubeException);
        assertTrue(cause.getMessage().contains("YouTube API key is not valid."));
        assertTrue(cause.getMessage().contains("yt-dlp was not found at 'yt-dlp'."));
    }
}
