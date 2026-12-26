package dev.tubeoverlay.youtube;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YouTubeClientTest {
    @Test
    void parseSearchPageExtractsVideoResultsAndDropsInvalidIds() {
        String json = """
                {
                  "nextPageToken": "CAoQAA",
                  "items": [
                    {
                      "id": {"kind": "youtube#video", "videoId": "dQw4w9WgXcQ"},
                      "snippet": {
                        "title": "  Never\\nGonna   Give You Up  ",
                        "channelTitle": "Rick Astley",
                        "description": "Line one\\r\\nLine two",
                        "publishedAt": "2009-10-25T06:57:33Z",
                        "thumbnails": {
                          "default": {"url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/default.jpg"},
                          "medium": {"url": "https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg"}
                        }
                      }
                    },
                    {
                      "id": {"kind": "youtube#channel", "channelId": "UC1234567890"},
                      "snippet": {"title": "A channel, not a video"}
                    },
                    {
                      "id": {"kind": "youtube#video", "videoId": "bad!"},
                      "snippet": {"title": "Rejected id"}
                    },
                    {
                      "id": {"videoId": "abcDEF12345"},
                      "snippet": {
                        "title": "",
                        "channelTitle": "",
                        "description": "",
                        "thumbnails": {
                          "high": {"url": "https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg"}
                        }
                      }
                    }
                  ]
                }
                """;

        YouTubeClient.SearchPage page = YouTubeClient.parseSearchPage(json, "never gonna");

        assertEquals("never gonna", page.query());
        assertEquals("CAoQAA", page.nextPageToken());
        assertTrue(page.hasMore());
        List<YouTubeClient.SearchResult> results = page.results();
        assertEquals(2, results.size());

        YouTubeClient.SearchResult first = results.get(0);
        assertEquals("dQw4w9WgXcQ", first.videoId());
        assertEquals("Never Gonna Give You Up", first.title());
        assertEquals("Rick Astley", first.channelTitle());
        assertEquals("Line one Line two", first.description());
        assertEquals("https://i.ytimg.com/vi/dQw4w9WgXcQ/mqdefault.jpg", first.thumbnailUrl());
        assertEquals("2009-10-25T06:57:33Z", first.publishedAt());
        assertEquals(0L, first.durationSeconds());
        assertEquals(0L, first.viewCount());
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", first.watchUrl());

        YouTubeClient.SearchResult second = results.get(1);
        assertEquals("abcDEF12345", second.videoId());
        assertEquals("Untitled video", second.title());
        assertEquals("Unknown channel", second.channelTitle());
        assertEquals("", second.description());
        assertEquals("https://i.ytimg.com/vi/abcDEF12345/hqdefault.jpg", second.thumbnailUrl());
    }

    @Test
    void parseSearchPageHandlesEmptyAndMissingFields() {
        YouTubeClient.SearchPage page = YouTubeClient.parseSearchPage("{\"items\": []}", null);
        assertTrue(page.results().isEmpty());
        assertFalse(page.hasMore());
        assertEquals("", page.query());

        YouTubeClient.SearchPage missingItems = YouTubeClient.parseSearchPage("{}", "query");
        assertTrue(missingItems.results().isEmpty());
        assertFalse(missingItems.hasMore());
    }

    @Test
    void parseSearchPageRejectsInvalidJson() {
        assertThrows(YouTubeClient.YouTubeException.class, () -> YouTubeClient.parseSearchPage("not json", "q"));
        assertThrows(YouTubeClient.YouTubeException.class, () -> YouTubeClient.parseSearchPage("[]", "q"));
        assertThrows(YouTubeClient.YouTubeException.class, () -> YouTubeClient.parseSearchPage("", "q"));
    }

    @Test
    void parseVideoDetailsExtractsDurationAndViewCount() {
        String json = """
                {
                  "items": [
                    {
                      "id": "dQw4w9WgXcQ",
                      "contentDetails": {"duration": "PT3M33S"},
                      "statistics": {"viewCount": "1642945678"}
                    },
                    {
                      "id": "abcDEF12345",
                      "contentDetails": {"duration": "PT1H2M3S"},
                      "statistics": {}
                    },
                    {
                      "id": "",
                      "contentDetails": {"duration": "PT10S"}
                    },
                    {
                      "id": "noDetails"
                    }
                  ]
                }
                """;

        Map<String, YouTubeClient.VideoDetails> details = YouTubeClient.parseVideoDetails(json);

        assertEquals(3, details.size());
        assertEquals(new YouTubeClient.VideoDetails(213L, 1_642_945_678L), details.get("dQw4w9WgXcQ"));
        assertEquals(new YouTubeClient.VideoDetails(3723L, 0L), details.get("abcDEF12345"));
        assertEquals(new YouTubeClient.VideoDetails(0L, 0L), details.get("noDetails"));
    }

    @Test
    void parseVideoDetailsRejectsInvalidJson() {
        assertThrows(YouTubeClient.YouTubeException.class, () -> YouTubeClient.parseVideoDetails("{"));
    }

    @Test
    void parseIsoDurationSecondsHandlesCommonCases() {
        assertEquals(0L, YouTubeClient.parseIsoDurationSeconds(null));
        assertEquals(0L, YouTubeClient.parseIsoDurationSeconds(""));
        assertEquals(0L, YouTubeClient.parseIsoDurationSeconds("not a duration"));
        assertEquals(213L, YouTubeClient.parseIsoDurationSeconds("PT3M33S"));
        assertEquals(3723L, YouTubeClient.parseIsoDurationSeconds("PT1H2M3S"));
        assertEquals(93784L, YouTubeClient.parseIsoDurationSeconds("P1DT2H3M4S"));
        assertEquals(0L, YouTubeClient.parseIsoDurationSeconds("PT-5S"));
        assertEquals(90L, YouTubeClient.parseIsoDurationSeconds(" PT1M30S "));
    }

    @Test
    void searchParametersUseApiKeyWhenConfigured() {
        Map<String, String> params = YouTubeClient.searchParameters("aria math", "", "KEY123");

        assertEquals("KEY123", params.get("key"));
        assertEquals("aria math", params.get("q"));
        assertEquals("video", params.get("type"));
        assertEquals("20", params.get("maxResults"));
        assertFalse(params.containsKey("pageToken"));
        assertFalse(params.containsKey("access_token"));
        assertFalse(params.containsKey("Authorization"));
    }

    @Test
    void searchParametersOmitKeyWhenBlank() {
        Map<String, String> params = YouTubeClient.searchParameters("q", "PAGE2", "  ");

        assertFalse(params.containsKey("key"));
        assertEquals("PAGE2", params.get("pageToken"));
    }

    @Test
    void describeErrorExplainsApiKeyProblems() {
        String invalidKey = "{\"error\":{\"code\":400,\"message\":\"API key not valid. Please pass a valid API key.\","
                + "\"errors\":[{\"reason\":\"badRequest\",\"message\":\"API key not valid.\"}]}}";
        assertTrue(YouTubeClient.describeError(400, invalidKey).toLowerCase().contains("api key"));

        String disabled = "{\"error\":{\"code\":403,\"message\":\"YouTube Data API v3 has not been used in project 1 "
                + "before or it is disabled.\",\"errors\":[{\"reason\":\"accessNotConfigured\"}]}}";
        assertTrue(YouTubeClient.describeError(403, disabled).contains("YouTube Data API v3"));

        String quota = "{\"error\":{\"code\":403,\"message\":\"quota exceeded\","
                + "\"errors\":[{\"reason\":\"quotaExceeded\"}]}}";
        assertTrue(YouTubeClient.describeError(403, quota).contains("100"));
    }

    @Test
    void searchPageDefensivelyCopiesResultsAndNormalizesNextToken() {
        YouTubeClient.SearchResult result = new YouTubeClient.SearchResult(
                "dQw4w9WgXcQ", "t", "c", "d", "", "", 10L, 20L);
        YouTubeClient.SearchPage page = new YouTubeClient.SearchPage("q", List.of(result), null);
        assertEquals("", page.nextPageToken());
        assertFalse(page.hasMore());
        assertThrows(UnsupportedOperationException.class, () -> page.results().add(result));
        assertEquals(new YouTubeClient.SearchResult("dQw4w9WgXcQ", "t", "c", "d", "", "", 42L, 99L),
                result.withDetails(42L, 99L));
    }
}
