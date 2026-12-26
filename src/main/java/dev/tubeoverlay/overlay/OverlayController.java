package dev.tubeoverlay.overlay;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import dev.tubeoverlay.TubeOverlayClient;
import dev.tubeoverlay.config.TubeOverlayConfig;
import dev.tubeoverlay.playback.PlaybackManager;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Draws and controls the TubeOverlay card. The same controller is used for:
 * - the read-only HUD layer in gameplay,
 * - the interactive overlay added to the pause screen by Fabric screen events,
 * - the arrangement screen where the overlay can be moved and resized freely.
 */
public final class OverlayController {
    public static final int HEADER_HEIGHT = 18;
    public static final int FOOTER_HEIGHT = 36;
    public static final int EDGE = 4;

    private static final int COLOR_TEXT = 0xFFFFFFFF;
    private static final int COLOR_MUTED = 0xFFB8B8B8;
    private static final int COLOR_DIM = 0xFF777777;
    private static final int COLOR_RED = 0xFFFF4747;
    private static final int COLOR_GREEN = 0xFF6FDD7F;
    private static final int COLOR_GOLD = 0xFFFFD45C;

    private enum Gesture {
        NONE,
        MOVE,
        RESIZE,
        SEEK
    }

    private final Minecraft client;
    private final TubeOverlayConfig config;
    private final PlaybackManager playback;
    private final Consumer<Screen> searchOpener;

    private OverlayLayout.Rect overlay = new OverlayLayout.Rect(0, 0, 0, 0);
    private OverlayLayout.Rect closeRect = new OverlayLayout.Rect(0, 0, 0, 0);
    private OverlayLayout.Rect seekHitRect = new OverlayLayout.Rect(0, 0, 0, 0);
    private OverlayLayout.Rect playRect = new OverlayLayout.Rect(0, 0, 0, 0);
    private OverlayLayout.Rect audioRect = new OverlayLayout.Rect(0, 0, 0, 0);
    private OverlayLayout.Rect browserRect = new OverlayLayout.Rect(0, 0, 0, 0);
    private OverlayLayout.Rect primaryRect = new OverlayLayout.Rect(0, 0, 0, 0);
    private OverlayLayout.Rect contentRect = new OverlayLayout.Rect(0, 0, 0, 0);
    private int seekTrackX;
    private int seekTrackY;
    private int seekTrackWidth;
    private int seekTrackHeight;
    private int footerTop;

    private Gesture gesture = Gesture.NONE;
    private boolean arrangeMode;
    private int resizeEdges;
    private double pressMouseX;
    private double pressMouseY;
    private OverlayLayout.Rect gestureStartRect;
    private double scrubFraction;
    private GpuSampler linearSampler;

    public OverlayController(
            Minecraft client,
            TubeOverlayConfig config,
            PlaybackManager playback,
            Consumer<Screen> searchOpener
    ) {
        this.client = client;
        this.config = config;
        this.playback = playback;
        this.searchOpener = searchOpener;
    }

    public boolean isCapturingMouse() {
        return gesture != Gesture.NONE;
    }

    /**
     * In arrange mode every press inside the card starts a move or a resize, so the card
     * never plays, seeks or opens anything while the user is placing it.
     */
    public void setArrangeMode(boolean value) {
        this.arrangeMode = value;
        if (!value) {
            cancelGesture(true);
        }
    }

    public boolean isArrangeMode() {
        return arrangeMode;
    }

    public boolean shouldRenderOnHud() {
        return config.showOnHud && playback.hasActiveItem();
    }

    public boolean shouldRenderOnPause() {
        return config.showOnPauseScreen;
    }

    /**
     * HUD hook. Draw only, no mouse interaction.
     */
    public void renderHud(GuiGraphicsExtractor graphics) {
        if (!shouldRenderOnHud()) {
            return;
        }
        draw(graphics, false, null, graphics.guiWidth(), graphics.guiHeight());
    }

    /**
     * Interactive render for pause screens and the arrangement screen.
     */
    public void renderInteractive(GuiGraphicsExtractor graphics, Screen host) {
        int guiWidth = graphics.guiWidth();
        int guiHeight = graphics.guiHeight();
        draw(graphics, true, host, guiWidth, guiHeight);
    }

    private void draw(GuiGraphicsExtractor g, boolean interactive, Screen host, int guiWidth, int guiHeight) {
        computeGeometry(guiWidth, guiHeight);
        Font font = client.font;
        int mouseX = interactive ? g.mouseX() : Integer.MIN_VALUE;
        int mouseY = interactive ? g.mouseY() : Integer.MIN_VALUE;
        int x = overlay.x();
        int y = overlay.y();
        int w = overlay.w();
        int h = overlay.h();
        PlaybackManager.State state = playback.state();
        boolean active = playback.hasActiveItem();
        boolean idle = !active;

        // Drop shadow, panel, bevel.
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xC0000000);
        g.fill(x, y, x + w, y + h, 0xEE121014);
        int lightBevel = interactive ? 0xFF9A9A9A : 0xFF686868;
        g.fill(x, y, x + w, y + 1, lightBevel);
        g.fill(x, y, x + 1, y + h, lightBevel);
        g.fill(x + w - 1, y, x + w, y + h, 0xFF2B2B2B);
        g.fill(x, y + h - 1, x + w, y + h, 0xFF2B2B2B);

