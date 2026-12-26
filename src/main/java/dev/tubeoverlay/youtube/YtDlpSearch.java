package dev.tubeoverlay.youtube;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Searches YouTube with the external yt-dlp program. No Google account or API key is used.
 * yt-dlp is not bundled with TubeOverlay, and it scrapes YouTube, so this mode can break.
 */
public final class YtDlpSearch {
    private static final Pattern VIDEO_ID = Pattern.compile("^[A-Za-z0-9_-]{11}$");
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;

    public static final class YtDlpSearchException extends RuntimeException {
        public YtDlpSearchException(String message) {
            super(message);
        }

        public YtDlpSearchException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private YtDlpSearch() {
    }

    /**
     * Builds the yt-dlp command for a search. Public for tests.
     */
    public static List<String> buildCommand(String executable, String query, int limit, String cookiesBrowser) {
        return buildCommand(executable, query, limit, cookiesBrowser, "");
    }

    /**
     * Builds the yt-dlp command for a search with an optional cookies file. Public for tests.
     */
    public static List<String> buildCommand(
            String executable, String query, int limit, String cookiesBrowser, String cookiesFile) {
        String cleaned = query == null ? "" : query.trim();
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("Enter a search query first.");
        }
        String tool = executable == null || executable.isBlank() ? "yt-dlp" : executable.trim();
        int count = limit <= 0 ? DEFAULT_LIMIT : Math.min(MAX_LIMIT, limit);
        List<String> command = new ArrayList<>();
        command.add(tool);
        command.add("--flat-playlist");
        command.add("--no-warnings");
        command.add("--no-progress");
        command.add("--dump-json");
        dev.tubeoverlay.playback.YtDlpResolver.addCookies(command, cookiesBrowser, cookiesFile);
        command.add("ytsearch" + count + ":" + cleaned);
        return command;
    }

    /**
     * Runs a yt-dlp search. Call from a worker thread, never from the render thread.
     */
    public static YouTubeClient.SearchPage search(String ytDlpPath, String query, int limit, String cookiesBrowser) {
        return search(ytDlpPath, query, limit, cookiesBrowser, "");
    }

    /**
     * Runs a yt-dlp search with an optional cookies file. Call from a worker thread.
     */
    public static YouTubeClient.SearchPage search(
            String ytDlpPath, String query, int limit, String cookiesBrowser, String cookiesFile) {
        List<String> command;
        try {
            command = buildCommand(ytDlpPath, query, limit, cookiesBrowser, cookiesFile);
        } catch (IllegalArgumentException e) {
            throw new YtDlpSearchException(e.getMessage(), e);
        }
        Run run = runCommand(command);

        if (run.exitCode() != 0 && dev.tubeoverlay.playback.YtDlpResolver.wantsCookies(cookiesBrowser, cookiesFile)
                && dev.tubeoverlay.playback.YtDlpResolver.isCookieFailure(run.stderr())) {
            // Browsers can lock their cookie store. A plain search still works without cookies.
            Run retry = runCommand(buildCommand(ytDlpPath, query, limit, "", ""));
            if (retry.exitCode() == 0) {
                return parseSearchJson(retry.stdout(), query);
            }
            throw new YtDlpSearchException("yt-dlp could not read the browser cookies. Set Cookies to Off in Settings, "
                    + "or use a cookies.txt file. "
                    + dev.tubeoverlay.playback.YtDlpResolver.describeFailure(retry.stderr(), retry.exitCode())
                    + " In Settings you can switch search back to an API key.");
        }
        if (run.exitCode() != 0) {
            throw new YtDlpSearchException("yt-dlp search failed: "
                    + dev.tubeoverlay.playback.YtDlpResolver.describeFailure(run.stderr(), run.exitCode())
                    + " In Settings you can switch search back to an API key.");
        }
        return parseSearchJson(run.stdout(), query);
    }

    private record Run(int exitCode, String stdout, String stderr) {
    }

