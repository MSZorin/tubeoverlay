package dev.tubeoverlay.youtube;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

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
}
