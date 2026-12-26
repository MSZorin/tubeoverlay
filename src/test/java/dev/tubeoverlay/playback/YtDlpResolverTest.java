package dev.tubeoverlay.playback;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class YtDlpResolverTest {
    @Test
    void formatsAreSeparateVideoAndAudioStreams() {
        String json = """
                {
                  "title": "Resolved title",
                  "duration": 212.5,
                  "http_headers": {"User-Agent": "CustomAgent/1.0"},
                  "requested_formats": [
                    {
                      "url": "https://media.example/video?sig=1",
                      "vcodec": "avc1.64001f",
                      "acodec": "none",
                      "width": 1280,
                      "height": 720
                    },
                    {
                      "url": "https://media.example/audio?sig=2",
                      "vcodec": "none",
                      "acodec": "mp4a.40.2",
                      "width": 0,
                      "height": 0
                    }
                  ]
                }
                """;

        YtDlpResolver.ResolvedStream stream = YtDlpResolver.parseJson(json, "Fallback title");

        assertEquals("Resolved title", stream.title());
        assertEquals(212_500L, stream.durationMs());
        assertEquals("https://media.example/video?sig=1", stream.videoUrl());
        assertEquals("https://media.example/audio?sig=2", stream.audioUrl());
        assertEquals("CustomAgent/1.0", stream.userAgent());
        assertEquals(1280, stream.videoWidth());
        assertEquals(720, stream.videoHeight());
        assertTrue(stream.hasVideo());
        assertTrue(stream.hasAudio());
    }

    @Test
    void fallbackTitleAndDefaultUserAgentAreUsedWhenMissing() {
        String json = """
                {
                  "requested_formats": [
                    {"url": "https://media.example/v", "vcodec": "avc1", "acodec": "none"},
                    {"url": "https://media.example/a", "vcodec": "none", "acodec": "mp4a"}
                  ]
                }
                """;

        YtDlpResolver.ResolvedStream stream = YtDlpResolver.parseJson(json, "Search title");

        assertEquals("Search title", stream.title());
        assertEquals(0L, stream.durationMs());
        assertEquals("https://media.example/v", stream.videoUrl());
        assertEquals("https://media.example/a", stream.audioUrl());
        assertTrue(stream.userAgent().startsWith("Mozilla/5.0"));
        assertEquals(0, stream.videoWidth());
        assertEquals(0, stream.videoHeight());
        assertArrayEquals(new int[]{854, 480}, stream.targetVideoSize(480));
    }

    @Test
    void nullFallbackTitleBecomesEmptyString() {
        String json = """
                {"requested_formats": [{"url": "https://media.example/a", "vcodec": "none", "acodec": "mp4a"}]}
                """;
        YtDlpResolver.ResolvedStream stream = YtDlpResolver.parseJson(json, null);
        assertEquals("", stream.title());
        assertNull(stream.videoUrl());
        assertFalse(stream.hasVideo());
        assertTrue(stream.hasAudio());
        assertEquals(0, stream.videoWidth());
        assertEquals(0, stream.videoHeight());
    }

    @Test
    void combinedRequestedFormatIsUsedForBothPipes() {
        String json = """
                {
                  "title": "Progressive",
                  "duration": 10,
                  "requested_formats": [
                    {
                      "url": "https://media.example/combined",
                      "vcodec": "avc1.42001E",
                      "acodec": "mp4a.40.2",
                      "width": 640,
                      "height": 360
                    }
                  ]
                }
                """;

        YtDlpResolver.ResolvedStream stream = YtDlpResolver.parseJson(json, "");

        assertEquals("https://media.example/combined", stream.videoUrl());
        assertEquals("https://media.example/combined", stream.audioUrl());
        assertEquals(640, stream.videoWidth());
        assertEquals(360, stream.videoHeight());
    }

    @Test
    void topLevelUrlIsUsedWhenRequestedFormatsAreAbsent() {
        String json = """
                {
                  "url": "https://media.example/top",
                  "vcodec": "avc1",
                  "acodec": "mp4a",
                  "width": 640,
                  "height": 360,
                  "duration": 5,
                  "title": "Top level"
                }
                """;

        YtDlpResolver.ResolvedStream stream = YtDlpResolver.parseJson(json, "");

        assertEquals("https://media.example/top", stream.videoUrl());
        assertEquals("https://media.example/top", stream.audioUrl());
        assertEquals(640, stream.videoWidth());
        assertEquals(360, stream.videoHeight());
        assertEquals(5_000L, stream.durationMs());
    }

    @Test
    void missingAudioStreamIsRejected() {
        String json = """
                {
                  "title": "Video only",
                  "url": "https://media.example/video",
                  "vcodec": "avc1",
                  "acodec": "none",
                  "width": 1280,
                  "height": 720
                }
                """;
        YtDlpResolver.YtDlpException error = assertThrows(YtDlpResolver.YtDlpException.class,
                () -> YtDlpResolver.parseJson(json, ""));
        assertTrue(error.getMessage().contains("audio"));
    }

    @Test
    void nonHttpUrlsAreIgnored() {
        String json = """
                {
                  "requested_formats": [
                    {"url": "file:///tmp/video.mp4", "vcodec": "avc1", "acodec": "none"},
                    {"url": "https://media.example/a", "vcodec": "none", "acodec": "mp4a"}
                  ]
                }
                """;
        YtDlpResolver.ResolvedStream stream = YtDlpResolver.parseJson(json, "");
        assertNull(stream.videoUrl());
        assertEquals("https://media.example/a", stream.audioUrl());
    }

    @Test
    void invalidJsonThrows() {
        assertThrows(RuntimeException.class, () -> YtDlpResolver.parseJson("not json", ""));
        assertThrows(YtDlpResolver.YtDlpException.class, () -> YtDlpResolver.parseJson("[]", ""));
        assertThrows(YtDlpResolver.YtDlpException.class, () -> YtDlpResolver.parseJson("{}", ""));
    }

    @Test
    void formatSelectorRespectsHeightAndPrefersMp4AvcAac() {
        String selector = YtDlpResolver.formatSelector(480);
        assertTrue(selector.startsWith("bv*[height<=480][ext=mp4][vcodec^=avc1]+ba[ext=m4a]"));
        assertTrue(selector.contains("/b[height<=480]"));
        assertFalse(selector.contains("height<=720"));

        assertTrue(YtDlpResolver.formatSelector(100).startsWith("bv*[height<=240]"));
        assertTrue(YtDlpResolver.formatSelector(1080).startsWith("bv*[height<=1080]"));
    }

    @Test
    void targetVideoSizeCapsHeightAndKeepsEvenAspectRatio() {
        YtDlpResolver.ResolvedStream stream = new YtDlpResolver.ResolvedStream(
                "t", 0L, "https://media.example/v", "https://media.example/a", "ua", 1920, 1080);

        assertArrayEquals(new int[]{852, 480}, stream.targetVideoSize(480));
        assertArrayEquals(new int[]{426, 240}, stream.targetVideoSize(240));
        assertArrayEquals(new int[]{426, 240}, stream.targetVideoSize(100));
        assertArrayEquals(new int[]{1920, 1080}, stream.targetVideoSize(1080));
        assertArrayEquals(new int[]{1280, 720}, stream.targetVideoSize(720));
    }

    @Test
    void targetVideoSizeHandlesUnknownOrSmallSourceSizes() {
        YtDlpResolver.ResolvedStream unknown = new YtDlpResolver.ResolvedStream(
                "t", 0L, "https://media.example/v", "https://media.example/a", "ua", 0, 0);
        assertArrayEquals(new int[]{426, 240}, unknown.targetVideoSize(240));
        assertArrayEquals(new int[]{854, 480}, unknown.targetVideoSize(480));

        YtDlpResolver.ResolvedStream small = new YtDlpResolver.ResolvedStream(
                "t", 0L, "https://media.example/v", "https://media.example/a", "ua", 320, 180);
        assertArrayEquals(new int[]{320, 180}, small.targetVideoSize(480));
    }

    @Test
    void buildCommandAddsCookiesWhenConfigured() {
        List<String> plain = YtDlpResolver.buildCommand(
                "yt-dlp", "https://www.youtube.com/watch?v=dQw4w9WgXcQ", 480, "");
        assertEquals("yt-dlp", plain.get(0));
        assertTrue(plain.contains("-J"));
        assertFalse(plain.contains("--cookies-from-browser"));
        assertTrue(plain.contains(YtDlpResolver.formatSelector(480)));
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", plain.get(plain.size() - 1));

        List<String> withCookies = YtDlpResolver.buildCommand(" /opt/yt-dlp ", "https://youtu.be/x", 720, "Firefox");
        assertEquals("/opt/yt-dlp", withCookies.get(0));
        int index = withCookies.indexOf("--cookies-from-browser");
        assertTrue(index > 0, "the cookies flag must come before the URL");
        assertEquals("firefox", withCookies.get(index + 1));
        assertTrue(withCookies.contains(YtDlpResolver.formatSelector(720)));
    }

    @Test
    void buildCommandUsesACookiesFileWhenNoBrowserIsSet() {
        List<String> command = YtDlpResolver.buildCommand(
                "yt-dlp", "https://youtu.be/x", 480, "", " C:/cookies/cookies.txt ");
        int index = command.indexOf("--cookies");
        assertTrue(index > 0, "the cookies flag must come before the URL");
        assertEquals("C:/cookies/cookies.txt", command.get(index + 1));
        assertFalse(command.contains("--cookies-from-browser"));
        assertEquals("https://youtu.be/x", command.get(command.size() - 1));
    }

    @Test
    void buildCommandPrefersTheBrowserOverTheCookiesFile() {
        // yt-dlp cannot use both flags at once, so a browser wins.
        List<String> command = YtDlpResolver.buildCommand(
                "yt-dlp", "https://youtu.be/x", 480, "chrome", "C:/cookies/cookies.txt");
        assertEquals("chrome", command.get(command.indexOf("--cookies-from-browser") + 1));
        assertFalse(command.contains("--cookies"));
        assertFalse(command.contains("C:/cookies/cookies.txt"));
    }

    @Test
    void buildCommandIgnoresBlankCookiesFile() {
        List<String> command = YtDlpResolver.buildCommand("yt-dlp", "https://youtu.be/x", 480, "", "   ");
        assertFalse(command.contains("--cookies"));
        assertFalse(command.contains("--cookies-from-browser"));
    }

    @Test
    void buildCommandIgnoresUnknownCookiesBrowser() {
        List<String> command = YtDlpResolver.buildCommand("yt-dlp", "https://youtu.be/x", 480, " netscape ");
        assertFalse(command.contains("--cookies-from-browser"));
        assertFalse(command.contains("netscape"));
    }

    @Test
    void describeFailureExplainsBotChecksPrivateVideosAndEmptyOutput() {
        String bot = "ERROR: [youtube] xyz: Sign in to confirm you\u2019re not a bot. This helps protect our community.";
        assertTrue(YtDlpResolver.describeFailure(bot, 1).toLowerCase().contains("cookie"));

        String privateVideo = "ERROR: [youtube] xyz: Private video. Sign in if you've been granted access to this video";
        assertTrue(YtDlpResolver.describeFailure(privateVideo, 1).toLowerCase().contains("private"));

        String unavailable = "ERROR: [youtube] xyz: Video unavailable";
        assertTrue(YtDlpResolver.describeFailure(unavailable, 1).toLowerCase().contains("unavailable"));

        assertEquals("yt-dlp exited with code 3.", YtDlpResolver.describeFailure("   ", 3));
    }

    @Test
    void decryptFailureIsDetectedAndExplained() {
        String dpapi = "ERROR: Failed to decrypt with DPAPI. See  "
                + "https://github.com/yt-dlp/yt-dlp/issues/10927  for more info";
        assertTrue(YtDlpResolver.isCookieFailure(dpapi));
        assertFalse(YtDlpResolver.isCookieFailure("ERROR: [youtube] xyz: Video unavailable"));
        assertFalse(YtDlpResolver.isCookieFailure(""));
        assertFalse(YtDlpResolver.isCookieFailure(null));

        assertTrue(YtDlpResolver.wantsCookies("chrome", ""));
        assertTrue(YtDlpResolver.wantsCookies("", "D:/cookies.txt"));
        assertFalse(YtDlpResolver.wantsCookies(" ", "  "));
        assertFalse(YtDlpResolver.wantsCookies(null, null));

        String message = YtDlpResolver.describeFailure(dpapi, 1).toLowerCase();
        assertTrue(message.contains("cookies.txt"));
        assertTrue(message.contains("off"));
    }

    @Test
    void chromeCookieCopyFailureIsDetectedAndExplained() {
        String copyFailure = "ERROR: Could not copy Chrome cookie database. See  "
                + "https://github.com/yt-dlp/yt-dlp/issues/7271  for more info\r\n"
                + "ERROR: Could not copy Chrome cookie database. See  "
                + "https://github.com/yt-dlp/yt-dlp/issues/7271  for more info\r\n";
        assertTrue(YtDlpResolver.isCookieFailure(copyFailure));
        assertTrue(YtDlpResolver.isCookieFailure(
                "ERROR: 'C:\\cookies.txt' does not look like a Netscape format cookies file"));
        assertTrue(YtDlpResolver.isCookieFailure("ERROR: Failed to open cookie database"));
        assertTrue(YtDlpResolver.isCookieFailure("ERROR: could not read cookies: Permission denied"));
        assertFalse(YtDlpResolver.isCookieFailure(
                "ERROR: unable to download video data: HTTP Error 403: Forbidden"));

        String message = YtDlpResolver.describeFailure(copyFailure, 1).toLowerCase();
        assertTrue(message.contains("cookies.txt"));
        assertTrue(message.contains("off"));
        assertFalse(message.contains("issues/7271"));
    }

    @Test
    void resolvedStreamBlankChecks() {
        YtDlpResolver.ResolvedStream blank = new YtDlpResolver.ResolvedStream("t", 0L, " ", "", "ua", 0, 0);
        assertFalse(blank.hasVideo());
        assertFalse(blank.hasAudio());
    }

    @Test
    void perFormatHttpHeadersOverrideRootHeadersAndDriveEachUserAgent() {
        String json = """
                {
                  "title": "Headers",
                  "duration": 30,
                  "http_headers": {
                    "User-Agent": "RootAgent/1.0",
                    "Accept-Language": "en-US",
                    "Host": "www.youtube.com",
                    "Connection": "keep-alive"
                  },
                  "requested_formats": [
                    {
                      "url": "https://media.example/video",
                      "vcodec": "avc1",
                      "acodec": "none",
                      "width": 640,
                      "height": 360,
                      "http_headers": {
                        "User-Agent": "VideoAgent/2.0",
                        "Referer": "https://www.youtube.com/watch?v=x",
                        "X-Video": "yes\\r\\nInjected: no"
                      }
                    },
                    {
                      "url": "https://media.example/audio",
                      "vcodec": "none",
                      "acodec": "mp4a",
                      "http_headers": {
                        "User-Agent": "AudioAgent/3.0",
                        "Content-Length": "999",
                        "X-Empty": "   ",
                        "X-Audio": "yes"
                      }
                    }
                  ]
                }
                """;

        YtDlpResolver.ResolvedStream stream = YtDlpResolver.parseJson(json, "");

        // The record user agent is the merged fallback derived from the video headers first.
        assertEquals("VideoAgent/2.0", stream.userAgent());
        assertEquals("VideoAgent/2.0", stream.videoUserAgent());
        assertEquals("AudioAgent/3.0", stream.audioUserAgent());
        assertEquals("https://www.youtube.com/watch?v=x", stream.videoHeaders().get("Referer"));
        assertEquals("en-US", stream.videoHeaders().get("Accept-Language"));
        assertEquals("yesInjected: no", stream.videoHeaders().get("X-Video"));
        assertFalse(stream.videoHeaders().containsKey("Host"));
        assertFalse(stream.videoHeaders().containsKey("Connection"));
        assertEquals("yes", stream.audioHeaders().get("X-Audio"));
        assertEquals("en-US", stream.audioHeaders().get("Accept-Language"));
        assertFalse(stream.audioHeaders().containsKey("Content-Length"));
        assertFalse(stream.audioHeaders().containsKey("X-Empty"));
    }

    @Test
    void streamUserAgentFallsBackToTheResolvedOrDefaultAgent() {
        YtDlpResolver.ResolvedStream mixed = new YtDlpResolver.ResolvedStream(
                "t", 0L, "https://media.example/v", "https://media.example/a", "Fallback/1.0", 640, 360,
                Map.of("User-Agent", "VideoOnly/2.0"), Map.of());
        assertEquals("VideoOnly/2.0", mixed.videoUserAgent());
        assertEquals("Fallback/1.0", mixed.audioUserAgent());

        YtDlpResolver.ResolvedStream empty = new YtDlpResolver.ResolvedStream(
                "t", 0L, "https://media.example/v", "https://media.example/a", "  ", 640, 360);
        assertTrue(empty.videoUserAgent().startsWith("Mozilla/5.0"));
        assertTrue(empty.audioUserAgent().startsWith("Mozilla/5.0"));
    }
}