    private static Run runCommand(List<String> command) {
        String executable = command.get(0);

        Process process;
        try {
            process = new ProcessBuilder(command).start();
        } catch (IOException e) {
            throw new YtDlpSearchException("yt-dlp was not found at '" + executable
                    + "'. Install yt-dlp or update its path in Settings.", e);
        }

        FutureTask<byte[]> stdoutTask = new FutureTask<>(() -> process.getInputStream().readAllBytes());
        FutureTask<byte[]> stderrTask = new FutureTask<>(() -> process.getErrorStream().readAllBytes());
        Thread.ofVirtual().name("tubeoverlay-ytdlp-search-out").start(stdoutTask);
        Thread.ofVirtual().name("tubeoverlay-ytdlp-search-err").start(stderrTask);

        boolean finished;
        try {
            finished = process.waitFor(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new YtDlpSearchException("The yt-dlp search was interrupted.", e);
        }
        if (!finished) {
            process.destroyForcibly();
            throw new YtDlpSearchException("yt-dlp timed out during the search. Check your connection and try again.");
        }

        String stdout;
        String stderr;
        try {
            stdout = new String(stdoutTask.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            stderr = new String(stderrTask.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            process.destroyForcibly();
            throw new YtDlpSearchException("Could not read the yt-dlp output.", e);
        }

        return new Run(process.exitValue(), stdout, stderr);
    }

    /**
     * Parses the one JSON object per line output of "yt-dlp --dump-json --flat-playlist".
     * Public for tests.
     */
    public static YouTubeClient.SearchPage parseSearchJson(String json, String query) {
        if (json == null || json.isBlank()) {
            throw new YtDlpSearchException("yt-dlp returned no search results. Update yt-dlp and try again.");
        }
        List<YouTubeClient.SearchResult> results = new ArrayList<>();
        boolean sawObject = false;
        for (String line : json.split("\\R")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            JsonObject item = parseObject(trimmed);
            if (item == null) {
                continue;
            }
            sawObject = true;
            String videoId = string(item, "id");
            if (!VIDEO_ID.matcher(videoId).matches()) {
                continue;
            }
            String title = cleanText(string(item, "title"), 300);
            if (title.isBlank()) {
                title = "Untitled video";
            }
            String channel = cleanText(string(item, "channel"), 120);
            if (channel.isBlank()) {
                channel = cleanText(string(item, "uploader"), 120);
            }
            if (channel.isBlank()) {
                channel = "Unknown channel";
            }
            String description = cleanText(string(item, "description"), 360);
            String thumbnail = thumbnailUrl(item);
            results.add(new YouTubeClient.SearchResult(
                    videoId,
                    title,
                    channel,
                    description,
                    thumbnail,
                    "",
                    Math.max(0L, Math.round(number(item, "duration"))),
                    Math.max(0L, Math.round(number(item, "view_count")))
            ));
        }
        if (!sawObject) {
            throw new YtDlpSearchException("yt-dlp returned unexpected output. Update yt-dlp and try again.");
        }
        return new YouTubeClient.SearchPage(query == null ? "" : query, results, "");
    }

    private static JsonObject parseObject(String line) {
        try {
            JsonElement element = JsonParser.parseString(line);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String thumbnailUrl(JsonObject item) {
        JsonArray thumbnails = array(item, "thumbnails");
        String best = "";
        for (JsonElement element : thumbnails) {
            if (!element.isJsonObject()) {
                continue;
            }
            String url = string(element.getAsJsonObject(), "url");
            if (!url.isBlank()) {
                best = url;
            }
        }
        if (!best.isBlank()) {
            return best;
        }
        String id = string(item, "id");
        return id.isBlank() ? "" : "https://i.ytimg.com/vi/" + id + "/mqdefault.jpg";
    }

    private static String cleanText(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
                .replaceAll(" {2,}", " ").trim();
        if (cleaned.length() > maxLength) {
            return cleaned.substring(0, Math.max(0, maxLength - 3)).trim() + "...";
        }
        return cleaned;
    }

    private static String string(JsonObject parent, String member) {
        if (parent == null || !parent.has(member) || !parent.get(member).isJsonPrimitive()) {
            return "";
        }
        try {
            return parent.get(member).getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static double number(JsonObject parent, String member) {
        if (parent == null || !parent.has(member) || !parent.get(member).isJsonPrimitive()) {
            return 0.0;
        }
        try {
            return parent.get(member).getAsDouble();
        } catch (RuntimeException e) {
            return 0.0;
        }
    }

    private static JsonArray array(JsonObject parent, String member) {
        if (parent == null || !parent.has(member) || !parent.get(member).isJsonArray()) {
            return new JsonArray();
        }
        return parent.getAsJsonArray(member);
    }
}
