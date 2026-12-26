package dev.tubeoverlay.playback;

import dev.tubeoverlay.TubeOverlayClient;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.LineUnavailableException;
import javax.sound.sampled.SourceDataLine;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Experimental direct playback engine.
 *
 * Two external FFmpeg processes decode the URLs resolved by yt-dlp:
 * one emits raw RGBA video frames on stdout, the other emits 16 bit stereo PCM.
 * All pipe IO, audio output and process supervision happen on worker threads.
 * Only {@link #pollFrame()} and {@link #recycleFrame(byte[])} are called from the client thread.
 */
public final class DirectPlaybackSession implements AutoCloseable {
    public static final int SAMPLE_RATE = 48_000;
    public static final int CHANNELS = 2;
    public static final int BYTES_PER_FRAME = 4;
    public static final int VIDEO_FPS = 30;
    private static final int AUDIO_CHUNK_BYTES = 8_192;
    private static final String DEFAULT_REFERER = "Referer: https://www.youtube.com/\r\n";

    private final String ffmpegPath;
    private final YtDlpResolver.ResolvedStream stream;
    private final boolean audioOnly;
    private final long startPositionMs;
    private final long durationMs;
    private final int videoWidth;
    private final int videoHeight;
    private final int frameBytes;
    private final boolean videoEnabled;
    private final ArrayBlockingQueue<byte[]> frames = new ArrayBlockingQueue<>(2);
    private final ArrayBlockingQueue<byte[]> freeBuffers = new ArrayBlockingQueue<>(4);
    private final List<Thread> threads = new CopyOnWriteArrayList<>();
    private final Object pauseLock = new Object();
    private final Object stateLock = new Object();

    private volatile boolean paused;
    private volatile boolean closed;
    private volatile boolean finished;
    private volatile boolean audioEof;
    private volatile boolean videoEof;
    private volatile String error = "";
    private volatile float volume = 1.0f;
    private volatile SourceDataLine line;
    private volatile Process videoProcess;
    private volatile Process audioProcess;

    private volatile long clockBaseMs;
    private volatile long clockStartedNanos;
    private volatile boolean clockRunning;
    /**
     * True once the audio line has been started and the shared playback clock is running.
     * Guarded by {@link #pauseLock}.
     */
    private boolean audioStarted;

    public DirectPlaybackSession(
            String ffmpegPath,
            YtDlpResolver.ResolvedStream stream,
            int maxHeight,
            boolean audioOnly,
            long startPositionMs
    ) {
        this.ffmpegPath = ffmpegPath == null || ffmpegPath.isBlank() ? "ffmpeg" : ffmpegPath.trim();
        this.stream = stream;
        this.audioOnly = audioOnly;
        this.startPositionMs = Math.max(0L, startPositionMs);
        this.durationMs = Math.max(0L, stream.durationMs());
        int[] size = stream.targetVideoSize(maxHeight);
        this.videoWidth = size[0];
        this.videoHeight = size[1];
        this.frameBytes = videoWidth * videoHeight * 4;
        this.videoEnabled = !audioOnly && stream.hasVideo();
        // Without a video pipe there is nothing to wait for, so the stream is immediately
        // treated as video-finished and playback can start on audio alone.
        this.videoEof = !videoEnabled;
        this.clockBaseMs = this.startPositionMs;
        if (videoEnabled) {
            for (int i = 0; i < 4; i++) {
                freeBuffers.offer(new byte[frameBytes]);
            }
        }
    }

    public boolean hasVideo() {
        return videoEnabled;
    }

    public int videoWidth() {
        return videoWidth;
    }

    public int videoHeight() {
        return videoHeight;
    }

    public String title() {
        return stream.title();
    }

    public long durationMs() {
        return durationMs;
    }

    /**
     * Launches the FFmpeg helper processes and their reader threads. Returns immediately.
     */
    public void start() {
        if (closed) {
            return;
        }
        if (!stream.hasAudio()) {
            fail("yt-dlp did not resolve an audio stream.");
            return;
        }
        try {
            if (videoEnabled) {
                videoProcess = new ProcessBuilder(buildVideoCommand()).start();
            }
            audioProcess = new ProcessBuilder(buildAudioCommand()).start();
        } catch (IOException e) {
            // Do not leave the first child process running when the second one cannot start.
            destroyProcess(videoProcess);
            videoProcess = null;
            destroyProcess(audioProcess);
            audioProcess = null;
            fail("FFmpeg was not found at '" + ffmpegPath + "'. Install FFmpeg or update its path in Settings. (" + shortError(e) + ")");
            return;
        }

        if (videoProcess != null) {
            startStderrReader("tubeoverlay-ffmpeg-video-err", videoProcess, videoStderr, videoStderrDone);
            startThread("tubeoverlay-video", this::runVideo);
        }
        startStderrReader("tubeoverlay-ffmpeg-audio-err", audioProcess, audioStderr, audioStderrDone);
        startThread("tubeoverlay-audio", this::runAudio);
    }

    private final StderrCapture videoStderr = new StderrCapture();
    private final StderrCapture audioStderr = new StderrCapture();
    private final CountDownLatch videoStderrDone = new CountDownLatch(1);
    private final CountDownLatch audioStderrDone = new CountDownLatch(1);

    private void startThread(String name, Runnable task) {
        Thread thread = Thread.ofVirtual().name(name).unstarted(task);
        threads.add(thread);
        thread.start();
    }

    private void startStderrReader(String name, Process process, StderrCapture capture, CountDownLatch done) {
        Thread thread = Thread.ofVirtual().name(name).unstarted(() -> {
            try (InputStream in = process.getErrorStream()) {
                byte[] buffer = new byte[1024];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    if (read > 0) {
                        capture.append(new String(buffer, 0, read, StandardCharsets.UTF_8));
                    }
                }
            } catch (IOException ignored) {
                // The process may already be gone.
            } finally {
                done.countDown();
            }
        });
        threads.add(thread);
        thread.start();
    }

    /**
     * Paces video frames against the wall clock on the reader side instead of relying on
     * FFmpeg's "-re" input option. The FFmpeg video process is intentionally not given "-re":
     * it decodes ahead and blocks on the stdout pipe, so it never falls behind after a pause.
     * If this reader is late (for example after a GC stall) it consumes frames without sleeping
     * until it has caught up with the audio clock, and the newest-frame queue drops the excess.
     * The reader waits for the audio clock to start, so both streams begin at the same moment
     * instead of letting video run ahead by the audio device startup time.
     */
    private void runVideo() {
        Process process = videoProcess;
        long frameIntervalNanos = 1_000_000_000L / VIDEO_FPS;
        try {
            InputStream in = process.getInputStream();
            long nextFrameAt = awaitPlaybackClock();
            if (nextFrameAt < 0L) {
                videoEof = true;
                return;
            }
            while (!closed && !finished) {
                long beforeWait = System.nanoTime();
                if (!awaitUnpaused()) {
                    break;
                }
                // Time spent paused must not count against the frame cadence, otherwise the
                // reader would skip ahead to catch up after every pause.
                nextFrameAt += System.nanoTime() - beforeWait;
                long waitNanos = nextFrameAt - System.nanoTime();
                if (waitNanos > 0L) {
                    TimeUnit.NANOSECONDS.sleep(waitNanos);
                    if (paused) {
                        long pausedAt = System.nanoTime();
                        if (!awaitUnpaused()) {
                            break;
                        }
                        // A pause holds the current frame. Shift the cadence so the resume
                        // does not skip ahead of the audio clock.
                        nextFrameAt += System.nanoTime() - pausedAt;
                        continue;
                    }
                }
                byte[] buffer = freeBuffers.take();
                if (!readFully(in, buffer)) {
                    freeBuffers.offer(buffer);
                    break;
                }
                nextFrameAt += frameIntervalNanos;
                queueNewestFrame(buffer);
                if (paused) {
                    // A pause started while this thread was waiting for the frame. The frame
                    // is already queued for the resume; shift the cadence by the pause time.
                    long pausedAt = System.nanoTime();
                    if (!awaitUnpaused()) {
                        break;
                    }
                    nextFrameAt += System.nanoTime() - pausedAt;
                }
            }
            videoEof = true;
            if (closed || finished) {
                return;
            }
            int exit = waitForExit(process);
            String detail = awaitStderr(videoStderr, videoStderrDone);
            if (!closed && !finished && exit != 0) {
                fail("FFmpeg video error: " + describeFailure(exit, detail));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!closed && !finished) {
                fail("Video decoding was interrupted.");
            }
        } catch (IOException e) {
            if (!closed && !finished) {
                fail("Video decoding failed: " + shortError(e));
            }
        } catch (RuntimeException e) {
            if (!closed && !finished) {
                fail("Video decoding failed: " + shortError(e));
            }
        }
    }

    private void runAudio() {
        SourceDataLine audioLine = null;
        try {
            AudioFormat format = new AudioFormat(SAMPLE_RATE, 16, CHANNELS, true, false);
            audioLine = AudioSystem.getSourceDataLine(format);
            audioLine.open(format, SAMPLE_RATE * BYTES_PER_FRAME / 2);
            synchronized (pauseLock) {
                if (closed || finished) {
                    closeLineQuietly(audioLine);
                    return;
                }
                line = audioLine;
                pauseLock.notifyAll();
            }

            Process process = audioProcess;
            InputStream in = process.getInputStream();
            byte[] chunk = new byte[AUDIO_CHUNK_BYTES];
            while (!closed && !finished) {
                if (!awaitUnpaused()) {
                    break;
                }
                int read = in.readNBytes(chunk, 0, chunk.length);
                if (read <= 0) {
                    break;
                }
                int aligned = read - (read % BYTES_PER_FRAME);
                if (aligned <= 0) {
                    continue;
                }
                if (!awaitUnpaused()) {
                    break;
                }
                scalePcm(chunk, aligned, volume);
                if (!audioStarted) {
                    // Start the device and the shared clock only when the first decoded audio
                    // is ready. Video pacing waits for this clock, so both streams start
                    // together instead of video leading by the audio startup time.
                    synchronized (pauseLock) {
                        while (paused && !closed && !finished) {
                            pauseLock.wait();
                        }
                        if (closed || finished) {
                            break;
                        }
                        audioLine.start();
                        startClockLocked();
                        audioStarted = true;
                        pauseLock.notifyAll();
                    }
                }
                audioLine.write(chunk, 0, aligned);
            }

            if (closed || finished) {
                return;
            }
            int exit = waitForExit(process);
            String detail = awaitStderr(audioStderr, audioStderrDone);
            if (!closed && !finished && exit != 0) {
                fail("FFmpeg audio error: " + describeFailure(exit, detail));
                return;
            }
            if (closed || finished) {
                return;
            }

            // Wait until any pause has ended, then play out buffered samples.
            // If the user pauses while draining, wait and drain again after resuming.
            while (!closed && !finished) {
                if (!awaitUnpaused()) {
                    break;
                }
                if (!audioStarted) {
                    // The stream ended before any audio was written, so there is nothing to play out.
                    break;
                }
                audioLine.drain();
                if (!paused || closed || finished) {
                    break;
                }
            }
            if (!closed && !finished) {
                audioEof = true;
                synchronized (stateLock) {
                    finished = true;
                }
                synchronized (pauseLock) {
                    pauseLock.notifyAll();
                }
            }
        } catch (LineUnavailableException | IllegalArgumentException e) {
            fail("No audio output is available for direct playback: " + shortError(e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (!closed && !finished) {
                fail("Audio playback was interrupted.");
            }
        } catch (IOException e) {
            if (!closed && !finished) {
                fail("Audio decoding failed: " + shortError(e));
            }
        } catch (RuntimeException e) {
            if (!closed && !finished) {
                fail("Audio playback failed: " + shortError(e));
            }
        } finally {
            if (audioLine != null) {
                closeLineQuietly(audioLine);
            }
        }
    }

    private boolean awaitUnpaused() {
        synchronized (pauseLock) {
            while (paused && !closed && !finished) {
                try {
                    pauseLock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return !closed && !finished;
        }
    }

    /**
     * Blocks until the audio clock is running and returns the matching frame cadence origin,
     * or -1 when the session was closed or finished before playback could start.
     */
    private long awaitPlaybackClock() {
        synchronized (pauseLock) {
            while (!clockRunning && !closed && !finished) {
                try {
                    pauseLock.wait();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return -1L;
                }
            }
            if (closed || finished) {
                return -1L;
            }
            return System.nanoTime();
        }
    }

    private static boolean readFully(InputStream in, byte[] buffer) throws IOException {
        int offset = 0;
        while (offset < buffer.length) {
            int read = in.read(buffer, offset, buffer.length - offset);
            if (read < 0) {
                return false;
            }
            offset += read;
        }
        return true;
    }

    /**
     * Keeps only the newest frames. Older queued frames are recycled so the video
     * stays close to the wall clock even when the overlay is not drawn every tick.
     */
    private void queueNewestFrame(byte[] buffer) {
        if (!frames.offer(buffer)) {
            byte[] stale = frames.poll();
            if (stale != null) {
                freeBuffers.offer(stale);
            }
            if (!frames.offer(buffer)) {
                freeBuffers.offer(buffer);
            }
        }
    }

    /**
     * Removes and returns the newest queued video frame, recycling older queued frames.
     * The caller must pass the returned array to {@link #recycleFrame(byte[])} after uploading it.
     */
    public byte[] pollFrame() {
        byte[] latest = null;
        byte[] next;
        while ((next = frames.poll()) != null) {
            if (latest != null) {
                freeBuffers.offer(latest);
            }
            latest = next;
        }
        return latest;
    }

    public void recycleFrame(byte[] frame) {
        if (frame != null) {
            freeBuffers.offer(frame);
        }
    }

    public void setVolume(float volume) {
        this.volume = Math.max(0.0f, Math.min(1.0f, volume));
    }

    public float volume() {
        return volume;
    }

    public void pause() {
        synchronized (pauseLock) {
            if (paused || closed || finished) {
                return;
            }
            paused = true;
            stopClockLocked();
            SourceDataLine audioLine = line;
            if (audioLine != null) {
                try {
                    audioLine.stop();
                } catch (RuntimeException ignored) {
                    // The line may be closing.
                }
            }
            pauseLock.notifyAll();
        }
    }

    public void resume() {
        synchronized (pauseLock) {
            if (!paused || closed || finished) {
                return;
            }
            paused = false;
            SourceDataLine audioLine = line;
            if (audioLine != null && audioStarted) {
                // Before the first audio chunk arrives, the audio thread starts the line and
                // the clock itself so video pacing stays aligned with the first sample.
                try {
                    audioLine.start();
                } catch (RuntimeException ignored) {
                    // The line may be closing.
                }
                startClockLocked();
            }
            pauseLock.notifyAll();
        }
    }

    public boolean isPaused() {
        return paused && !finished && !closed;
    }

    public boolean isFinished() {
        return finished;
    }

    public String error() {
        return error;
    }

    public boolean isClosed() {
        return closed;
    }

    public boolean videoFinished() {
        return videoEof;
    }

    public boolean audioFinished() {
        return audioEof;
    }

    /**
     * True once the audio output line has been opened. Pausing stops the line, so the running
     * state is not a reliable readiness signal.
     */
    public boolean hasAudioOutput() {
        return line != null;
    }

    /**
     * Current playback position. The audio device clock is authoritative because the
     * audio pipeline is paced by real time. A monotonic fallback clock covers startup
     * and systems where audio output is not available yet.
     */
    public long positionMs() {
        SourceDataLine audioLine = line;
        if (audioLine != null) {
            try {
                long micros = audioLine.getMicrosecondPosition();
                if (micros >= 0L) {
                    long position = startPositionMs + micros / 1000L;
                    return durationMs > 0L ? Math.min(position, durationMs) : position;
                }
            } catch (RuntimeException ignored) {
                // Fall through to the fallback clock.
            }
        }
        return fallbackPositionMs();
    }

    private long fallbackPositionMs() {
        long position = clockBaseMs;
        if (clockRunning) {
            position += Math.max(0L, System.nanoTime() - clockStartedNanos) / 1_000_000L;
        }
        return durationMs > 0L ? Math.min(position, durationMs) : position;
    }

    private void startClockLocked() {
        if (!clockRunning) {
            clockStartedNanos = System.nanoTime();
            clockRunning = true;
        }
    }

    private void stopClockLocked() {
        if (clockRunning) {
            clockBaseMs += Math.max(0L, System.nanoTime() - clockStartedNanos) / 1_000_000L;
            clockRunning = false;
        }
    }

    private void fail(String message) {
        synchronized (stateLock) {
            if (closed) {
                return;
            }
            if (error.isBlank()) {
                error = message == null || message.isBlank() ? "Direct playback failed." : message;
            }
            finished = true;
        }
        synchronized (pauseLock) {
            paused = false;
            clockRunning = false;
            pauseLock.notifyAll();
        }
        destroyProcesses();
        SourceDataLine audioLine = line;
        if (audioLine != null) {
            closeLineQuietly(audioLine);
        }
        Thread current = Thread.currentThread();
        for (Thread thread : threads) {
            if (thread != current) {
                thread.interrupt();
            }
        }
    }

    private void destroyProcesses() {
        destroyProcess(videoProcess);
        destroyProcess(audioProcess);
    }

    private static void destroyProcess(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.destroyForcibly();
        } catch (RuntimeException ignored) {
            // Process already exited.
        }
    }

    private int waitForExit(Process process) throws InterruptedException {
        try {
            if (process.waitFor(5, TimeUnit.SECONDS)) {
                return process.exitValue();
            }
        } catch (InterruptedException e) {
            throw e;
        }
        destroyProcess(process);
        return -1;
    }

    private static String awaitStderr(StderrCapture capture, CountDownLatch done) {
        try {
            done.await(1, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "";
        }
        return capture.text();
    }

    private static String describeFailure(int exitCode, String stderr) {
        String detail = lastLine(stderr);
        if (detail.isBlank()) {
            if (exitCode < 0) {
                return "FFmpeg did not finish in time and was stopped.";
            }
            return "FFmpeg exited with code " + exitCode + ".";
        }
        return detail;
    }

    private static String lastLine(String text) {
        if (text == null) {
            return "";
        }
        String[] lines = text.replace('\r', '\n').split("\n");
        for (int i = lines.length - 1; i >= 0; i--) {
            String line = lines[i].trim();
            if (!line.isEmpty()) {
                return line.length() > 300 ? line.substring(0, 300) + "..." : line;
            }
        }
        return "";
    }

    private static String shortError(Throwable error) {
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return error.getClass().getSimpleName();
        }
        return message.length() > 240 ? message.substring(0, 240) + "..." : message;
    }

    private static void closeLineQuietly(SourceDataLine audioLine) {
        try {
            audioLine.stop();
        } catch (RuntimeException ignored) {
            // Already stopped or closed.
        }
        try {
            audioLine.close();
        } catch (RuntimeException ignored) {
            // Already closed.
        }
    }

    /**
     * Scales signed 16 bit little endian stereo PCM in place.
     */
    static void scalePcm(byte[] data, int length, float gain) {
        if (gain >= 0.9995f) {
            return;
        }
        float safeGain = Math.max(0.0f, gain);
        for (int i = 0; i + 1 < length; i += 2) {
            int sample = (short) ((data[i] & 0xFF) | (data[i + 1] << 8));
            int scaled = Math.round(sample * safeGain);
            if (scaled > Short.MAX_VALUE) {
                scaled = Short.MAX_VALUE;
            } else if (scaled < Short.MIN_VALUE) {
                scaled = Short.MIN_VALUE;
            }
            data[i] = (byte) scaled;
            data[i + 1] = (byte) (scaled >> 8);
        }
    }

    private List<String> buildVideoCommand() {
        List<String> command = baseCommand(stream.videoUrl(), stream.videoHeaders(), stream.videoUserAgent());
        command.add("-an");
        command.add("-sn");
        command.add("-dn");
        command.add("-vf");
        command.add("fps=" + VIDEO_FPS + ",scale=" + videoWidth + ":" + videoHeight);
        command.add("-pix_fmt");
        command.add("rgba");
        command.add("-threads");
        command.add("2");
        command.add("-f");
        command.add("rawvideo");
        command.add("pipe:1");
        return command;
    }

    private List<String> buildAudioCommand() {
        List<String> command = baseCommand(stream.audioUrl(), stream.audioHeaders(), stream.audioUserAgent());
        command.add("-vn");
        command.add("-sn");
        command.add("-dn");
        command.add("-acodec");
        command.add("pcm_s16le");
        command.add("-f");
        command.add("s16le");
        command.add("-ac");
        command.add(String.valueOf(CHANNELS));
        command.add("-ar");
        command.add(String.valueOf(SAMPLE_RATE));
        command.add("pipe:1");
        return command;
    }

    private List<String> baseCommand(String url, Map<String, String> headers, String userAgent) {
        List<String> command = new ArrayList<>();
        command.add(ffmpegPath);
        command.add("-hide_banner");
        command.add("-loglevel");
        command.add("error");
        command.add("-nostdin");
        command.add("-user_agent");
        command.add(userAgent == null || userAgent.isBlank()
                ? "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Safari/537.36"
                : userAgent);
        String headerBlock = formatFfmpegHeaders(headers);
        if (!headerBlock.isEmpty()) {
            command.add("-headers");
            command.add(headerBlock);
        }
        if (startPositionMs > 0L) {
            command.add("-ss");
            command.add(String.format(Locale.ROOT, "%.3f", startPositionMs / 1000.0));
        }
        command.add("-i");
        command.add(url);
        return command;
    }

    /**
     * Builds the CRLF separated header block for FFmpeg's -headers option from the headers
     * yt-dlp reported for a stream. User-Agent is passed separately with -user_agent, and
     * hop-by-hop headers are left to FFmpeg's HTTP client. A YouTube Referer is added when
     * the stream headers do not already contain one. Public for tests.
     */
    public static String formatFfmpegHeaders(Map<String, String> headers) {
        StringBuilder block = new StringBuilder();
        boolean hasReferer = false;
        if (headers != null) {
            for (Map.Entry<String, String> entry : headers.entrySet()) {
                String name = sanitizeHeaderPart(entry.getKey(), 128);
                String value = sanitizeHeaderPart(entry.getValue(), 4_096);
                if (name.isEmpty() || value.isEmpty()) {
                    continue;
                }
                String lower = name.toLowerCase(Locale.ROOT);
                if (lower.equals("user-agent") || lower.equals("host") || lower.equals("content-length")
                        || lower.equals("connection")) {
                    continue;
                }
                if (lower.equals("referer")) {
                    hasReferer = true;
                }
                block.append(name).append(": ").append(value).append("\r\n");
            }
        }
        if (!hasReferer) {
            block.append(DEFAULT_REFERER);
        }
        return block.toString();
    }

    private static String sanitizeHeaderPart(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        String cleaned = value.replace("\r", "").replace("\n", "").trim();
        return cleaned.length() > maxLength ? cleaned.substring(0, maxLength) : cleaned;
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        synchronized (pauseLock) {
            paused = false;
            clockRunning = false;
            pauseLock.notifyAll();
        }
        destroyProcesses();
        SourceDataLine audioLine = line;
        if (audioLine != null) {
            closeLineQuietly(audioLine);
        }
        for (Thread thread : threads) {
            thread.interrupt();
        }
        byte[] queued;
        while ((queued = frames.poll()) != null) {
            freeBuffers.offer(queued);
        }
        TubeOverlayClient.LOGGER.debug("Closed direct session for {}", stream.title());
    }

    private static final class StderrCapture {
        private static final int LIMIT = 8_192;
        private final StringBuilder text = new StringBuilder();

        synchronized void append(String chunk) {
            if (text.length() + chunk.length() > LIMIT) {
                int cut = Math.max(0, text.length() + chunk.length() - LIMIT);
                if (cut >= text.length()) {
                    text.setLength(0);
                } else {
                    text.delete(0, cut);
                }
            }
            text.append(chunk);
        }

        synchronized String text() {
            return text.toString();
        }
    }
}
