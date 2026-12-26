package dev.tubeoverlay.youtube;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.tubeoverlay.oauth.OAuthManager;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * YouTube Data API v3 client. Search and public video details work with only an API key.
 * When no API key is saved, the signed-in user's OAuth token (scope youtube.readonly) is used.
 * All HTTP work runs on the provided worker executor.
 */
public final class YouTubeClient {
    private static final String API_BASE = "https://www.googleapis.com/youtube/v3/";
    private static final Pattern VIDEO_ID = Pattern.compile("^[A-Za-z0-9_-]{6,20}$");
    private static final int MAX_RESULTS = 20;

    public record SearchResult(
            String videoId,
            String title,
            String channelTitle,
            String description,
            String thumbnailUrl,
            String publishedAt,
            long durationSeconds,
            long viewCount
    ) {
        public String watchUrl() {
            return "https://www.youtube.com/watch?v=" + videoId;
        }

        public SearchResult withDetails(long duration, long views) {
            return new SearchResult(videoId, title, channelTitle, description, thumbnailUrl, publishedAt, duration, views);
        }
    }

    public record SearchPage(String query, List<SearchResult> results, String nextPageToken) {
        public SearchPage {
            results = List.copyOf(results);
            nextPageToken = nextPageToken == null ? "" : nextPageToken;
        }

        public boolean hasMore() {
            return !nextPageToken.isBlank();
        }
    }

    public record VideoDetails(long durationSeconds, long viewCount) {
    }

    public static final class YouTubeException extends RuntimeException {
        public YouTubeException(String message) {
            super(message);
        }

        public YouTubeException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private final OAuthManager oauth;
    private final Supplier<String> apiKeySupplier;
    private final Executor executor;
    private final HttpClient http;

    public YouTubeClient(OAuthManager oauth, Supplier<String> apiKeySupplier, Executor executor) {
        this.oauth = oauth;
        this.apiKeySupplier = apiKeySupplier == null ? () -> "" : apiKeySupplier;
        this.executor = executor;
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
    }

    public CompletableFuture<SearchPage> search(String query) {
        return search(query, "");
    }

    public CompletableFuture<SearchPage> search(String query, String pageToken) {
        String cleaned = query == null ? "" : query.trim();
        if (cleaned.isEmpty()) {
            return CompletableFuture.failedFuture(new YouTubeException("Enter a search query first."));
        }
        String token = pageToken == null ? "" : pageToken;
        return CompletableFuture.supplyAsync(() -> cleaned, executor)
                .thenCompose(ignored -> searchWithToken(cleaned, token, false));
    }

    private String currentApiKey() {
        String key = apiKeySupplier.get();
        return key == null ? "" : key.trim();
    }

    private CompletableFuture<SearchPage> searchWithToken(String query, String pageToken, boolean forceRefresh) {
        String apiKey = currentApiKey();
        if (!apiKey.isBlank()) {
            return sendSearchRequest(query, pageToken, apiKey, "")
                    .thenCompose(response -> finishSearch(response, query, pageToken, "", false));
        }
        return oauth.getAccessToken(forceRefresh).thenCompose(token -> sendSearchRequest(query, pageToken, "", token)
                .thenCompose(response -> finishSearch(response, query, pageToken, token, !forceRefresh)));
    }

    private CompletableFuture<SearchPage> finishSearch(
            HttpResponse<String> response,
            String query,
            String pageToken,
            String accessToken,
            boolean retryOnUnauthorized
    ) {
        if (response.statusCode() == 401 && retryOnUnauthorized) {
            return searchWithToken(query, pageToken, true);
        }
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            return CompletableFuture.failedFuture(new YouTubeException(describeError(response.statusCode(), response.body())));
        }
        SearchPage page;
        try {
            page = parseSearchPage(response.body(), query);
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(new YouTubeException("YouTube returned an unexpected search response.", e));
        }
        if (page.results().isEmpty()) {
            return CompletableFuture.completedFuture(page);
        }
        return fetchVideoDetails(page.results(), currentApiKey(), accessToken)
                .thenApply(details -> applyDetails(page, details));
    }

