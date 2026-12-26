package dev.tubeoverlay.oauth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import dev.tubeoverlay.config.TubeOverlayConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Google OAuth 2.0 for installed applications: loopback redirect, PKCE (S256),
 * offline access and refresh tokens. Tokens are stored locally in the config folder.
 */
public final class OAuthManager implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("tubeoverlay");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private static final String AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth";
    private static final String TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token";
    private static final String REVOKE_ENDPOINT = "https://oauth2.googleapis.com/revoke";
    private static final String SCOPE = "https://www.googleapis.com/auth/youtube.readonly";
    private static final Duration SIGN_IN_TIMEOUT = Duration.ofMinutes(5);

    private static final int HTML_OK = 200;
    private static final int HTML_BAD_REQUEST = 400;
    private static final int HTML_NOT_FOUND = 404;
    private static final int HTML_ERROR = 500;

    public enum State {
        NOT_CONFIGURED,
        SIGNED_OUT,
        AWAITING_BROWSER,
        EXCHANGING,
        SIGNED_IN,
        ERROR
    }

    public record Status(State state, String message) {
        public boolean busy() {
            return state == State.AWAITING_BROWSER || state == State.EXCHANGING;
        }
    }

    public static final class OAuthException extends RuntimeException {
        private final String errorCode;

        public OAuthException(String message) {
            this(message, "");
        }

        public OAuthException(String message, Throwable cause) {
            super(message, cause);
            this.errorCode = "";
        }

        public OAuthException(String message, String errorCode) {
            super(message);
            this.errorCode = errorCode == null ? "" : errorCode;
        }

        public String errorCode() {
            return errorCode;
        }
    }

    private record Credentials(String clientId, String clientSecret) {
    }

    private final TubeOverlayConfig config;
    private final Path tokenPath;
    private final Consumer<URI> browserOpener;
    private final Executor executor;
    private final ScheduledExecutorService scheduler;
    private final HttpClient http;
    private final Object lock = new Object();
    private final Object refreshLock = new Object();

    private volatile State state = State.NOT_CONFIGURED;
    private volatile String message = "";
    private volatile OAuthTokenSet tokens;

    private HttpServer activeServer;
    private ScheduledFuture<?> timeoutTask;
    private long flowCounter;
    private long currentFlow;

    public OAuthManager(TubeOverlayConfig config, Path tokenPath, Executor executor, Consumer<URI> browserOpener) {
        this.config = config;
        this.tokenPath = tokenPath;
        this.executor = executor;
        this.browserOpener = browserOpener;
        this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "tubeoverlay-oauth-timeout");
            thread.setDaemon(true);
            return thread;
        });
        this.http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        loadTokens();
        synchronized (lock) {
            if (!config.hasOAuthCredentials()) {
                state = State.NOT_CONFIGURED;
                message = "Add a YouTube API key, or a Google OAuth Desktop client ID, in Settings.";
            } else if (tokens != null) {
                state = State.SIGNED_IN;
                message = "Signed in.";
            } else {
                state = State.SIGNED_OUT;
                message = "Sign in with Google to search YouTube.";
            }
        }
    }

    public boolean hasCredentials() {
        return config.hasOAuthCredentials();
    }

    public boolean hasSession() {
        return tokens != null;
    }

    public Status status() {
        return new Status(state, message);
    }

    /**
     * Starts the browser authorization flow. Must be called from the client thread.
     */
    public void startSignIn() {
        HttpServer server;
        String redirectUri;
        String stateParam;
        String verifier;
        String authorizationUrl;
        long myFlow;

        synchronized (lock) {
            if (state == State.AWAITING_BROWSER || state == State.EXCHANGING) {
                return;
            }
            if (!config.hasOAuthCredentials()) {
                state = State.NOT_CONFIGURED;
                message = "Add a YouTube API key, or a Google OAuth Desktop client ID, in Settings.";
                return;
            }
            Credentials credentials = new Credentials(config.googleClientId, config.googleClientSecret);
            cancelTimeoutLocked();
            HttpServer previous = activeServer;
            activeServer = null;
            if (previous != null) {
                stopServerAsync(previous);
            }

            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
                int port = server.getAddress().getPort();
                redirectUri = "http://127.0.0.1:" + port + "/callback";
                stateParam = Pkce.createState();
                verifier = Pkce.createVerifier();
                authorizationUrl = buildAuthorizationUrl(credentials, redirectUri, stateParam, Pkce.challenge(verifier));
            } catch (Exception e) {
                state = State.ERROR;
                message = "Could not start local sign-in listener: " + shortMessage(e);
                return;
            }

            myFlow = ++flowCounter;
            currentFlow = myFlow;
            activeServer = server;
            server.createContext("/callback", new CallbackHandler(myFlow, server, stateParam, redirectUri, verifier, credentials));
            server.setExecutor(executor);
            timeoutTask = scheduler.schedule(() -> onTimeout(myFlow), SIGN_IN_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            state = State.AWAITING_BROWSER;
            message = "Complete sign-in in your browser.";
        }

        try {
            server.start();
            browserOpener.accept(URI.create(authorizationUrl));
        } catch (Exception e) {
            synchronized (lock) {
                if (currentFlow == myFlow) {
                    failFlowLocked("Could not open your browser: " + shortMessage(e));
                }
            }
        }
    }

    /**
     * Cancels an in-progress sign-in. A previously stored session is kept.
     */
    public void cancelSignIn() {
        HttpServer server = null;
        synchronized (lock) {
            if (state == State.AWAITING_BROWSER || state == State.EXCHANGING) {
                currentFlow = ++flowCounter;
                cancelTimeoutLocked();
                server = activeServer;
                activeServer = null;
                state = tokens != null ? State.SIGNED_IN : (config.hasOAuthCredentials() ? State.SIGNED_OUT : State.NOT_CONFIGURED);
                message = "Sign-in cancelled.";
            }
        }
        if (server != null) {
            stopServerAsync(server);
        }
    }

    /**
     * Called by the settings screen when the client ID or secret changes.
     */
    public void credentialsChanged() {
        HttpServer server = null;
        String refreshToRevoke = "";
        synchronized (lock) {
            currentFlow = ++flowCounter;
            cancelTimeoutLocked();
            server = activeServer;
            activeServer = null;
            if (tokens != null) {
                refreshToRevoke = tokens.refreshToken;
                tokens = null;
                deleteTokensLocked();
            }
            if (config.hasOAuthCredentials()) {
                state = State.SIGNED_OUT;
                message = "Credentials saved. Sign in to continue.";
            } else {
                state = State.NOT_CONFIGURED;
                message = "Add a YouTube API key, or a Google OAuth Desktop client ID, in Settings.";
            }
        }
        if (server != null) {
            stopServerAsync(server);
        }
        if (!refreshToRevoke.isBlank()) {
            revokeAsync(refreshToRevoke);
        }
    }

    public void signOut() {
        HttpServer server = null;
        String refreshToRevoke = "";
        synchronized (lock) {
            currentFlow = ++flowCounter;
            cancelTimeoutLocked();
            server = activeServer;
            activeServer = null;
            if (tokens != null) {
                refreshToRevoke = tokens.refreshToken;
            }
            tokens = null;
            deleteTokensLocked();
            state = config.hasOAuthCredentials() ? State.SIGNED_OUT : State.NOT_CONFIGURED;
            message = config.hasOAuthCredentials() ? "Signed out." : "Add a YouTube API key, or a Google OAuth Desktop client ID, in Settings.";
        }
        if (server != null) {
            stopServerAsync(server);
        }
        if (!refreshToRevoke.isBlank()) {
            revokeAsync(refreshToRevoke);
        }
    }

    /**
     * Returns a valid access token, refreshing it on a worker thread if needed.
     *
     * @param forceRefresh true after a 401 response
     */
    public CompletableFuture<String> getAccessToken(boolean forceRefresh) {
        return CompletableFuture.supplyAsync(() -> {
            synchronized (refreshLock) {
                OAuthTokenSet current = tokens;
                if (current == null) {
                    throw new OAuthException("Not signed in.", "not_signed_in");
                }
                long now = System.currentTimeMillis();
                if (!forceRefresh && current.isAccessTokenFresh(now)) {
                    return current.accessToken;
                }
                if (!config.hasOAuthCredentials()) {
                    throw new OAuthException("Google OAuth credentials are missing. Add them in Settings.", "not_configured");
                }
                if (!current.hasRefreshToken()) {
                    OAuthException expired = new OAuthException("Your session expired. Sign in again.", "no_refresh_token");
                    clearSessionIfCurrent(current, "Your session expired. Sign in again.");
                    throw expired;
                }

                Map<String, String> form = new LinkedHashMap<>(tokenFields(config.googleClientId, config.googleClientSecret));
                form.put("refresh_token", current.refreshToken);
                form.put("grant_type", "refresh_token");

                try {
                    OAuthTokenSet updated = requestToken(form).withRefreshTokenFrom(current);
                    synchronized (lock) {
                        if (tokens == current) {
                            tokens = updated;
                            saveTokensLocked();
                            state = State.SIGNED_IN;
                            message = "Signed in.";
                        }
                    }
                    return updated.accessToken;
                } catch (OAuthException e) {
                    String code = e.errorCode();
                    if ("invalid_grant".equals(code) || "unauthorized_client".equals(code) || "invalid_client".equals(code)) {
                        clearSessionIfCurrent(current, "Your session expired. Sign in again.");
                    }
                    throw e;
                }
            }
        }, executor);
    }

    private void clearSessionIfCurrent(OAuthTokenSet expected, String newMessage) {
        synchronized (lock) {
            if (tokens == expected) {
                tokens = null;
                deleteTokensLocked();
                state = config.hasOAuthCredentials() ? State.SIGNED_OUT : State.NOT_CONFIGURED;
                message = newMessage;
            }
        }
    }

    private void onTimeout(long myFlow) {
        HttpServer server = null;
        synchronized (lock) {
            if (currentFlow == myFlow && state == State.AWAITING_BROWSER) {
                currentFlow = ++flowCounter;
                server = activeServer;
                activeServer = null;
                state = configuredOrSessionState();
                message = "Sign-in timed out. Try again.";
            }
        }
        if (server != null) {
            stopServerAsync(server);
        }
    }

    private void finishAuthorization(long myFlow, HttpServer server, Credentials credentials, String code, String verifier, String redirectUri) {
        try {
            Map<String, String> form = new LinkedHashMap<>(tokenFields(credentials.clientId(), credentials.clientSecret()));
            form.put("code", code);
            form.put("code_verifier", verifier);
            form.put("redirect_uri", redirectUri);
            form.put("grant_type", "authorization_code");

            OAuthTokenSet issued = requestToken(form);
            synchronized (lock) {
                if (currentFlow == myFlow) {
                    tokens = issued.withRefreshTokenFrom(tokens);
                    saveTokensLocked();
                    state = State.SIGNED_IN;
                    message = "Signed in.";
                    if (activeServer == server) {
                        activeServer = null;
                    }
                }
            }
        } catch (OAuthException e) {
            synchronized (lock) {
                if (currentFlow == myFlow) {
                    failFlowLocked(e.getMessage());
                    if (activeServer == server) {
                        activeServer = null;
                    }
                }
            }
        } catch (Exception e) {
            synchronized (lock) {
                if (currentFlow == myFlow) {
                    failFlowLocked("Sign-in failed: " + shortMessage(e));
                    if (activeServer == server) {
                        activeServer = null;
                    }
                }
            }
        } finally {
            stopServerNow(server);
        }
    }

    /**
     * Builds the client fields for a token request. Google no longer gives a client secret to
     * new Desktop app clients, so the secret is sent only when one is saved.
     * Package-private for tests.
     */
    static Map<String, String> tokenFields(String clientId, String clientSecret) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("client_id", clientId == null ? "" : clientId);
        if (clientSecret != null && !clientSecret.isBlank()) {
            fields.put("client_secret", clientSecret);
        }
        return fields;
    }

    private OAuthTokenSet requestToken(Map<String, String> form) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(TOKEN_ENDPOINT))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(encodeForm(form), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OAuthException("Sign-in was interrupted.", e);
        } catch (IOException e) {
            throw new OAuthException("Could not reach Google sign-in. Check your connection.", e);
        }

        JsonObject json = parseJsonObject(response.body());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            String error = jsonString(json, "error");
            String description = jsonString(json, "error_description");
            if (error.isBlank()) {
                error = "http_" + response.statusCode();
            }
            String text = "Google sign-in failed: " + error;
            if (!description.isBlank()) {
                text += " (" + description + ")";
            }
            if (description.toLowerCase(java.util.Locale.ROOT).contains("client_secret")) {
                text += " This client has no secret. Use a YouTube API key in Settings instead, or add the client secret.";
            }
            throw new OAuthException(text, error);
        }
        if (json == null) {
            throw new OAuthException("Google sign-in returned an empty response.", "empty_response");
        }
        String accessToken = jsonString(json, "access_token");
        if (accessToken.isBlank()) {
            throw new OAuthException("Google sign-in did not return an access token.", "missing_access_token");
        }
        String refreshToken = jsonString(json, "refresh_token");
        String tokenType = jsonString(json, "token_type");
        String scope = jsonString(json, "scope");
        long expiresInSeconds = 3600L;
        if (json.has("expires_in") && json.get("expires_in").isJsonPrimitive()) {
            try {
                expiresInSeconds = json.get("expires_in").getAsLong();
            } catch (RuntimeException ignored) {
                expiresInSeconds = 3600L;
            }
        }
        long expiresAt = System.currentTimeMillis() + Math.max(60L, expiresInSeconds) * 1000L;
        return new OAuthTokenSet(accessToken, refreshToken, tokenType, scope, expiresAt);
    }

    private void revokeAsync(String token) {
        try {
            Map<String, String> form = new LinkedHashMap<>();
            form.put("token", token);
            HttpRequest request = HttpRequest.newBuilder(URI.create(REVOKE_ENDPOINT))
                    .timeout(Duration.ofSeconds(15))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(encodeForm(form), StandardCharsets.UTF_8))
                    .build();
            http.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .orTimeout(20, TimeUnit.SECONDS)
                    .exceptionally(error -> {
                        LOGGER.debug("Token revocation request failed: {}", error.toString());
                        return null;
                    });
        } catch (RuntimeException e) {
            LOGGER.debug("Could not schedule token revocation", e);
        }
    }

    private String buildAuthorizationUrl(Credentials credentials, String redirectUri, String stateParam, String codeChallenge) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("client_id", credentials.clientId());
        params.put("redirect_uri", redirectUri);
        params.put("response_type", "code");
        params.put("scope", SCOPE);
        params.put("access_type", "offline");
        params.put("prompt", "consent");
        params.put("include_granted_scopes", "true");
        params.put("state", stateParam);
        params.put("code_challenge", codeChallenge);
        params.put("code_challenge_method", "S256");
        return AUTH_ENDPOINT + "?" + encodeForm(params);
    }

    private State configuredOrSessionState() {
        if (tokens != null) {
            return State.SIGNED_IN;
        }
        return config.hasOAuthCredentials() ? State.SIGNED_OUT : State.NOT_CONFIGURED;
    }

    private void failFlowLocked(String text) {
        cancelTimeoutLocked();
        state = State.ERROR;
        message = text == null || text.isBlank() ? "Sign-in failed." : text;
        HttpServer server = activeServer;
        activeServer = null;
        if (server != null) {
            stopServerAsync(server);
        }
    }

    private void cancelTimeoutLocked() {
        if (timeoutTask != null) {
            timeoutTask.cancel(false);
            timeoutTask = null;
        }
    }

    private void stopServerAsync(HttpServer server) {
        try {
            executor.execute(() -> stopServerNow(server));
        } catch (RuntimeException e) {
            LOGGER.debug("Could not schedule local sign-in server shutdown", e);
        }
    }

    private static void stopServerNow(HttpServer server) {
        try {
            server.stop(0);
        } catch (RuntimeException ignored) {
            // The listener may already be stopped.
        }
    }

    private void loadTokens() {
        if (!Files.isRegularFile(tokenPath)) {
            return;
        }
        try (Reader reader = Files.newBufferedReader(tokenPath, StandardCharsets.UTF_8)) {
            OAuthTokenSet loaded = GSON.fromJson(reader, OAuthTokenSet.class);
            if (loaded != null && loaded.hasRefreshToken()) {
                tokens = loaded;
            } else if (loaded != null && loaded.isAccessTokenFresh(System.currentTimeMillis())) {
                tokens = loaded;
            } else {
                tokens = null;
            }
        } catch (Exception e) {
            LOGGER.warn("Could not read stored OAuth tokens. Sign in again.", e);
            tokens = null;
        }
    }

    private void saveTokensLocked() {
        if (tokens == null) {
            deleteTokensLocked();
            return;
        }
        Path temp = tokenPath.resolveSibling(tokenPath.getFileName() + ".tmp");
        try {
            Files.createDirectories(tokenPath.getParent());
            try (Writer writer = Files.newBufferedWriter(temp, StandardCharsets.UTF_8)) {
                GSON.toJson(tokens, writer);
            }
            restrictPermissions(temp);
            try {
                Files.move(temp, tokenPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicFailure) {
                Files.move(temp, tokenPath, StandardCopyOption.REPLACE_EXISTING);
            }
            restrictPermissions(tokenPath);
        } catch (IOException e) {
            LOGGER.warn("Could not save OAuth tokens to {}", tokenPath, e);
        }
    }

    private void deleteTokensLocked() {
        try {
            Files.deleteIfExists(tokenPath);
            Files.deleteIfExists(tokenPath.resolveSibling(tokenPath.getFileName() + ".tmp"));
        } catch (IOException e) {
            LOGGER.warn("Could not delete stored OAuth tokens at {}", tokenPath, e);
        }
    }

    private static void restrictPermissions(Path path) {
        try {
            Set<PosixFilePermission> permissions = PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(path, permissions);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Windows and non-POSIX file systems do not support POSIX permissions.
        }
    }

    private static JsonObject parseJsonObject(String text) {
        try {
            JsonElement element = JsonParser.parseString(text);
            return element != null && element.isJsonObject() ? element.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static String jsonString(JsonObject json, String member) {
        if (json == null || !json.has(member)) {
            return "";
        }
        JsonElement element = json.get(member);
        if (element == null || !element.isJsonPrimitive()) {
            return "";
        }
        try {
            return element.getAsString();
        } catch (RuntimeException e) {
            return "";
        }
    }

    private static String encodeForm(Map<String, String> params) {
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

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> params = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return params;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int split = pair.indexOf('=');
            String key = split >= 0 ? pair.substring(0, split) : pair;
            String value = split >= 0 ? pair.substring(split + 1) : "";
            try {
                params.put(URLDecoder.decode(key, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
            } catch (IllegalArgumentException ignored) {
                // Ignore malformed query components.
            }
        }
        return params;
    }

    private static String shortMessage(Throwable error) {
        String text = error.getMessage();
        if (text == null || text.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return text.length() > 240 ? text.substring(0, 240) + "..." : text;
    }

    private static String htmlEscape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
    }

    private static String page(String title, String heading, String body, boolean success) {
        String accent = success ? "#4caf50" : "#d9534f";
        return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
                + "<title>" + htmlEscape(title) + "</title><style>"
                + "body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#161616;color:#e8e8e8;font-family:system-ui,Segoe UI,Arial,sans-serif}"
                + "main{max-width:520px;margin:24px;padding:28px 32px;background:#222;border:2px solid #444;border-top:4px solid " + accent + ";border-radius:4px;box-shadow:0 12px 40px rgba(0,0,0,.45)}"
                + "h1{margin:0 0 12px;font-size:22px;color:#fff}p{margin:0;line-height:1.55;color:#cfcfcf}"
                + "</style></head><body><main><h1>" + htmlEscape(heading) + "</h1><p>" + htmlEscape(body) + "</p></main></body></html>";
    }

    @Override
    public void close() {
        HttpServer server;
        synchronized (lock) {
            currentFlow = ++flowCounter;
            cancelTimeoutLocked();
            server = activeServer;
            activeServer = null;
        }
        if (server != null) {
            stopServerNow(server);
        }
        scheduler.shutdownNow();
    }

    private final class CallbackHandler implements com.sun.net.httpserver.HttpHandler {
        private final long myFlow;
        private final HttpServer server;
        private final String expectedState;
        private final String redirectUri;
        private final String verifier;
        private final Credentials credentials;

        private CallbackHandler(long myFlow, HttpServer server, String expectedState, String redirectUri, String verifier, Credentials credentials) {
            this.myFlow = myFlow;
            this.server = server;
            this.expectedState = expectedState;
            this.redirectUri = redirectUri;
            this.verifier = verifier;
            this.credentials = credentials;
        }

        @Override
        public void handle(HttpExchange exchange) throws IOException {
            try {
                if (!"/callback".equals(exchange.getRequestURI().getPath())) {
                    respond(exchange, HTML_NOT_FOUND, page("TubeOverlay", "Not found", "This is not the TubeOverlay sign-in callback.", false));
                    return;
                }
                Map<String, String> query = parseQuery(exchange.getRequestURI().getRawQuery());
                String returnedState = query.getOrDefault("state", "");
                if (!expectedState.equals(returnedState)) {
                    respond(exchange, HTML_BAD_REQUEST, page("TubeOverlay", "Sign-in could not be verified",
                            "The sign-in response did not match this request. Return to Minecraft and try again.", false));
                    return;
                }

                String error = query.get("error");
                if (error != null && !error.isBlank()) {
                    String description = query.getOrDefault("error_description", "");
                    String text = "Sign-in failed: " + error;
                    if (!description.isBlank()) {
                        text += " (" + description + ")";
                    }
                    synchronized (lock) {
                        if (currentFlow == myFlow) {
                            failFlowLocked(text);
                        }
                    }
                    respond(exchange, HTML_BAD_REQUEST, page("TubeOverlay", "Sign-in was not completed",
                            "You can close this tab and return to Minecraft.", false));
                    return;
                }

                String code = query.getOrDefault("code", "");
                if (code.isBlank()) {
                    synchronized (lock) {
                        if (currentFlow == myFlow) {
                            failFlowLocked("Sign-in response did not include an authorization code.");
                        }
                    }
                    respond(exchange, HTML_BAD_REQUEST, page("TubeOverlay", "Sign-in was not completed",
                            "No authorization code was returned. Return to Minecraft and try again.", false));
                    return;
                }

                boolean accepted;
                synchronized (lock) {
                    accepted = currentFlow == myFlow && state == State.AWAITING_BROWSER;
                    if (accepted) {
                        state = State.EXCHANGING;
                        message = "Finishing sign-in...";
                        cancelTimeoutLocked();
                    }
                }
                if (!accepted) {
                    respond(exchange, HTML_BAD_REQUEST, page("TubeOverlay", "Sign-in is no longer active",
                            "Return to Minecraft and start sign-in again.", false));
                    return;
                }

                respond(exchange, HTML_OK, page("TubeOverlay", "Sign-in received",
                        "You can close this tab and return to Minecraft to finish signing in.", true));
                try {
                    executor.execute(() -> finishAuthorization(myFlow, server, credentials, code, verifier, redirectUri));
                } catch (RuntimeException e) {
                    synchronized (lock) {
                        if (currentFlow == myFlow) {
                            failFlowLocked("Sign-in failed: " + shortMessage(e));
                        }
                    }
                    stopServerAsync(server);
                }
            } catch (RuntimeException e) {
                LOGGER.debug("Unexpected OAuth callback error", e);
                try {
                    respond(exchange, HTML_ERROR, page("TubeOverlay", "Sign-in error",
                            "Return to Minecraft and check the sign-in status.", false));
                } catch (IOException ignored) {
                    // The browser may have closed the connection.
                }
            }
        }

        private void respond(HttpExchange exchange, int status, String html) throws IOException {
            byte[] bytes = html.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