        drawHeader(g, font, mouseX, mouseY, interactive, active);
        drawContent(g, font, interactive, state, idle);

        // Footer background and separator.
        g.fill(x + 1, footerTop, x + w - 1, y + h - 1, 0xE60C0A0E);
        g.fill(x + 1, footerTop, x + w - 1, footerTop + 1, 0xFF302C34);

        drawFooter(g, font, mouseX, mouseY, interactive, state, idle);
    }

    private void computeGeometry(int guiWidth, int guiHeight) {
        overlay = config.layout().resolve(guiWidth, guiHeight);
        int x = overlay.x();
        int y = overlay.y();
        int w = overlay.w();
        int h = overlay.h();

        closeRect = new OverlayLayout.Rect(x + w - 17, y + 2, 14, 13);

        footerTop = y + h - FOOTER_HEIGHT;
        int contentY = y + HEADER_HEIGHT + 4;
        int contentBottom = footerTop - 2;
        contentRect = new OverlayLayout.Rect(x + 4, contentY, w - 8, Math.max(1, contentBottom - contentY));

        int pad = 5;
        int timeReserve = client.font.width("00:00 / 00:00") + 6;
        int row1Y = footerTop + 3;
        seekTrackX = x + pad;
        seekTrackY = row1Y + 4;
        seekTrackHeight = 3;
        seekTrackWidth = Math.max(8, w - pad * 2 - timeReserve);
        seekHitRect = new OverlayLayout.Rect(seekTrackX - 2, row1Y, seekTrackWidth + 4, 11);

        int buttonY = footerTop + 17;
        playRect = new OverlayLayout.Rect(x + 4, buttonY, 20, 15);
        audioRect = new OverlayLayout.Rect(playRect.right() + 3, buttonY, 20, 15);
        browserRect = new OverlayLayout.Rect(audioRect.right() + 3, buttonY, 20, 15);

        int primaryWidth = Math.min(112, Math.max(48, contentRect.w() - 16));
        int primaryHeight = 16;
        int primaryY = contentRect.y() + contentRect.h() / 2 + 4;
        primaryY = Math.min(primaryY, contentRect.y() + contentRect.h() - primaryHeight - 2);
        primaryY = Math.max(contentRect.y() + 2, primaryY);
        primaryRect = new OverlayLayout.Rect(
                x + (w - primaryWidth) / 2,
                primaryY,
                primaryWidth,
                primaryHeight
        );
    }

    private void drawHeader(GuiGraphicsExtractor g, Font font, int mouseX, int mouseY, boolean interactive, boolean active) {
        int x = overlay.x();
        int y = overlay.y();
        int w = overlay.w();
        g.fill(x + 1, y + 1, x + w - 1, y + HEADER_HEIGHT, 0xE6241A1E);
        g.fill(x + 1, y + HEADER_HEIGHT - 1, x + w - 1, y + HEADER_HEIGHT, 0xFFFF4444);

        drawYouTubeBadge(g, x + 6, y + 5);
        String title = active ? playback.displayTitle() : tr("tubeoverlay.overlay.title");
        if (title.isBlank()) {
            title = tr("tubeoverlay.overlay.title");
        }
        int titleX = x + 19;
        int titleMax = Math.max(0, closeRect.x() - titleX - 3);
        g.text(font, fitEllipsis(font, title, titleMax), titleX, y + 5, active ? COLOR_TEXT : COLOR_MUTED);

        boolean hoverClose = interactive && active && closeRect.contains(mouseX, mouseY);
        if (hoverClose) {
            g.fill(closeRect.x(), closeRect.y(), closeRect.right(), closeRect.bottom(), 0xFFFF4444);
        }
        int closeColor = !active ? 0xFF5A5A5A : hoverClose ? 0xFFFFFFFF : 0xFFD0D0D0;
        drawCloseIcon(g, closeRect.x() + 3, closeRect.y() + 3, closeColor);
    }

    private void drawContent(GuiGraphicsExtractor g, Font font, boolean interactive, PlaybackManager.State state, boolean idle) {
        int cx = contentRect.x();
        int cy = contentRect.y();
        int cw = contentRect.w();
        int ch = contentRect.h();

        boolean hasFrame = playback.hasFrame() && !playback.isAudioOnly();
        if (hasFrame) {
            drawVideoContent(g, cx, cy, cw, ch, state);
            return;
        }

        if (idle) {
            drawIdleCard(g, font, interactive);
            return;
        }

        String title = playback.displayTitle();
        String channel = playback.displayChannel();
        switch (state) {
            case RESOLVING -> drawStatusCard(g, cx, cy, cw, ch, COLOR_RED,
                    animatedText("tubeoverlay.overlay.resolving", "tubeoverlay.overlay.resolving_plain"), COLOR_GOLD,
                    title, channel, COLOR_MUTED);
            case BUFFERING -> drawStatusCard(g, cx, cy, cw, ch, COLOR_RED,
                    animatedText("tubeoverlay.overlay.buffering", "tubeoverlay.overlay.buffering_plain"), COLOR_GOLD,
                    title, channel, COLOR_MUTED);
            case PAUSED -> drawStatusCard(g, cx, cy, cw, ch, COLOR_GREEN,
                    tr("tubeoverlay.overlay.paused"), COLOR_TEXT,
                    title, tr("tubeoverlay.overlay.paused_hint"), COLOR_MUTED);
            case ENDED -> drawStatusCard(g, cx, cy, cw, ch, COLOR_GREEN,
                    tr("tubeoverlay.overlay.ended"), COLOR_TEXT,
                    title, tr("tubeoverlay.overlay.ended_hint"), COLOR_MUTED);
            case ERROR -> drawErrorCard(g, cx, cy, cw, ch, title);
            case HANDOFF -> drawStatusCard(g, cx, cy, cw, ch, COLOR_GREEN,
                    tr("tubeoverlay.overlay.handoff"), COLOR_GREEN,
                    title, tr("tubeoverlay.overlay.handoff_hint"), COLOR_MUTED);
            case PLAYING, IDLE -> {
                if (playback.isDirectMode()) {
                    String heading = playback.isAudioOnly()
                            ? tr("tubeoverlay.overlay.audio_only")
                            : tr("tubeoverlay.overlay.audio_fallback");
                    String detail = channel.isBlank() ? tr("tubeoverlay.overlay.background_hint")
                            : channel + "  " + tr("tubeoverlay.overlay.background_hint");
                    drawAudioCard(g, cx, cy, cw, ch, heading, title, detail);
                } else {
                    drawStatusCard(g, cx, cy, cw, ch, COLOR_GREEN,
                            tr("tubeoverlay.overlay.handoff"), COLOR_GREEN,
                            title, tr("tubeoverlay.overlay.handoff_hint"), COLOR_MUTED);
                }
            }
        }
    }

    private void drawVideoContent(GuiGraphicsExtractor g, int cx, int cy, int cw, int ch, PlaybackManager.State state) {
        g.fill(cx, cy, cx + cw, cy + ch, 0xFF000000);
        GpuTextureView view = playback.frameView();
        int fw = playback.frameWidth();
        int fh = playback.frameHeight();
        if (view != null && fw > 0 && fh > 0) {
            int dw = cw;
            int dh = (int) Math.round(cw * (fh / (double) fw));
            if (dh > ch) {
                dh = ch;
                dw = (int) Math.round(ch * (fw / (double) fh));
            }
            dw = Math.max(1, Math.min(cw, dw));
            dh = Math.max(1, Math.min(ch, dh));
            int dx = cx + (cw - dw) / 2;
            int dy = cy + (ch - dh) / 2;
            try {
                g.blit(view, sampler(), dx, dy, dx + dw, dy + dh, 0.0f, 1.0f, 0.0f, 1.0f);
            } catch (RuntimeException e) {
                TubeOverlayClient.LOGGER.debug("Could not draw video frame", e);
            }
        }
        // Subtle inner border.
        g.fill(cx, cy, cx + cw, cy + 1, 0xFF2A2A2A);
        g.fill(cx, cy + ch - 1, cx + cw, cy + ch, 0xFF000000);

        if (state == PlaybackManager.State.PAUSED) {
            int bw = 26;
            int bh = 18;
            int bx = cx + (cw - bw) / 2;
            int by = cy + (ch - bh) / 2;
            g.fill(bx - 1, by - 1, bx + bw + 1, by + bh + 1, 0xB0000000);
            g.fill(bx, by, bx + bw, by + bh, 0xD0141218);
            g.fill(bx, by, bx + bw, by + 1, 0xFF7A7A7A);
            g.fill(bx, by + bh - 1, bx + bw, by + bh, 0xFF141414);
            drawPauseIcon(g, bx + (bw - 6) / 2, by + (bh - 8) / 2, COLOR_TEXT);
        }
    }

    private GpuSampler sampler() {
        GpuSampler cached = linearSampler;
        if (cached == null) {
            cached = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR);
            linearSampler = cached;
        }
        return cached;
    }

    private void drawIdleCard(GuiGraphicsExtractor g, Font font, boolean interactive) {
        int cx = contentRect.x();
        int cy = contentRect.y();
        int cw = contentRect.w();
        int ch = contentRect.h();
        drawCardBackground(g, cx, cy, cw, ch, COLOR_RED);
        int centerX = cx + cw / 2;
        int textWidth = Math.max(10, cw - 16);
        int titleY = cy + Math.max(6, ch / 2 - 27);
        g.centeredText(font, fitEllipsis(font, tr("tubeoverlay.overlay.idle_title"), textWidth), centerX, titleY, COLOR_TEXT);
        int hintY = titleY + 11;
        int hintLines = Math.max(1, (primaryRect.y() - hintY - 2) / 10);
        for (String line : wrap(font, tr("tubeoverlay.overlay.idle_hint"), textWidth, hintLines)) {
            g.centeredText(font, line, centerX, hintY, COLOR_MUTED);
            hintY += 10;
        }
        boolean hover = interactive && primaryRect.contains(g.mouseX(), g.mouseY());
        drawMinecraftButton(g, font, primaryRect, tr("tubeoverlay.overlay.search"), hover, true, COLOR_RED);
    }

    private void drawStatusCard(
            GuiGraphicsExtractor g,
            int cx,
            int cy,
            int cw,
            int ch,
            int accent,
            String heading,
            int headingColor,
            String title,
            String detail,
            int detailColor
    ) {
        Font font = client.font;
        drawCardBackground(g, cx, cy, cw, ch, accent);
        int centerX = cx + cw / 2;
        int textWidth = Math.max(10, cw - 16);
        int y = cy + 7;
        g.centeredText(font, fitEllipsis(font, heading == null ? "" : heading, textWidth), centerX, y, headingColor);
        y += 12;

        int remaining = Math.max(1, (cy + ch - 4 - y) / 10);
        int titleLinesMax = Math.min(2, remaining);
        int detailLinesMax = 0;
        String safeDetail = detail == null ? "" : detail;
        if (!safeDetail.isBlank()) {
            if (remaining >= 2) {
                titleLinesMax = Math.min(2, remaining - 1);
                detailLinesMax = remaining - titleLinesMax;
            } else {
                titleLinesMax = 0;
                detailLinesMax = 1;
            }
        }

        List<String> titleLines = wrap(font, title == null ? "" : title, textWidth, titleLinesMax);
        for (String line : titleLines) {
            g.centeredText(font, line, centerX, y, COLOR_TEXT);
            y += 10;
        }
        List<String> detailLines = wrap(font, safeDetail, textWidth, detailLinesMax);
        for (String line : detailLines) {
            g.centeredText(font, line, centerX, y, detailColor);
            y += 10;
        }
    }

    private void drawErrorCard(GuiGraphicsExtractor g, int cx, int cy, int cw, int ch, String title) {
        Font font = client.font;
        drawCardBackground(g, cx, cy, cw, ch, COLOR_RED);
        int centerX = cx + cw / 2;
        int textWidth = Math.max(10, cw - 16);
        int y = cy + 7;
        g.centeredText(font, fitEllipsis(font, tr("tubeoverlay.overlay.error"), textWidth), centerX, y, 0xFFFF6B6B);
        y += 12;
        int remaining = Math.max(1, (cy + ch - 4 - y) / 10);
        String error = playback.errorMessage();
        if (error == null || error.isBlank()) {
            error = tr("tubeoverlay.overlay.error_unknown");
        }
        int errorLinesMax = title.isBlank() ? remaining : Math.max(1, remaining - 1);
        List<String> errorLines = wrap(font, error, textWidth, errorLinesMax);
        for (String line : errorLines) {
            g.centeredText(font, line, centerX, y, 0xFFFFE0E0);
            y += 10;
        }
        if (!title.isBlank() && errorLines.size() < remaining) {
            g.centeredText(font, fitEllipsis(font, title, textWidth), centerX, y, COLOR_MUTED);
        }
    }

    private void drawAudioCard(GuiGraphicsExtractor g, int cx, int cy, int cw, int ch, String heading, String title, String detail) {
        Font font = client.font;
        drawCardBackground(g, cx, cy, cw, ch, COLOR_GREEN);
        int centerX = cx + cw / 2;
        int textWidth = Math.max(10, cw - 16);
        int y = cy + 6;
        int eqHeight = Math.max(8, Math.min(18, ch / 4));
        boolean moving = playback.state() == PlaybackManager.State.PLAYING;
        drawEqualizer(g, centerX - 16, y, eqHeight, moving);
        y += eqHeight + 4;
        g.centeredText(font, fitEllipsis(font, heading == null ? "" : heading, textWidth), centerX, y, COLOR_GREEN);
        y += 11;
        int remaining = Math.max(1, (cy + ch - 4 - y) / 10);
        int titleLinesMax = Math.min(2, remaining);
        int detailLinesMax = 0;
        if (detail != null && !detail.isBlank() && remaining >= 2) {
            titleLinesMax = Math.min(2, remaining - 1);
            detailLinesMax = remaining - titleLinesMax;
        }
        for (String line : wrap(font, title == null ? "" : title, textWidth, titleLinesMax)) {
            g.centeredText(font, line, centerX, y, COLOR_TEXT);
            y += 10;
        }
        for (String line : wrap(font, detail == null ? "" : detail, textWidth, detailLinesMax)) {
            g.centeredText(font, line, centerX, y, COLOR_MUTED);
            y += 10;
        }
    }

    private static void drawCardBackground(GuiGraphicsExtractor g, int cx, int cy, int cw, int ch, int accent) {
        g.fill(cx, cy, cx + cw, cy + ch, 0xF2151319);
        g.fill(cx, cy, cx + cw, cy + 2, accent);
        g.fill(cx, cy + ch - 1, cx + cw, cy + ch, 0xFF000000);
        g.fill(cx + cw - 1, cy, cx + cw, cy + ch, 0xFF000000);
    }

    private void drawEqualizer(GuiGraphicsExtractor g, int x, int top, int height, boolean moving) {
        double phase = System.currentTimeMillis() / 210.0;
        int[] staticHeights = {0, 1, 2, 1, 0};
        for (int i = 0; i < 5; i++) {
            double level;
            if (moving) {
                level = 0.25 + 0.75 * Math.abs(Math.sin(phase + i * 0.85));
            } else {
                level = switch (staticHeights[i]) {
                    case 0 -> 0.35;
                    case 1 -> 0.6;
                    default -> 0.85;
                };
            }
            int barHeight = Math.max(2, (int) Math.round(height * level));
            int barX = x + i * 7;
            int barY = top + height - barHeight;
            g.fill(barX, barY, barX + 4, top + height, COLOR_GREEN);
            g.fill(barX, barY, barX + 4, barY + 1, 0xFFB8F2BE);
        }
    }

    private void drawFooter(
            GuiGraphicsExtractor g,
            Font font,
            int mouseX,
            int mouseY,
            boolean interactive,
            PlaybackManager.State state,
            boolean idle
    ) {
        // Seek bar.
        int trackX = seekTrackX;
        int trackY = seekTrackY;
        int trackW = seekTrackWidth;
        int trackH = seekTrackHeight;
        g.fill(trackX, trackY, trackX + trackW, trackY + trackH, 0xFF333036);
        g.fill(trackX, trackY, trackX + trackW, trackY + 1, 0xFF1C1A1F);

        boolean seekable = playback.isSeekable();
        double fraction;
        if (gesture == Gesture.SEEK) {
            fraction = scrubFraction;
        } else {
            fraction = playback.progressFraction();
        }
        int progressX = trackX + (int) Math.round(trackW * Math.max(0.0, Math.min(1.0, fraction)));
        if (seekable && fraction > 0.0) {
            g.fill(trackX, trackY, progressX, trackY + trackH, 0xFFFF4545);
        }
        boolean hoverSeek = interactive && seekable && seekHitRect.contains(mouseX, mouseY);
        if (seekable) {
            int knobColor = (hoverSeek || gesture == Gesture.SEEK) ? COLOR_GOLD : 0xFFFFFFFF;
            g.fill(progressX - 1, trackY - 1, progressX + 2, trackY + trackH + 1, knobColor);
        }

        long displayPosition = gesture == Gesture.SEEK && playback.durationMs() > 0L
                ? Math.round(scrubFraction * playback.durationMs())
                : playback.positionMs();
        String timeText = formatTime(displayPosition) + " / " + formatTime(playback.durationMs());
        int timeX = overlay.x() + overlay.w() - 5 - font.width(timeText);
        g.text(font, timeText, timeX, footerTop + 4, seekable ? 0xFFD8D8D8 : 0xFF8A8A8A);

        // Transport buttons.
        boolean playEnabled = idle
                || (playback.isDirectMode() && playback.resolved() != null && state != PlaybackManager.State.RESOLVING);
        boolean audioEnabled = playback.canToggleAudioOnly();
        boolean browserEnabled = playback.hasActiveItem();

        boolean hoverPlay = interactive && playRect.contains(mouseX, mouseY);
        boolean hoverAudio = interactive && audioRect.contains(mouseX, mouseY);
        boolean hoverBrowser = interactive && browserRect.contains(mouseX, mouseY);

        drawIconButton(g, playRect, hoverPlay, playEnabled, false);
        boolean showPauseGlyph = !idle && (state == PlaybackManager.State.PLAYING || state == PlaybackManager.State.BUFFERING);
        int iconColor = playEnabled ? COLOR_TEXT : 0xFF666666;
        if (showPauseGlyph) {
            drawPauseIcon(g, playRect.x() + 7, playRect.y() + 4, iconColor);
        } else {
            drawPlayIcon(g, playRect.x() + 6, playRect.y() + 4, idle ? COLOR_RED : iconColor);
        }

        boolean audioActive = audioEnabled && config.audioOnly;
        drawIconButton(g, audioRect, hoverAudio, audioEnabled, audioActive);
        drawNoteIcon(g, audioRect.x() + 6, audioRect.y() + 4, audioActive ? 0xFF9BF0A6 : audioEnabled ? COLOR_TEXT : 0xFF666666);

        drawIconButton(g, browserRect, hoverBrowser, browserEnabled, false);
        drawExternalIcon(g, browserRect.x() + 6, browserRect.y() + 4, browserEnabled ? COLOR_TEXT : 0xFF666666);

        String statusText;
        int statusColor;
        if (arrangeMode) {
            statusText = tr("tubeoverlay.arrange.size", overlay.w(), overlay.h());
            statusColor = COLOR_GOLD;
        } else {
            statusText = tr("tubeoverlay.overlay.volume", Math.round(playback.volume() * 100.0f));
            statusColor = playback.volume() > 0.001f ? COLOR_GOLD : COLOR_DIM;
        }
        int statusX = Math.max(browserRect.right() + 3, overlay.x() + overlay.w() - 14 - font.width(statusText));
        g.text(font, statusText, statusX, footerTop + 20, statusColor);

        drawResizeGrip(g, overlay.right() - 10, overlay.bottom() - 10);
    }

    private void drawIconButton(GuiGraphicsExtractor g, OverlayLayout.Rect rect, boolean hovered, boolean enabled, boolean activeGreen) {
        int bg;
        if (!enabled) {
            bg = 0xFF1E1C20;
        } else if (activeGreen) {
            bg = hovered ? 0xFF315F3C : 0xFF244A2D;
        } else {
            bg = hovered ? 0xFF4A454D : 0xFF2F2B32;
        }
        g.fill(rect.x() - 1, rect.y() - 1, rect.right() + 1, rect.bottom() + 1, 0xFF000000);
        g.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), bg);
        int topLeft = !enabled ? 0xFF3A3A3A : activeGreen ? 0xFF6FCB7C : 0xFF89838C;
        g.fill(rect.x(), rect.y(), rect.right(), rect.y() + 1, topLeft);
        g.fill(rect.x(), rect.y(), rect.x() + 1, rect.bottom(), topLeft);
        g.fill(rect.x(), rect.bottom() - 1, rect.right(), rect.bottom(), 0xFF161418);
        g.fill(rect.right() - 1, rect.y(), rect.right(), rect.bottom(), 0xFF161418);
    }

    private void drawMinecraftButton(GuiGraphicsExtractor g, Font font, OverlayLayout.Rect rect, String label, boolean hovered, boolean enabled, int accent) {
        int bg = !enabled ? 0xFF2A2A2A : hovered ? 0xFF5A555D : 0xFF3B3740;
        g.fill(rect.x() - 1, rect.y() - 1, rect.right() + 1, rect.bottom() + 1, 0xFF000000);
        g.fill(rect.x(), rect.y(), rect.right(), rect.bottom(), bg);
        g.fill(rect.x(), rect.y(), rect.right(), rect.y() + 1, hovered ? 0xFFFFFFFF : 0xFF96909A);
        g.fill(rect.x(), rect.y(), rect.x() + 1, rect.bottom(), hovered ? 0xFFFFFFFF : 0xFF96909A);
        g.fill(rect.x(), rect.bottom() - 1, rect.right(), rect.bottom(), 0xFF1E1B21);
        g.fill(rect.right() - 1, rect.y(), rect.right(), rect.bottom(), 0xFF1E1B21);
        if (hovered) {
            g.fill(rect.x() + 2, rect.y() + 2, rect.right() - 2, rect.y() + 3, 0x60FFFFFF);
        }
        String fitted = fitEllipsis(font, label, rect.w() - 8);
        g.centeredText(font, fitted, rect.x() + rect.w() / 2, rect.y() + (rect.h() - 8) / 2, enabled ? COLOR_TEXT : COLOR_DIM);
    }

    private void drawResizeGrip(GuiGraphicsExtractor g, int x, int y) {
        int color = 0xFF8A8A8A;
        for (int row = 0; row < 8; row++) {
            for (int col = 0; col < 8; col++) {
                int sum = row + col;
                if (sum >= 9 && (sum & 1) == 1) {
                    g.fill(x + col, y + row, x + col + 1, y + row + 1, color);
                }
            }
        }
    }

    public static void drawYouTubeBadge(GuiGraphicsExtractor g, int x, int y) {
        g.fill(x, y, x + 10, y + 8, 0xFFFF3D3D);
        g.fill(x + 1, y + 1, x + 9, y + 2, 0xFFFF7777);
        g.fill(x + 4, y + 2, x + 5, y + 3, 0xFFFFFFFF);
        g.fill(x + 4, y + 2, x + 6, y + 5, 0xFFFFFFFF);
        g.fill(x + 4, y + 3, x + 7, y + 5, 0xFFFFFFFF);
        g.fill(x + 4, y + 4, x + 6, y + 6, 0xFFFFFFFF);
        g.fill(x + 4, y + 5, x + 5, y + 6, 0xFFFFFFFF);
    }

    private static void drawPlayIcon(GuiGraphicsExtractor g, int x, int y, int color) {
        int[] lengths = {2, 4, 6, 8, 6, 4, 2};
        for (int row = 0; row < lengths.length; row++) {
            g.fill(x + 1, y + row, x + 1 + lengths[row], y + row + 1, color);
        }
    }

    private static void drawPauseIcon(GuiGraphicsExtractor g, int x, int y, int color) {
        g.fill(x, y, x + 2, y + 8, color);
        g.fill(x + 4, y, x + 6, y + 8, color);
    }

    private static void drawCloseIcon(GuiGraphicsExtractor g, int x, int y, int color) {
        for (int i = 0; i < 7; i++) {
            g.fill(x + i, y + i, x + i + 1, y + i + 1, color);
            g.fill(x + 6 - i, y + i, x + 7 - i, y + i + 1, color);
        }
    }

    private static void drawNoteIcon(GuiGraphicsExtractor g, int x, int y, int color) {
        g.fill(x + 4, y, x + 6, y + 6, color);
        g.fill(x + 5, y, x + 8, y + 2, color);
        g.fill(x + 1, y + 5, x + 5, y + 8, color);
        g.fill(x, y + 4, x + 1, y + 7, color);
    }

    private static void drawExternalIcon(GuiGraphicsExtractor g, int x, int y, int color) {
        g.fill(x, y + 2, x + 1, y + 8, color);
        g.fill(x, y + 7, x + 6, y + 8, color);
        g.fill(x + 1, y + 6, x + 2, y + 7, color);
        g.fill(x + 4, y + 1, x + 8, y + 2, color);
        g.fill(x + 7, y + 1, x + 8, y + 6, color);
        g.fill(x + 4, y + 3, x + 6, y + 5, color);
        g.fill(x + 5, y + 2, x + 7, y + 4, color);
    }

    private String animatedText(String animatedKey, String plainKey) {
        int dots = (int) ((System.currentTimeMillis() / 350L) % 4L);
        if (dots == 0) {
            return tr(plainKey);
        }
        return tr(plainKey) + ".".repeat(dots);
    }

    /**
     * Handles a mouse press in overlay coordinates. Returns true when the overlay consumed the click.
     */
    public boolean mouseClicked(double mouseX, double mouseY, boolean primaryButton, Screen host, int guiWidth, int guiHeight) {
        if (!primaryButton) {
            return false;
        }
        computeGeometry(guiWidth, guiHeight);
        if (!overlay.contains(mouseX, mouseY)) {
            return false;
        }
        if (gesture != Gesture.NONE) {
            cancelGesture(true);
        }

        if (arrangeMode) {
            pressMouseX = mouseX;
            pressMouseY = mouseY;
            gestureStartRect = overlay;
            int arrangeEdges = resizeEdgesAt(mouseX, mouseY);
            if (arrangeEdges != 0) {
                gesture = Gesture.RESIZE;
                resizeEdges = arrangeEdges;
            } else {
                gesture = Gesture.MOVE;
                resizeEdges = 0;
            }
            TubeOverlayClient.LOGGER.info("Arrange press at {},{}: {} from {},{},{}x{}",
                    mouseX, mouseY, gesture, overlay.x(), overlay.y(), overlay.w(), overlay.h());
            return true;
        }

        boolean active = playback.hasActiveItem();
        if (closeRect.contains(mouseX, mouseY)) {
            if (active) {
                playback.stopAndClear();
            }
            return true;
        }

        if (!active && primaryRect.contains(mouseX, mouseY)) {
            if (searchOpener != null) {
                searchOpener.accept(host);
            }
            return true;
        }

        if (playback.isSeekable() && seekHitRect.contains(mouseX, mouseY)) {
            gesture = Gesture.SEEK;
            scrubFraction = fractionFor(mouseX);
            return true;
        }

        if (playRect.contains(mouseX, mouseY)) {
            if (!active) {
                if (searchOpener != null) {
                    searchOpener.accept(host);
                }
            } else {
                playback.togglePlayPause();
            }
            return true;
        }

        if (audioRect.contains(mouseX, mouseY)) {
            if (playback.canToggleAudioOnly()) {
                playback.toggleAudioOnly();
            }
            return true;
        }

        if (browserRect.contains(mouseX, mouseY)) {
            if (playback.hasActiveItem()) {
                playback.openInBrowser();
            }
            return true;
        }

        int edges = resizeEdgesAt(mouseX, mouseY);
        pressMouseX = mouseX;
        pressMouseY = mouseY;
        gestureStartRect = overlay;
        if (edges != 0) {
            gesture = Gesture.RESIZE;
            resizeEdges = edges;
        } else {
            gesture = Gesture.MOVE;
            resizeEdges = 0;
        }
        return true;
    }

    private int resizeEdgesAt(double mouseX, double mouseY) {
        int edges = 0;
        if (mouseX - overlay.x() <= EDGE) {
            edges |= 4; // west
        } else if (overlay.right() - mouseX <= EDGE) {
            edges |= 8; // east
        }
        if (mouseY - overlay.y() <= EDGE) {
            edges |= 1; // north
        } else if (overlay.bottom() - mouseY <= EDGE) {
            edges |= 2; // south
        }
        return edges;
    }

    private double fractionFor(double mouseX) {
        if (seekTrackWidth <= 0) {
            return 0.0;
        }
        return Math.max(0.0, Math.min(1.0, (mouseX - seekTrackX) / (double) seekTrackWidth));
    }

    /**
     * Handles a mouse drag. Returns true while the overlay owns the gesture.
     */
    public boolean mouseDragged(double mouseX, double mouseY, int guiWidth, int guiHeight) {
        if (gesture == Gesture.NONE) {
            return false;
        }
        if (gesture == Gesture.SEEK) {
            scrubFraction = fractionFor(mouseX);
            return true;
        }
        if (gestureStartRect == null) {
            gesture = Gesture.NONE;
            return false;
        }

        int sw = Math.max(1, guiWidth);
        int sh = Math.max(1, guiHeight);
        OverlayLayout.Rect start = gestureStartRect;
        double dx = mouseX - pressMouseX;
        double dy = mouseY - pressMouseY;

        if (gesture == Gesture.MOVE) {
            int nx = (int) Math.round(start.x() + dx);
            int ny = (int) Math.round(start.y() + dy);
            OverlayLayout.Rect moved = OverlayLayout.clampRect(nx, ny, start.w(), start.h(), sw, sh);
            config.setLayout(OverlayLayout.fromRect(moved, sw, sh));
            return true;
        }

        int minW = Math.min(OverlayLayout.MIN_PIXEL_WIDTH, sw);
        int minH = Math.min(OverlayLayout.MIN_PIXEL_HEIGHT, sh);
        int newX = start.x();
        int newY = start.y();
        int newW = start.w();
        int newH = start.h();

        if ((resizeEdges & 4) != 0) {
            int nx = clampInt((int) Math.round(start.x() + dx), 0, start.right() - minW);
            newX = nx;
            newW = start.right() - nx;
        } else if ((resizeEdges & 8) != 0) {
            int nr = clampInt((int) Math.round(start.right() + dx), start.x() + minW, sw);
            newW = nr - start.x();
        }
        if ((resizeEdges & 1) != 0) {
            int ny = clampInt((int) Math.round(start.y() + dy), 0, start.bottom() - minH);
            newY = ny;
            newH = start.bottom() - ny;
        } else if ((resizeEdges & 2) != 0) {
            int nb = clampInt((int) Math.round(start.bottom() + dy), start.y() + minH, sh);
            newH = nb - start.y();
        }

        OverlayLayout.Rect resized = OverlayLayout.clampRect(newX, newY, newW, newH, sw, sh);
        config.setLayout(OverlayLayout.fromRect(resized, sw, sh));
        return true;
    }

    /**
     * Handles a mouse release. Returns true when the overlay owned the gesture.
     */
    public boolean mouseReleased(double mouseX, double mouseY, boolean primaryButton, int guiWidth, int guiHeight) {
        if (!primaryButton || gesture == Gesture.NONE) {
            return false;
        }
        Gesture finished = gesture;
        if (finished == Gesture.SEEK) {
            double fraction = fractionFor(mouseX);
            gesture = Gesture.NONE;
            playback.seekToFraction(fraction);
            return true;
        }
        gesture = Gesture.NONE;
        resizeEdges = 0;
        gestureStartRect = null;
        config.save();
        computeGeometry(guiWidth, guiHeight);
        return true;
    }

    /**
     * Aborts an in-progress drag, for example when the host screen closes. Layout changes made
     * so far are kept and saved.
     */
    public void cancelGesture(boolean save) {
        if (gesture == Gesture.NONE) {
            return;
        }
        Gesture cancelled = gesture;
        gesture = Gesture.NONE;
        resizeEdges = 0;
        gestureStartRect = null;
        if (save && (cancelled == Gesture.MOVE || cancelled == Gesture.RESIZE)) {
            config.save();
        }
    }

    private static int clampInt(int value, int min, int max) {
        if (max < min) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    public static String formatTime(long milliseconds) {
        long totalSeconds = Math.max(0L, milliseconds / 1000L);
        long hours = totalSeconds / 3600L;
        long minutes = (totalSeconds % 3600L) / 60L;
        long seconds = totalSeconds % 60L;
        if (hours > 0L) {
            return hours + ":" + String.format(Locale.ROOT, "%02d:%02d", minutes, seconds);
        }
        return minutes + ":" + String.format(Locale.ROOT, "%02d", seconds);
    }

    public static String fitEllipsis(Font font, String text, int maxWidth) {
        if (text == null) {
            return "";
        }
        if (maxWidth <= 0) {
            return "";
        }
        if (font.width(text) <= maxWidth) {
            return text;
        }
        String ellipsis = "...";
        int ellipsisWidth = font.width(ellipsis);
        if (maxWidth <= ellipsisWidth) {
            return font.plainSubstrByWidth(text, maxWidth);
        }
        return font.plainSubstrByWidth(text, maxWidth - ellipsisWidth) + ellipsis;
    }

    public static List<String> wrap(Font font, String text, int maxWidth, int maxLines) {
        List<String> lines = new ArrayList<>();
        if (text == null || maxLines <= 0 || maxWidth <= 0) {
            return lines;
        }
        String normalized = text.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ').trim();
        if (normalized.isEmpty()) {
            return lines;
        }
        String[] words = normalized.split(" +");
        StringBuilder current = new StringBuilder();
        boolean cut = false;
        for (String word : words) {
            String candidate = current.length() == 0 ? word : current + " " + word;
            if (font.width(candidate) <= maxWidth) {
                current.setLength(0);
                current.append(candidate);
                continue;
            }
            if (current.length() > 0) {
                lines.add(current.toString());
                current.setLength(0);
                if (lines.size() >= maxLines) {
                    cut = true;
                    break;
                }
            }
            String remaining = word;
            while (font.width(remaining) > maxWidth) {
                String prefix = font.plainSubstrByWidth(remaining, maxWidth);
                if (prefix.isEmpty()) {
                    prefix = remaining.substring(0, 1);
                }
                lines.add(prefix);
                remaining = remaining.substring(prefix.length());
                if (lines.size() >= maxLines) {
                    cut = !remaining.isEmpty();
                    break;
                }
            }
            if (cut) {
                break;
            }
            if (!remaining.isEmpty()) {
                current.append(remaining);
            }
        }
        if (!cut && lines.size() < maxLines && current.length() > 0) {
            lines.add(current.toString());
        } else if (!cut && lines.size() >= maxLines && current.length() > 0) {
            cut = true;
        }
        if (lines.size() > maxLines) {
            lines = new ArrayList<>(lines.subList(0, maxLines));
            cut = true;
        }
        if (cut && !lines.isEmpty()) {
            int lastIndex = lines.size() - 1;
            lines.set(lastIndex, fitEllipsis(font, lines.get(lastIndex) + "...", maxWidth));
        }
        return lines;
    }

    private static String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }
}