    /**
     * Builds the search.list query. Public video data needs only the key, so the key is
     * added when it is present and no bearer token is used. Package-private for tests.
     */
    static Map<String, String> searchParameters(String query, String pageToken, String apiKey) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("part", "snippet");
        params.put("type", "video");
        params.put("maxResults", String.valueOf(MAX_RESULTS));
        params.put("q", query);
        if (pageToken != null && !pageToken.isBlank()) {
            params.put("pageToken", pageToken);
        }
        if (apiKey != null && !apiKey.isBlank()) {
            params.put("key", apiKey.trim());
        }
        return params;
    }

    private CompletableFuture<HttpResponse<String>> sendSearchRequest(
            String query, String pageToken, String apiKey, String accessToken) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(API_BASE + "search?" + encodeQuery(searchParameters(query, pageToken, apiKey))))
                .timeout(Duration.ofSeconds(30))
                .header("Accept", "application/json")
                .GET();
        if (apiKey.isBlank() && accessToken != null && !accessToken.isBlank()) {
            builder.header("Authorization", "Bearer " + accessToken);
        }
        return http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private CompletableFuture<Map<String, VideoDetails>> fetchVideoDetails(
            List<SearchResult> results, String apiKey, String accessToken) {
        StringBuilder ids = new StringBuilder();
        for (SearchResult result : results) {
            if (ids.length() > 0) {
                ids.append(',');
            }
            ids.append(result.videoId());
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("part", "contentDetails,statistics");
        params.put("id", ids.toString());
        if (apiKey != null && !apiKey.isBlank()) {
            params.put("key", apiKey.trim());
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(
                        URI.create(API_BASE + "videos?" + encodeQuery(params)))
                .timeout(Duration.ofSeconds(20))
                .header("Accept", "application/json")
                .GET();
        if ((apiKey == null || apiKey.isBlank()) && accessToken != null && !accessToken.isBlank()) {
            builder.header("Authorization", "Bearer " + accessToken);
        }
        return http.sendAsync(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
                .thenApply(response -> {
                    if (response.statusCode() < 200 || response.statusCode() >= 300) {
                        return Map.<String, VideoDetails>of();
                    }
                    return parseVideoDetails(response.body());
                })
                .exceptionally(error -> Map.of());
    }

    private static SearchPage applyDetails(SearchPage page, Map<String, VideoDetails> details) {
        List<SearchResult> enriched = new ArrayList<>(page.results().size());
        for (SearchResult result : page.results()) {
            VideoDetails info = details.get(result.videoId());
            if (info == null) {
                enriched.add(result);
            } else {
                enriched.add(result.withDetails(info.durationSeconds(), info.viewCount()));
            }
        }
        return new SearchPage(page.query(), enriched, page.nextPageToken());
    }

    /**
     * Parses a search.list JSON response. Package-private for tests.
     */
    public static SearchPage parseSearchPage(String json, String query) {
        JsonObject root = parseObject(json);
        List<SearchResult> results = new ArrayList<>();
        JsonArray items = array(root, "items");
        for (JsonElement element : items) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject item = element.getAsJsonObject();
            JsonObject id = object(item, "id");
            String videoId = string(id, "videoId");
            if (!VIDEO_ID.matcher(videoId).matches()) {
                continue;
            }
            JsonObject snippet = object(item, "snippet");
            String title = cleanText(string(snippet, "title"), 300);
            if (title.isBlank()) {
                title = "Untitled video";
            }
            String channel = cleanText(string(snippet, "channelTitle"), 120);
            if (channel.isBlank()) {
                channel = "Unknown channel";
            }
            String description = cleanText(string(snippet, "description"), 360);
            String thumbnail = thumbnailUrl(object(snippet, "thumbnails"));
            String publishedAt = string(snippet, "publishedAt");
            results.add(new SearchResult(videoId, title, channel, description, thumbnail, publishedAt, 0L, 0L));
        }
        String nextPageToken = string(root, "nextPageToken");
        return new SearchPage(query == null ? "" : query, results, nextPageToken);
    }

    /**
     * Parses a videos.list JSON response into video ID to details. Package-private for tests.
     */
    public static Map<String, VideoDetails> parseVideoDetails(String json) {
        Map<String, VideoDetails> details = new LinkedHashMap<>();
        JsonObject root = parseObject(json);
        for (JsonElement element : array(root, "items")) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject item = element.getAsJsonObject();
            String videoId = string(item, "id");
            if (videoId.isBlank()) {
                continue;
            }
            JsonObject contentDetails = object(item, "contentDetails");
            JsonObject statistics = object(item, "statistics");
            long seconds = parseIsoDurationSeconds(string(contentDetails, "duration"));
            long views = parseLong(string(statistics, "viewCount"));
            details.put(videoId, new VideoDetails(seconds, views));
        }
        return details;
    }

    public static long parseIsoDurationSeconds(String value) {
        if (value == null || value.isBlank()) {
            return 0L;
        }
        try {
            return Math.max(0L, Duration.parse(value.trim()).getSeconds());
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    static String describeError(int status, String body) {
        String message = "";
        String reason = "";
        JsonObject root = parseJsonObject(body);
        if (root != null) {
            JsonObject error = object(root, "error");
            message = string(error, "message");
            JsonArray errors = array(error, "errors");
            if (errors.size() > 0 && errors.get(0).isJsonObject()) {
                reason = string(errors.get(0).getAsJsonObject(), "reason");
            }
            if (message.isBlank()) {
                message = string(root, "error_description");
            }
        }
        String lowerMessage = message.toLowerCase(java.util.Locale.ROOT);
        if ("keyInvalid".equals(reason) || "badRequest".equals(reason) && lowerMessage.contains("api key")) {
            return "YouTube API key is not valid. Copy the key again from Google Cloud into Settings.";
        }
        if ("accessNotConfigured".equals(reason) || "SERVICE_DISABLED".equals(reason)
                || lowerMessage.contains("has not been used in project") || lowerMessage.contains("it is disabled")) {
            return "YouTube Data API v3 is not enabled for the Google Cloud project of this key. Enable it in the Google Cloud console, then try again.";
        }
        if ("quotaExceeded".equals(reason) || "dailyLimitExceeded".equals(reason) || "rateLimitExceeded".equals(reason)) {
            return "YouTube search quota is used up for today (100 searches per day). Wait for the reset at midnight Pacific Time, or use another Google Cloud project.";
        }
        if (status == 401) {
            return "YouTube rejected the sign-in token. Sign out and sign in again, or use an API key.";
        }
        if (status == 403) {
            return "YouTube refused the request (HTTP 403)" + (message.isBlank() ? "." : ": " + message);
        }
        String suffix = message.isBlank() ? "" : ": " + message;
        return "YouTube request failed (HTTP " + status + ")" + suffix;
    }

    private static String thumbnailUrl(JsonObject thumbnails) {
        for (String key : new String[]{"medium", "high", "default"}) {
            JsonObject thumb = object(thumbnails, key);
            String url = string(thumb, "url");
            if (!url.isBlank()) {
                return url;
            }
        }
        return "";
    }

    private static String cleanText(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').replaceAll(" {2,}", " ").trim();
        if (cleaned.length() > maxLength) {
            return cleaned.substring(0, Math.max(0, maxLength - 3)).trim() + "...";
        }
        return cleaned;
    }

    private static String encodeQuery(Map<String, String> params) {
        StringBuilder builder = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (builder.length() > 0) {
                builder.append('&');
            }
            builder.append(URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8));
            builder.append('=');
            builder.append(URLEncoder.encode(entry.getValue() == null ? "" : entry.getValue(), StandardCharsets.UTF_8));
        }
        return builder.toString();
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (RuntimeException e) {
            return 0L;
        }
    }

    private static JsonObject parseJsonObject(String json) {
        try {
            JsonElement element = JsonParser.parseString(json);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonObject parseObject(String json) {
        JsonObject object = parseJsonObject(json);
        if (object == null) {
            throw new YouTubeException("YouTube returned invalid JSON.");
        }
        return object;
    }

    private static JsonObject object(JsonObject parent, String member) {
        if (parent == null || !parent.has(member) || !parent.get(member).isJsonObject()) {
            return new JsonObject();
        }
        return parent.getAsJsonObject(member);
    }

    private static JsonArray array(JsonObject parent, String member) {
        if (parent == null || !parent.has(member) || !parent.get(member).isJsonArray()) {
            return new JsonArray();
        }
        return parent.getAsJsonArray(member);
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
}
