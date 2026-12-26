package dev.tubeoverlay.playback;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.tubeoverlay.TubeOverlayClient;
import dev.tubeoverlay.config.TubeOverlayConfig;
import dev.tubeoverlay.youtube.YouTubeClient;
import net.minecraft.client.Minecraft;
import net.minecraft.sounds.SoundSource;

import java.net.URI;
import java.nio.ByteBuffer;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Owns playback state for both playback paths:
 *
 * 1. Official handoff (default): opens the watch page in the system browser.
 * 2. Experimental direct playback: resolves streams with yt-dlp and decodes
 *    them with FFmpeg through {@link DirectPlaybackSession}.
 *
 * All public methods and {@link #tick()} run on the client thread. Blocking work
 * happens on the supplied worker executor or on the session's virtual threads.
 */
public final class PlaybackManager {
    public enum State {
        IDLE,
        RESOLVING,
        BUFFERING,
        PLAYING,
        PAUSED,
        ENDED,
        ERROR,
        HANDOFF
    }

    public enum Mode {
        NONE,
        BROWSER,
        DIRECT
    }

    private static final Pattern SAFE_VIDEO_ID = Pattern.compile("^[A-Za-z0-9_-]{6,20}$");
    private static final long RESOLVE_TIMEOUT_MS = 90_000L;

    private final Minecraft client;
    private final TubeOverlayConfig config;
    private final Executor workerExecutor;
    private final Consumer<URI> browserOpener;

    private State state = State.IDLE;
    private Mode mode = Mode.NONE;
    private YouTubeClient.SearchResult currentItem;
    private YtDlpResolver.ResolvedStream resolved;
    private DirectPlaybackSession session;
    private long generation;
    private long resolveDeadlineMs;

    private String errorMessage = "";
    private long durationMs;
    private long positionMs;
    private float volume = 1.0f;
    private long lastDiscardLogMs;

    private GpuTexture frameTexture;
    private GpuTextureView frameView;
    private int frameWidth;
    private int frameHeight;
    private ByteBuffer uploadBuffer;
    private boolean frameReadyForSession;

    public PlaybackManager(
            Minecraft client,
            TubeOverlayConfig config,
            Executor workerExecutor,
            Consumer<URI> browserOpener
    ) {
        this.client = client;
        this.config = config;
        this.workerExecutor = workerExecutor;
        this.browserOpener = browserOpener;
        this.volume = computeVolume();
    }

    public State state() {
        return state;
    }

    public Mode mode() {
        return mode;
    }

    public YouTubeClient.SearchResult currentItem() {
        return currentItem;
    }

    public YtDlpResolver.ResolvedStream resolved() {
        return resolved;
    }

    public String errorMessage() {
        return errorMessage == null ? "" : errorMessage;
    }

    public long durationMs() {
        return durationMs;
    }

    public long positionMs() {
        return positionMs;
    }

    public float volume() {
        return volume;
    }

    public int frameWidth() {
        return frameWidth;
    }

    public int frameHeight() {
        return frameHeight;
    }

    public boolean hasActiveItem() {
        return currentItem != null && state != State.IDLE;
    }

    public boolean hasFrame() {
        return frameView != null && frameTexture != null;
    }

    /**
     * Current video texture view for the overlay renderer. May be null.
     */
    public GpuTextureView frameView() {
        return frameView;
    }

    public boolean isFrameReadyForSession() {
        return frameReadyForSession;
    }

    public boolean isBrowserMode() {
        return mode == Mode.BROWSER;
    }

    public boolean isDirectMode() {
        return mode == Mode.DIRECT;
    }

    public boolean isPaused() {
        return state == State.PAUSED;
    }

    public boolean isSeekable() {
        return mode == Mode.DIRECT && resolved != null && state != State.RESOLVING;
    }

    public boolean canToggleAudioOnly() {
        return mode == Mode.DIRECT && resolved != null && state != State.RESOLVING;
    }

    public boolean controlsDirectSession() {
        return mode == Mode.DIRECT && session != null
                && (state == State.PLAYING || state == State.PAUSED || state == State.BUFFERING);
    }

    public boolean isAudioOnly() {
        return config.audioOnly;
    }

    public double progressFraction() {
        if (durationMs <= 0L) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, positionMs / (double) durationMs));
    }

    public String watchUrl() {
        if (currentItem == null) {
            return "";
        }
        return currentItem.watchUrl();
    }

    public String displayTitle() {
        if (resolved != null && resolved.title() != null && !resolved.title().isBlank()) {
            return resolved.title();
        }
        if (currentItem != null) {
            return currentItem.title();
        }
        return "";
    }

    public String displayChannel() {
        return currentItem == null ? "" : currentItem.channelTitle();
    }

    /**
     * Starts playing a selected search result.
     */
    public void play(YouTubeClient.SearchResult item) {
        String videoId = item == null || item.videoId() == null ? "" : item.videoId();
        if (!SAFE_VIDEO_ID.matcher(videoId).matches()) {
            // A result without a usable id must say so instead of leaving the old state in place.
            generation++;
            closeSession();
            releaseTexture();
            frameReadyForSession = false;
            currentItem = null;
            resolved = null;
            positionMs = 0L;
            durationMs = 0L;
            mode = Mode.NONE;
            state = State.ERROR;
            errorMessage = "This result has no usable YouTube video id, so it cannot be opened.";
            return;
        }
        generation++;
        closeSession();
        releaseTexture();
        errorMessage = "";
        currentItem = item;
        resolved = null;
        positionMs = 0L;
        durationMs = Math.max(0L, item.durationSeconds() * 1000L);
        frameReadyForSession = false;

        if (config.experimentalDirectOverlay) {
            beginResolve(item, generation);
        } else {
            beginBrowserHandoff(item);
        }
    }

    private void beginBrowserHandoff(YouTubeClient.SearchResult item) {
        mode = Mode.BROWSER;
        state = State.HANDOFF;
        TubeOverlayClient.LOGGER.info("Opening the watch page in the system browser: {}", item.watchUrl());
        if (!openExternalBrowser(item)) {
            state = State.ERROR;
            errorMessage = "Could not open your browser. Visit " + item.watchUrl() + " manually.";
        } else {
            errorMessage = "";
        }
    }

    private void beginResolve(YouTubeClient.SearchResult item, long myGeneration) {
        mode = Mode.DIRECT;
        state = State.RESOLVING;
        errorMessage = "";
        resolveDeadlineMs = System.currentTimeMillis() + RESOLVE_TIMEOUT_MS;
        String ytDlp = config.ytDlpPath;
        String cookiesBrowser = config.ytDlpCookiesBrowser;
        String cookiesFile = config.ytDlpCookiesFile;
        int maxHeight = config.directMaxHeight;
        String title = item.title();
        workerExecutor.execute(() -> {
            YtDlpResolver.ResolvedStream result = null;
            Throwable failure = null;
            try {
                result = YtDlpResolver.resolve(ytDlp, item, maxHeight, cookiesBrowser, cookiesFile);
            } catch (Throwable t) {
                failure = t;
            }
            YtDlpResolver.ResolvedStream finalResult = result;
            Throwable finalFailure = failure;
            client.execute(() -> onResolved(myGeneration, item, title, maxHeight, finalResult, finalFailure));
        });
    }

    private void onResolved(
            long myGeneration,
            YouTubeClient.SearchResult item,
            String requestedTitle,
            int maxHeight,
            YtDlpResolver.ResolvedStream result,
            Throwable failure
    ) {
        if (myGeneration != generation || currentItem != item || state != State.RESOLVING) {
            return;
        }
        resolveDeadlineMs = 0L;
        if (failure != null) {
            mode = Mode.DIRECT;
            state = State.ERROR;
            String detail = failure.getMessage();
            if (detail == null || detail.isBlank()) {
                detail = failure.getClass().getSimpleName();
            }
            errorMessage = detail;
            TubeOverlayClient.LOGGER.warn("Direct stream resolution failed for {}: {}", item.videoId(), detail);
            return;
        }
        if (result == null) {
            state = State.ERROR;
            errorMessage = "yt-dlp did not return a stream.";
            return;
        }
        resolved = result;
        if (result.durationMs() > 0L) {
            durationMs = result.durationMs();
        } else if (durationMs <= 0L) {
            durationMs = Math.max(0L, item.durationSeconds() * 1000L);
        }
        if (result.title() != null && !result.title().isBlank()) {
            TubeOverlayClient.LOGGER.debug("Direct playback ready for {}", result.title());
        } else {
            TubeOverlayClient.LOGGER.debug("Direct playback ready for {}", requestedTitle);
        }
        startDirectSession(0L, false);
    }

    /**
     * Called once per client tick on the render thread. Uploads at most one video
     * frame and polls playback state. Never performs blocking network or decode work.
     */
    public void tick() {
        volume = computeVolume();
        checkResolveTimeout();
        if (mode != Mode.DIRECT || session == null) {
            return;
        }
        DirectPlaybackSession active = session;
        active.setVolume(volume);

        String sessionError = active.error();
        if (!sessionError.isBlank()) {
            failDirect(sessionError);
            return;
        }
        if (active.isFinished()) {
            finishDirect(active);
            return;
        }
        if (state == State.PAUSED) {
            positionMs = active.positionMs();
            return;
        }

        boolean uploading = config.audioOnly ? false : active.hasVideo();
        if (uploading) {
            byte[] frame = active.pollFrame();
            if (frame != null) {
                try {
                    uploadFrame(frame, active.videoWidth(), active.videoHeight());
                    frameReadyForSession = true;
                    if (state == State.BUFFERING) {
                        state = State.PLAYING;
                    }
                } catch (RuntimeException e) {
                    TubeOverlayClient.LOGGER.warn("Could not upload a video frame", e);
                    active.recycleFrame(frame);
                    failDirect("Video rendering failed: " + shortMessage(e));
                    return;
                }
                active.recycleFrame(frame);
            }
        }

        if (state == State.BUFFERING) {
            if (config.audioOnly) {
                if (active.hasAudioOutput()) {
                    state = State.PLAYING;
                }
            } else if (!frameReadyForSession && active.videoFinished() && active.hasAudioOutput()) {
                // The video pipe produced no frames (for example the stream had no video).
                // Keep the audio going and let the overlay show the audio-only card.
                state = State.PLAYING;
            }
        }

        positionMs = active.positionMs();
        if (durationMs > 0L && positionMs > durationMs) {
            positionMs = durationMs;
        }
    }

    /**
     * A resolve that never answers must not block later clicks, so it becomes an error.
     */
    private void checkResolveTimeout() {
        if (state != State.RESOLVING || resolveDeadlineMs <= 0L) {
            return;
        }
        if (System.currentTimeMillis() < resolveDeadlineMs) {
            return;
        }
        resolveDeadlineMs = 0L;
        generation++;
        String videoId = currentItem == null ? "" : currentItem.videoId();
        state = State.ERROR;
        errorMessage = "yt-dlp did not answer in 90 seconds. Check the yt-dlp path in Settings, then try again.";
        TubeOverlayClient.LOGGER.warn("Direct stream resolution timed out for {}", videoId);
    }

    private void finishDirect(DirectPlaybackSession finishedSession) {
        if (finishedSession != session) {
            return;
        }
        if (durationMs > 0L) {
            positionMs = durationMs;
        } else {
            positionMs = finishedSession.positionMs();
        }
        closeSession();
        releaseTexture();
        frameReadyForSession = false;
        state = State.ENDED;
        errorMessage = "";
    }

    private void failDirect(String message) {
        errorMessage = message == null || message.isBlank() ? "Direct playback failed." : message;
        closeSession();
        releaseTexture();
        frameReadyForSession = false;
        state = State.ERROR;
    }

    /**
     * Starts a new direct session at the given position. Any previous session is closed.
     */
    private void startDirectSession(long targetMs, boolean keepPaused) {
        closeSession();
        releaseTexture();
        frameReadyForSession = false;
        if (resolved == null) {
            state = State.ERROR;
            errorMessage = "This stream has not been resolved yet.";
            return;
        }
        long target = Math.max(0L, targetMs);
        if (durationMs > 0L) {
            target = Math.min(target, Math.max(0L, durationMs - 1_000L));
        }
        positionMs = target;
        mode = Mode.DIRECT;
        errorMessage = "";
        DirectPlaybackSession next = new DirectPlaybackSession(
                config.ffmpegPath,
                resolved,
                config.directMaxHeight,
                config.audioOnly,
                target
        );
        if (keepPaused) {
            next.pause();
        }
        next.setVolume(computeVolume());
        session = next;
        state = keepPaused ? State.PAUSED : State.BUFFERING;
        next.start();
    }

    /**
     * Pauses or resumes direct playback. Browser handoff mode ignores this call.
     */
    public void togglePlayPause() {
        if (mode != Mode.DIRECT) {
            return;
        }
        if (state == State.ENDED) {
            startDirectSession(0L, false);
            return;
        }
        if (state == State.ERROR) {
            if (resolved != null) {
                startDirectSession(positionMs, false);
            }
            return;
        }
        DirectPlaybackSession active = session;
        if (active == null) {
            return;
        }
        if (state == State.PAUSED) {
            active.resume();
            if (frameReadyForSession || config.audioOnly) {
                state = State.PLAYING;
            } else if (!config.audioOnly && active.videoFinished() && active.hasAudioOutput()) {
                state = State.PLAYING;
            } else {
                state = State.BUFFERING;
            }
        } else if (state == State.PLAYING || state == State.BUFFERING) {
            active.pause();
            state = State.PAUSED;
        }
    }

    /**
     * Seeks to a fraction of the duration. Paused playback stays paused.
     */
    public void seekToFraction(double fraction) {
        if (!isSeekable() || durationMs <= 0L) {
            return;
        }
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        long target = Math.round(clamped * durationMs);
        long maximum = Math.max(0L, durationMs - 1_000L);
        target = Math.max(0L, Math.min(target, maximum));
        boolean keepPaused = state == State.PAUSED && session != null;
        startDirectSession(target, keepPaused);
    }

    /**
     * Toggles audio-only mode and restarts the direct session when one is resolved.
     */
    public void toggleAudioOnly() {
        config.audioOnly = !config.audioOnly;
        config.save();
        if (mode == Mode.DIRECT && resolved != null) {
            if (state == State.ENDED) {
                startDirectSession(0L, false);
            } else if (state != State.IDLE && state != State.RESOLVING) {
                startDirectSession(positionMs, state == State.PAUSED && session != null);
            }
        }
    }

    /**
     * Called after settings are saved. Applies changes that affect an active direct session.
     */
    public void onSettingsChanged(boolean audioOnlyChanged, boolean directHeightChanged) {
        if (mode == Mode.DIRECT && !config.experimentalDirectOverlay) {
            if (currentItem != null) {
                openInBrowser();
            } else {
                stopAndClear();
            }
            return;
        }
        if (mode == Mode.DIRECT && resolved != null && (audioOnlyChanged || directHeightChanged)) {
            if (state == State.PLAYING || state == State.PAUSED || state == State.BUFFERING) {
                startDirectSession(positionMs, state == State.PAUSED && session != null);
            }
        }
    }

    /**
     * Stops direct playback and opens the current video on YouTube in the system browser.
     */
    public void openInBrowser() {
        if (currentItem == null) {
            return;
        }
        generation++;
        closeSession();
        releaseTexture();
        frameReadyForSession = false;
        resolved = null;
        positionMs = 0L;
        durationMs = Math.max(0L, currentItem.durationSeconds() * 1000L);
        mode = Mode.BROWSER;
        state = State.HANDOFF;
        errorMessage = "";
        if (!openExternalBrowser(currentItem)) {
            state = State.ERROR;
            errorMessage = "Could not open your browser. Visit " + currentItem.watchUrl() + " manually.";
        }
    }

    private boolean openExternalBrowser(YouTubeClient.SearchResult item) {
        if (item == null || !SAFE_VIDEO_ID.matcher(item.videoId()).matches()) {
            return false;
        }
        try {
            URI uri = URI.create("https://www.youtube.com/watch?v=" + item.videoId());
            browserOpener.accept(uri);
            return true;
        } catch (RuntimeException e) {
            TubeOverlayClient.LOGGER.warn("Could not open the system browser", e);
            return false;
        }
    }

    /**
     * Closes the current video and returns the overlay to its idle state.
     */
    public void stopAndClear() {
        generation++;
        resolveDeadlineMs = 0L;
        closeSession();
        releaseTexture();
        frameReadyForSession = false;
        currentItem = null;
        resolved = null;
        errorMessage = "";
        positionMs = 0L;
        durationMs = 0L;
        state = State.IDLE;
        mode = Mode.NONE;
    }

    /**
     * Releases native resources. Called when the client stops.
     */
    public void shutdown() {
        generation++;
        closeSession();
        releaseTexture();
    }

    private void closeSession() {
        DirectPlaybackSession active = session;
        session = null;
        if (active != null) {
            active.close();
        }
    }

    private void releaseTexture() {
        GpuTextureView view = frameView;
        GpuTexture texture = frameTexture;
        frameView = null;
        frameTexture = null;
        frameWidth = 0;
        frameHeight = 0;
        if (view != null) {
            try {
                view.close();
            } catch (RuntimeException e) {
                TubeOverlayClient.LOGGER.debug("Could not close video texture view", e);
            }
        }
        if (texture != null) {
            try {
                texture.close();
            } catch (RuntimeException e) {
                TubeOverlayClient.LOGGER.debug("Could not close video texture", e);
            }
        }
    }

    private void uploadFrame(byte[] frame, int width, int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Invalid video frame size");
        }
        int needed = width * height * 4;
        if (frame.length < needed) {
            throw new IllegalArgumentException("Video frame buffer is too small");
        }
        if (frameView == null || frameTexture == null || frameWidth != width || frameHeight != height) {
            releaseTexture();
            GpuDevice device = RenderSystem.getDevice();
            GpuTexture texture = device.createTexture(
                    "tubeoverlay-video",
                    GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING,
                    GpuFormat.RGBA8_UNORM,
                    width,
                    height,
                    1,
                    1
            );
            GpuTextureView view;
            try {
                view = device.createTextureView(texture);
            } catch (RuntimeException e) {
                texture.close();
                throw e;
            }
            frameTexture = texture;
            frameView = view;
            frameWidth = width;
            frameHeight = height;
        }
        ByteBuffer buffer = uploadBuffer;
        if (buffer == null || buffer.capacity() < needed) {
            buffer = ByteBuffer.allocateDirect(needed);
            uploadBuffer = buffer;
        }
        buffer.clear();
        buffer.put(frame, 0, needed);
        buffer.flip();
        CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
        encoder.writeToTexture(frameTexture, buffer, 0, 0, 0, 0, width, height);
    }

    private float computeVolume() {
        float master = client.options.getSoundSourceVolume(SoundSource.MASTER);
        float music = client.options.getSoundSourceVolume(SoundSource.MUSIC);
        return Math.max(0.0f, Math.min(1.0f, master * music));
    }

    private static String shortMessage(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return message.length() > 240 ? message.substring(0, 240) + "..." : message;
    }
}
