package dev.tubeoverlay.youtube;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YtDlpSearchTest {
    @Test
    void buildCommandUsesSearchPrefixAndLimit() {
        List<String> command = YtDlpSearch.buildCommand(" /usr/bin/yt-dlp ", "aria math", 20, "");

        assertEquals("/usr/bin/yt-dlp", command.get(0));
        assertTrue(command.contains("ytsearch20:aria math"));
        assertTrue(command.contains("--flat-playlist"));
        assertTrue(command.contains("--dump-json"));
        assertTrue(command.contains("--no-warnings"));
        assertFalse(command.contains("--cookies-from-browser"));
        assertEquals("ytsearch20:aria math", command.get(command.size() - 1));
    }

    @Test
    void buildCommandAddsCookiesBrowserAndClampsLimit() {
        List<String> command = YtDlpSearch.buildCommand("yt-dlp", "lofi", 500, "Firefox");

        assertTrue(command.contains("ytsearch50:lofi"));
        int index = command.indexOf("--cookies-from-browser");
        assertTrue(index > 0);
        assertEquals("firefox", command.get(index + 1));
    }

    @Test
    void buildCommandUsesACookiesFileWhenNoBrowserIsSet() {
        List<String> command = YtDlpSearch.buildCommand("yt-dlp", "lofi", 20, "", "D:/cookies.txt");
        int index = command.indexOf("--cookies");
        assertTrue(index > 0);
        assertEquals("D:/cookies.txt", command.get(index + 1));
        assertFalse(command.contains("--cookies-from-browser"));
        assertEquals("ytsearch20:lofi", command.get(command.size() - 1));
    }

    @Test
    void buildCommandRejectsABlankQuery() {
        assertThrows(IllegalArgumentException.class, () -> YtDlpSearch.buildCommand("yt-dlp", "   ", 20, ""));
        assertThrows(IllegalArgumentException.class, () -> YtDlpSearch.buildCommand("yt-dlp", null, 20, ""));
    }

    @Test
    void parseJsonLinesMapsVideoResults() {
        String output = """
                {"_type": "url", "ie_key": "Youtube", "id": "atgjKEgSqSU", "title": "C418 - Aria Math", "description": "Minecraft Volume Beta", "duration": 310, "channel": "NycrypticProject", "view_count": 24719275, "thumbnails": [{"url": "https://i.ytimg.com/vi/atgjKEgSqSU/hq720.jpg"}]}
                {"_type": "url", "ie_key": "Youtube", "id": "6YFJk326vHY", "title": "C418: Aria Math", "description": null, "duration": 116, "channel": "MYST3RY", "view_count": 5275811}
                {"_type": "url", "ie_key": "Youtube", "id": "x2Jw7WeVbV8", "title": "", "channel": "", "duration": 0}
                {"_type": "url", "ie_key": "Youtube", "id": "bad", "title": "Too short"}
                {"_type": "url", "ie_key": "Youtube", "id": "PLabcdefghijklmnopqrstuvwxyz123456", "title": "A playlist"}
                """;

        YouTubeClient.SearchPage page = YtDlpSearch.parseSearchJson(output, "aria math");

        assertEquals("aria math", page.query());
        assertEquals("", page.nextPageToken());
        assertFalse(page.hasMore());
        assertEquals(3, page.results().size());

        YouTubeClient.SearchResult first = page.results().get(0);
        assertEquals("atgjKEgSqSU", first.videoId());
        assertEquals("C418 - Aria Math", first.title());
        assertEquals("NycrypticProject", first.channelTitle());
        assertEquals("Minecraft Volume Beta", first.description());
        assertEquals("https://i.ytimg.com/vi/atgjKEgSqSU/hq720.jpg", first.thumbnailUrl());
        assertEquals(310L, first.durationSeconds());
        assertEquals(24_719_275L, first.viewCount());
        assertEquals("https://www.youtube.com/watch?v=atgjKEgSqSU", first.watchUrl());

        YouTubeClient.SearchResult second = page.results().get(1);
        assertEquals("6YFJk326vHY", second.videoId());
        assertEquals("", second.description());
        // No thumbnails in the yt-dlp output, so the static watch thumbnail URL is used.
        assertEquals("https://i.ytimg.com/vi/6YFJk326vHY/mqdefault.jpg", second.thumbnailUrl());

        YouTubeClient.SearchResult third = page.results().get(2);
        assertEquals("x2Jw7WeVbV8", third.videoId());
        assertEquals("Untitled video", third.title());
        assertEquals("Unknown channel", third.channelTitle());
    }

    @Test
    void parseJsonLinesKeepsTheSearchOrder() {
        String output = """
                {"id": "aaaaaaaaaaa", "title": "One"}
                {"id": "bbbbbbbbbbb", "title": "Two"}
                """;

        YouTubeClient.SearchPage page = YtDlpSearch.parseSearchJson(output, "q");

        assertEquals(2, page.results().size());
        assertEquals("aaaaaaaaaaa", page.results().get(0).videoId());
        assertEquals("bbbbbbbbbbb", page.results().get(1).videoId());
    }

    @Test
    void parseRejectsEmptyOrBrokenOutput() {
        assertThrows(YtDlpSearch.YtDlpSearchException.class, () -> YtDlpSearch.parseSearchJson("", "q"));
        assertThrows(YtDlpSearch.YtDlpSearchException.class, () -> YtDlpSearch.parseSearchJson("   \n  ", "q"));
        assertThrows(YtDlpSearch.YtDlpSearchException.class, () -> YtDlpSearch.parseSearchJson("{not json}", "q"));
    }

    @Test
    void parseSkipsBrokenLinesButKeepsValidOnes() {
        String output = """
                {not json}
                {"id": "aaaaaaaaaaa", "title": "One"}
                """;

        YouTubeClient.SearchPage page = YtDlpSearch.parseSearchJson(output, "q");

        assertEquals(1, page.results().size());
        assertEquals("aaaaaaaaaaa", page.results().get(0).videoId());
    }
}
