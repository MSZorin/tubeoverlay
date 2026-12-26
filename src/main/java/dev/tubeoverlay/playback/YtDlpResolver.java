package dev.tubeoverlay.playback;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.tubeoverlay.TubeOverlayClient;
import dev.tubeoverlay.youtube.YouTubeClient;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

/**
 * Resolves a YouTube watch page into direct media URLs with the external yt-dlp tool.
 * yt-dlp and FFmpeg are not bundled with TubeOverlay.
 */
public final class YtDlpResolver {
    private static final String[] SUPPORTED_COOKIES_BROWSERS = {"chrome", "firefox", "edge", "brave"};

    private static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36";

    public record ResolvedStream(
            String title,
            long durationMs,
            String videoUrl,
            String audioUrl,
            String userAgent,
            int videoWidth,
            int videoHeight,
            Map<String, String> videoHeaders,
            Map<String, String> audioHeaders
    ) {
        public ResolvedStream {
            videoHeaders = videoHeaders == null ? Map.of() : Map.copyOf(videoHeaders);
            audioHeaders = audioHeaders == null ? Map.of() : Map.copyOf(audioHeaders);
            userAgent = userAgent == null ? "" : userAgent;
        }

        /**
         * Convenience constructor for callers and tests that do not provide per-stream headers.
         */
        public ResolvedStream(
                String title,
                long durationMs,
                String videoUrl,
                String audioUrl,
                String userAgent,
                int videoWidth,
                int videoHeight
        ) {
            this(title, durationMs, videoUrl, audioUrl, userAgent, videoWidth, videoHeight, Map.of(), Map.of());
        }

        public boolean hasVideo() {
            return videoUrl != null && !videoUrl.isBlank();
        }

        public boolean hasAudio() {
            return audioUrl != null && !audioUrl.isBlank();
        }

        /**
         * User agent to send with the video URL. yt-dlp puts the matching browser user agent
         * in each format's http_headers, which can differ from the default fallback.
         */
        public String videoUserAgent() {
            return userAgentFor(videoHeaders, userAgent);
        }

        /**
         * User agent to send with the audio URL.
         */
        public String audioUserAgent() {
            return userAgentFor(audioHeaders, userAgent);
        }

        private static String userAgentFor(Map<String, String> headers, String fallback) {
            String header = headerValue(headers, "User-Agent");
            if (!header.isBlank()) {
                return header;
            }
            if (fallback != null && !fallback.isBlank()) {
                return fallback;
            }
            return DEFAULT_USER_AGENT;
        }

        private static String headerValue(Map<String, String> headers, String name) {
            if (headers == null) {
                return "";
            }
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)
                        && entry.getValue() != null) {
                    return entry.getValue();
                }
            }
            return "";
        }

        /**
         * Returns even output dimensions for the raw RGBA video pipe. The height is capped
         * and the aspect ratio of the resolved video is preserved.
         */
        public int[] targetVideoSize(int maxHeight) {
            int sourceWidth = videoWidth > 0 ? videoWidth : 854;
            int sourceHeight = videoHeight > 0 ? videoHeight : 480;
            int targetHeight = Math.min(sourceHeight, Math.max(240, maxHeight));
            targetHeight = Math.max(2, targetHeight - (targetHeight % 2));
            int targetWidth = (int) Math.round(sourceWidth * (targetHeight / (double) sourceHeight));
            targetWidth = Math.max(2, targetWidth - (targetWidth % 2));
            return new int[]{targetWidth, targetHeight};
        }
    }

    public static final class YtDlpException extends RuntimeException {
        public YtDlpException(String message) {
            super(message);
        }

        public YtDlpException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private YtDlpResolver() {
    }

    public static String formatSelector(int maxHeight) {
        String height = String.valueOf(Math.max(240, maxHeight));
        return "bv*[height<=" + height + "][ext=mp4][vcodec^=avc1]+ba[ext=m4a]"
                + "/bv*[height<=" + height + "][ext=mp4]+ba[ext=m4a]"
                + "/b[height<=" + height + "][ext=mp4]"
                + "/b[height<=" + height + "]";
    }

    /**
     * Builds the yt-dlp command. A cookies browser is added when it is one of the supported names.
     * Public for unit tests.
     */
    public static List<String> buildCommand(String executable, String watchUrl, int maxHeight, String cookiesBrowser) {
        return buildCommand(executable, watchUrl, maxHeight, cookiesBrowser, "");
    }

    /**
     * Builds the yt-dlp command. A cookies browser wins over a cookies file, because yt-dlp
     * cannot use both at once.
     */
    public static List<String> buildCommand(
            String executable, String watchUrl, int maxHeight, String cookiesBrowser, String cookiesFile) {
        String tool = executable == null || executable.isBlank() ? "yt-dlp" : executable.trim();
        List<String> command = new ArrayList<>();
        command.add(tool);
        command.add("--no-playlist");
        command.add("--no-warnings");
        command.add("--no-progress");
        addCookies(command, cookiesBrowser, cookiesFile);
        command.add("-J");
        command.add("-f");
        command.add(formatSelector(maxHeight));
        command.add(watchUrl);
        return command;
    }

    /**
     * Adds the cookies flags. yt-dlp rejects "--cookies" together with "--cookies-from-browser",
     * so a browser is used first and a file only when no browser is set.
     * Public for unit tests.
     */
    public static void addCookies(List<String> command, String cookiesBrowser, String cookiesFile) {
        String browser = normalizeCookiesBrowser(cookiesBrowser);
        if (!browser.isBlank()) {
            command.add("--cookies-from-browser");
            command.add(browser);
            return;
        }
        String file = cookiesFile == null ? "" : cookiesFile.trim();
        if (!file.isBlank()) {
            command.add("--cookies");
            command.add(file);
        }
    }

    private static String normalizeCookiesBrowser(String value) {
        if (value == null) {
            return "";
        }
        String cleaned = value.trim().toLowerCase(java.util.Locale.ROOT);
        for (String allowed : SUPPORTED_COOKIES_BROWSERS) {
            if (allowed.equals(cleaned)) {
                return cleaned;
            }
        }
        return "";
    }

    /**
     * True when the user asked yt-dlp to read browser or file cookies.
     * Public for unit tests.
     */
    public static boolean wantsCookies(String cookiesBrowser, String cookiesFile) {
        boolean browser = cookiesBrowser != null && !cookiesBrowser.isBlank();
        boolean file = cookiesFile != null && !cookiesFile.isBlank();
        return browser || file;
    }

    /**
     * True when yt-dlp failed only because it could not load the configured cookies. Browsers
     * can lock their cookie store or encrypt it in a way yt-dlp cannot read (issue 7271), and
     * a bad cookies.txt file is reported the same way.
     * Public for unit tests.
     */
    public static boolean isCookieFailure(String stderr) {
        if (stderr == null || stderr.isBlank()) {
            return false;
        }
        String lower = stderr.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("failed to decrypt")
                || lower.contains("could not decrypt cookies")
                || lower.contains("decrypting cookie failed")
                || lower.contains("does not look like a netscape format cookies file")) {
            return true;
        }
        if (lower.contains("cookie")) {
            return lower.contains("could not copy")
                    || lower.contains("unable to copy")
                    || lower.contains("failed to copy")
                    || lower.contains("could not read")
                    || lower.contains("failed to read")
                    || lower.contains("could not open")
                    || lower.contains("failed to open")
                    || lower.contains("cookie database")
                    || lower.contains("permission denied")
                    || lower.contains("database is locked")
                    || lower.contains("issues/7271");
        }
        return false;
    }

    /**
     * Turns yt-dlp stderr into a short message that tells the user what to do.
     * Public for unit tests.
     */
    public static String describeFailure(String stderr, int exitCode) {
        String compact = stderr == null ? "" : stderr.replace('\r', ' ').replaceAll(" {2,}", " ").trim();
        String lower = compact.toLowerCase(java.util.Locale.ROOT);
        if (isCookieFailure(compact)) {
            return "yt-dlp could not read the configured cookies. Set Cookies to Off in Settings, or use a "
                    + "cookies.txt file with valid browser cookies. If the video then asks for a sign-in check, "
                    + "update yt-dlp and try again.";
        }
        if (lower.contains("confirm you") && lower.contains("not a bot") || lower.contains("sign in to confirm")) {
            return "YouTube asked yt-dlp for a sign-in check (bot check). Sign in to YouTube in your browser, "
                    + "then set Cookies from browser in Settings and update yt-dlp.";
        }
        if (lower.contains("private video")) {
            return "This video is private. yt-dlp cannot open it without an account that has access.";
        }
        if (lower.contains("video unavailable")) {
            return "YouTube says this video is unavailable. Open it with the browser button instead.";
        }
        if (compact.isBlank()) {
            return "yt-dlp exited with code " + exitCode + ".";
        }
        return tail(compact, 420);
    }

    /**
     * Runs yt-dlp. Call from a worker thread, never from the render thread.
     */
    public static ResolvedStream resolve(String ytDlpPath, YouTubeClient.SearchResult item, int maxHeight, String cookiesBrowser) {
        return resolve(ytDlpPath, item, maxHeight, cookiesBrowser, "");
    }

    /**
     * Runs yt-dlp with an optional cookies file. Call from a worker thread, never from the render thread.
     */
    public static ResolvedStream resolve(
            String ytDlpPath, YouTubeClient.SearchResult item, int maxHeight, String cookiesBrowser, String cookiesFile) {
        String executable = ytDlpPath == null || ytDlpPath.isBlank() ? "yt-dlp" : ytDlpPath.trim();
        Run run = runCommand(buildCommand(executable, item.watchUrl(), maxHeight, cookiesBrowser, cookiesFile), executable);

        if (run.exitCode() != 0 && wantsCookies(cookiesBrowser, cookiesFile) && isCookieFailure(run.stderr())) {
            // Browser cookie stores can be locked or encrypted (yt-dlp issue 7271), and a bad
            // cookies.txt file fails the same way. Public videos still resolve without cookies.
            TubeOverlayClient.LOGGER.warn("yt-dlp could not use the configured cookies for {}. "
                    + "Retrying without cookies.", item.videoId());
            Run retry = runCommand(buildCommand(executable, item.watchUrl(), maxHeight, "", ""), executable);
            if (retry.exitCode() == 0) {
                return parseResolved(retry.stdout(), item.title());
            }
            throw new YtDlpException("The configured cookies could not be used, and the retry without cookies failed: "
                    + describeFailure(retry.stderr(), retry.exitCode()));
        }
        if (run.exitCode() != 0) {
            throw new YtDlpException("yt-dlp could not resolve this video: "
                    + describeFailure(run.stderr(), run.exitCode()));
        }
        return parseResolved(run.stdout(), item.title());
    }

    private static ResolvedStream parseResolved(String stdout, String fallbackTitle) {
        try {
            return parseJson(stdout, fallbackTitle);
        } catch (YtDlpException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new YtDlpException("yt-dlp returned unexpected output.", e);
        }
    }

    private record Run(int exitCode, String stdout, String stderr) {
    }

    private static Run runCommand(List<String> command, String executable) {
        Process process;
        try {
            process = new ProcessBuilder(command).start();
        } catch (IOException e) {
            throw new YtDlpException("yt-dlp was not found at '" + executable + "'. Install yt-dlp or update its path in Settings.", e);
        }

        FutureTask<byte[]> stdoutTask = new FutureTask<>(() -> process.getInputStream().readAllBytes());
        FutureTask<byte[]> stderrTask = new FutureTask<>(() -> process.getErrorStream().readAllBytes());
        Thread.ofVirtual().name("tubeoverlay-ytdlp-out").start(stdoutTask);
        Thread.ofVirtual().name("tubeoverlay-ytdlp-err").start(stderrTask);

        boolean finished;
        try {
            finished = process.waitFor(75, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            process.destroyForcibly();
            throw new YtDlpException("Video lookup was interrupted.", e);
        }
        if (!finished) {
            process.destroyForcibly();
            throw new YtDlpException("yt-dlp timed out while resolving this video.");
        }

        String stdout;
        String stderr;
        try {
            stdout = new String(stdoutTask.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8);
            stderr = new String(stderrTask.get(5, TimeUnit.SECONDS), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            process.destroyForcibly();
            throw new YtDlpException("Could not read yt-dlp output.", e);
        }

        return new Run(process.exitValue(), stdout, stderr);
    }

    /**
     * Parses the JSON emitted by "yt-dlp -J". Public for unit tests.
     */
    public static ResolvedStream parseJson(String json, String fallbackTitle) {
        JsonElement parsed = JsonParser.parseString(json);
        if (parsed == null || !parsed.isJsonObject()) {
            throw new YtDlpException("yt-dlp returned an empty response.");
        }
        JsonObject root = parsed.getAsJsonObject();
        String title = string(root, "title");
        if (title.isBlank()) {
            title = fallbackTitle == null ? "" : fallbackTitle;
        }
        long durationMs = Math.max(0L, Math.round(number(root, "duration") * 1000.0));
        Map<String, String> rootHeaders = parseHeaders(object(root, "http_headers"));

        String videoUrl = "";
        String audioUrl = "";
        String combinedUrl = "";
        int videoWidth = 0;
        int videoHeight = 0;
        int combinedWidth = 0;
        int combinedHeight = 0;
        Map<String, String> videoHeaders = Map.of();
        Map<String, String> audioHeaders = Map.of();
        Map<String, String> combinedHeaders = Map.of();
        int rootWidth = positiveInt(root, "width");
        int rootHeight = positiveInt(root, "height");

        JsonArray requested = array(root, "requested_formats");
        for (JsonElement element : requested) {
            if (!element.isJsonObject()) {
                continue;
            }
            JsonObject format = element.getAsJsonObject();
            String url = validUrl(string(format, "url"));
            if (url.isBlank()) {
                continue;
            }
            String vcodec = string(format, "vcodec");
            String acodec = string(format, "acodec");
            boolean hasVideo = !vcodec.isBlank() && !"none".equalsIgnoreCase(vcodec);
            boolean hasAudio = !acodec.isBlank() && !"none".equalsIgnoreCase(acodec);
            int width = positiveInt(format, "width");
            int height = positiveInt(format, "height");
            // yt-dlp puts the headers the CDN expects on each requested format. Older
            // versions used a top-level http_headers object, so merge that in as a fallback.
            Map<String, String> headers = new LinkedHashMap<>(rootHeaders);
            headers.putAll(parseHeaders(object(format, "http_headers")));
            Map<String, String> frozenHeaders = Map.copyOf(headers);
            if (hasVideo && hasAudio && combinedUrl.isBlank()) {
                combinedUrl = url;
                combinedWidth = width > 0 ? width : rootWidth;
                combinedHeight = height > 0 ? height : rootHeight;
                combinedHeaders = frozenHeaders;
            } else if (hasVideo && !hasAudio && videoUrl.isBlank()) {
                videoUrl = url;
                videoWidth = width > 0 ? width : rootWidth;
                videoHeight = height > 0 ? height : rootHeight;
                videoHeaders = frozenHeaders;
            } else if (!hasVideo && hasAudio && audioUrl.isBlank()) {
                audioUrl = url;
                audioHeaders = frozenHeaders;
            }
        }

        if (!combinedUrl.isBlank()) {
            if (videoUrl.isBlank()) {
                videoUrl = combinedUrl;
                videoWidth = combinedWidth;
                videoHeight = combinedHeight;
                videoHeaders = combinedHeaders;
            }
            if (audioUrl.isBlank()) {
                audioUrl = combinedUrl;
                audioHeaders = combinedHeaders;
            }
        }

        String topUrl = validUrl(string(root, "url"));
        if (!topUrl.isBlank()) {
            String vcodec = string(root, "vcodec");
            String acodec = string(root, "acodec");
            boolean hasVideo = vcodec.isBlank() || !"none".equalsIgnoreCase(vcodec);
            boolean hasAudio = acodec.isBlank() || !"none".equalsIgnoreCase(acodec);
            if (hasVideo && videoUrl.isBlank()) {
                videoUrl = topUrl;
                videoWidth = rootWidth;
                videoHeight = rootHeight;
                videoHeaders = rootHeaders;
            }
            if (hasAudio && audioUrl.isBlank()) {
                audioUrl = topUrl;
                audioHeaders = rootHeaders;
            }
        }

        if (audioUrl.isBlank()) {
            throw new YtDlpException("yt-dlp did not return a playable audio stream for this video.");
        }
        String userAgent = DEFAULT_USER_AGENT;
        String headerAgent = !videoUrl.isBlank()
                ? headerValue(videoHeaders, "User-Agent")
                : headerValue(audioHeaders, "User-Agent");
        if (headerAgent.isBlank()) {
            headerAgent = headerValue(audioHeaders, "User-Agent");
        }
        if (headerAgent.isBlank()) {
            headerAgent = headerValue(rootHeaders, "User-Agent");
        }
        if (!headerAgent.isBlank()) {
            userAgent = headerAgent;
        }
        return new ResolvedStream(
                title,
                durationMs,
                videoUrl.isBlank() ? null : videoUrl,
                audioUrl,
                userAgent,
                videoUrl.isBlank() ? 0 : videoWidth,
                videoUrl.isBlank() ? 0 : videoHeight,
                videoUrl.isBlank() ? Map.of() : videoHeaders,
                audioHeaders
        );
    }

    /**
     * Copies the usable entries of a yt-dlp http_headers object. Header names are limited to
     * token characters and values are stripped of line breaks, so the result can be passed to
     * FFmpeg as a CRLF separated header block.
     */
    private static Map<String, String> parseHeaders(JsonObject headers) {
        Map<String, String> result = new LinkedHashMap<>();
        if (headers == null) {
            return result;
        }
        for (Map.Entry<String, JsonElement> entry : headers.entrySet()) {
            String name = entry.getKey() == null ? "" : entry.getKey().trim();
            if (!isValidHeaderName(name)) {
                continue;
            }
            JsonElement valueElement = entry.getValue();
            if (valueElement == null || !valueElement.isJsonPrimitive()) {
                continue;
            }
            String value;
            try {
                value = valueElement.getAsString();
            } catch (RuntimeException e) {
                continue;
            }
            if (value == null) {
                continue;
            }
            value = value.replace("\r", "").replace("\n", "").trim();
            if (value.isEmpty()) {
                continue;
            }
            if (value.length() > 4_096) {
                value = value.substring(0, 4_096);
            }
            // Hop-by-hop headers are controlled by the HTTP client, not by yt-dlp.
            String lower = name.toLowerCase(Locale.ROOT);
            if (lower.equals("host") || lower.equals("content-length") || lower.equals("connection")) {
                continue;
            }
            result.put(name, value);
        }
        return result;
    }

    private static boolean isValidHeaderName(String name) {
        if (name.isEmpty() || name.length() > 128) {
            return false;
        }
        for (int i = 0; i < name.length(); i++) {
            char c = name.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '-' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    private static String headerValue(Map<String, String> headers, String name) {
        if (headers == null) {
            return "";
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey() != null && entry.getKey().equalsIgnoreCase(name)
                    && entry.getValue() != null) {
                return entry.getValue();
            }
        }
        return "";
    }

    private static int positiveInt(JsonObject parent, String member) {
        double value = number(parent, member);
        if (value <= 0.0) {
            return 0;
        }
        return (int) Math.round(value);
    }

    private static String validUrl(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            return trimmed;
        }
        return "";
    }

    private static String tail(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        String singleLine = text.replace('\r', ' ').replace('\n', ' ').replaceAll(" {2,}", " ").trim();
        if (singleLine.length() <= maxLength) {
            return singleLine;
        }
        return "..." + singleLine.substring(singleLine.length() - maxLength + 3);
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

    static String describeMissingExecutable(String executable) {
        String name = executable;
        try {
            name = Path.of(executable).getFileName().toString();
        } catch (RuntimeException ignored) {
            // Keep the original string.
        }
        return name;
    }
}
