package dev.tubeoverlay.screen;

import dev.tubeoverlay.TubeOverlayClient;
import dev.tubeoverlay.config.TubeOverlayConfig;
import dev.tubeoverlay.oauth.OAuthManager;
import dev.tubeoverlay.overlay.OverlayController;
import dev.tubeoverlay.playback.PlaybackManager;
import dev.tubeoverlay.youtube.SearchService;
import dev.tubeoverlay.youtube.YouTubeClient;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

/**
 * Search-only YouTube modal. Shows an OAuth sign-in control, a query field, and
 * a vertical list of results. There is no home feed, recommendation shelf, or Shorts shelf.
 */
public final class SearchScreen extends Screen {
    private static final int SEARCH_ROW_Y = 44;
    private static final int LIST_TOP = 72;
    private static final int LIST_HEADER_HEIGHT = 20;
    private static final int ROW_HEIGHT = 48;
    private static final int SCROLLBAR_WIDTH = 8;

    private final Screen parent;
    private final TubeOverlayConfig config;
    private final OAuthManager oauth;
    private final SearchService search;
    private final PlaybackManager playback;
    private final OverlayController overlay;

    private EditBox searchBox;
    private Button searchButton;
    private Button prevButton;
    private Button nextButton;
    private Button authButton;
    private Button arrangeButton;
    private Button settingsButton;
    private Button closeButton;

    private int panelWidth;
    private int panelX;
    private int listBottom;
    private int rowsTop;
    private int rowsBottom;
    private int footerButtonY;

    private String queryText = "";
    private String submittedQuery = "";
    private String activeToken = "";
    private String nextPageToken = "";
    private final Deque<String> previousTokens = new ArrayDeque<>();
    private final List<YouTubeClient.SearchResult> results = new ArrayList<>();
    private boolean searching;
    private String errorMessage = "";
    private double scrollOffset;
    private int requestSequence;
    private String pendingTitle = "";
    private String handoffUrl = "";
    private long lastOpenMs;
    private OAuthManager.State lastAuthState = OAuthManager.State.NOT_CONFIGURED;

    public SearchScreen(Screen parent, TubeOverlayConfig config, OAuthManager oauth, SearchService search, PlaybackManager playback, OverlayController overlay) {
        super(Component.translatable("tubeoverlay.search.title"));
        this.parent = parent;
        this.config = config;
        this.oauth = oauth;
        this.search = search;
        this.playback = playback;
        this.overlay = overlay;
    }

    @Override
    protected void init() {
        computeLayout();
        TubeOverlayClient.LOGGER.info("Search screen opened: gui {}x{}, list {}..{}, rows {}..{}",
                this.width, this.height, LIST_TOP, listBottom, rowsTop, rowsBottom);
        lastAuthState = oauth.status().state();

        int searchW = 58;
        int arrangeW = 52;
        int settingsW = 54;
        int gap = 4;
        int boxW = Math.max(40, panelWidth - (searchW + arrangeW + settingsW + gap * 4));

        searchBox = new EditBox(this.font, panelX, SEARCH_ROW_Y, boxW, 20, Component.translatable("tubeoverlay.search.hint"));
        searchBox.setHint(Component.translatable("tubeoverlay.search.hint"));
        searchBox.setMaxLength(200);
        searchBox.setValue(queryText);
        addRenderableWidget(searchBox);

        int buttonX = panelX + boxW + gap;
        searchButton = Button.builder(Component.translatable("tubeoverlay.search.search"), b -> triggerSearch())
                .bounds(buttonX, SEARCH_ROW_Y, searchW, 20)
                .build();
        addRenderableWidget(searchButton);
        buttonX += searchW + gap;

        arrangeButton = Button.builder(Component.translatable("tubeoverlay.search.arrange"), b -> openArrange())
                .bounds(buttonX, SEARCH_ROW_Y, arrangeW, 20)
                .tooltip(Tooltip.create(Component.translatable("tubeoverlay.search.arrange.tooltip")))
                .build();
        addRenderableWidget(arrangeButton);
        buttonX += arrangeW + gap;

        settingsButton = Button.builder(Component.translatable("tubeoverlay.search.settings"), b -> openSettings())
                .bounds(buttonX, SEARCH_ROW_Y, settingsW, 20)
                .build();
        addRenderableWidget(settingsButton);

        authButton = Button.builder(Component.empty(), b -> onAuthPressed())
                .bounds(panelX + panelWidth - 100, 21, 100, 18)
                .build();
        addRenderableWidget(authButton);

        prevButton = Button.builder(Component.translatable("tubeoverlay.search.previous"), b -> requestPreviousPage())
                .bounds(panelX, footerButtonY, 72, 18)
                .build();
        addRenderableWidget(prevButton);
        nextButton = Button.builder(Component.translatable("tubeoverlay.search.next"), b -> requestNextPage())
                .bounds(panelX + 76, footerButtonY, 72, 18)
                .build();
        addRenderableWidget(nextButton);
        closeButton = Button.builder(Component.translatable("tubeoverlay.search.close"), b -> onClose())
                .bounds(panelX + panelWidth - 72, footerButtonY, 72, 18)
                .build();
        addRenderableWidget(closeButton);

        searchBox.setResponder(value -> {
            queryText = value == null ? "" : value;
            updateControls();
        });
        setInitialFocus(searchBox);
        updateControls();
    }

    private void computeLayout() {
        panelWidth = Math.max(200, Math.min(540, this.width - 16));
        panelX = (this.width - panelWidth) / 2;
        footerButtonY = Math.max(LIST_TOP + 40, this.height - 28);
        listBottom = footerButtonY - 8;
        rowsTop = LIST_TOP + LIST_HEADER_HEIGHT;
        rowsBottom = Math.max(rowsTop + 1, listBottom - 4);
    }

    private void openSettings() {
        this.minecraft.setScreenAndShow(new SettingsScreen(this, config, oauth, playback));
    }

    private void openArrange() {
        this.minecraft.setScreenAndShow(new ArrangeOverlayScreen(this, config, overlay));
    }

    @Override
    public void tick() {
        super.tick();
        updatePendingPlayback();
        updateControls();
    }

    private void updateControls() {
        OAuthManager.Status status = oauth.status();
        OAuthManager.State state = status.state();
        if (lastAuthState == OAuthManager.State.SIGNED_IN && state != OAuthManager.State.SIGNED_IN) {
            // Signed out or session expired. Do not keep showing results for a removed session.
            requestSequence++;
            searching = false;
            results.clear();
            nextPageToken = "";
            activeToken = "";
            previousTokens.clear();
            submittedQuery = "";
            scrollOffset = 0;
            errorMessage = "";
            handoffUrl = "";
        }
        lastAuthState = state;

        if (authButton != null) {
            String key = switch (state) {
                case SIGNED_IN -> "tubeoverlay.search.sign_out";
                case AWAITING_BROWSER, EXCHANGING -> "tubeoverlay.search.cancel_sign_in";
                default -> "tubeoverlay.search.sign_in";
            };
            authButton.setMessage(Component.translatable(key));
            authButton.active = state != OAuthManager.State.NOT_CONFIGURED;
            if (state == OAuthManager.State.NOT_CONFIGURED) {
                authButton.setTooltip(Tooltip.create(Component.translatable("tubeoverlay.search.credentials_tooltip")));
            } else {
                authButton.setTooltip(null);
            }
        }

        boolean ready = canSearch();
        if (searchButton != null) {
            searchButton.active = ready && !searching && searchBox != null && !searchBox.getValue().trim().isEmpty();
        }
        if (prevButton != null) {
            prevButton.active = ready && !searching && !previousTokens.isEmpty();
        }
        if (nextButton != null) {
            nextButton.active = ready && !searching && !nextPageToken.isBlank();
        }
    }

    /**
     * Tells the user which credential is missing.
     */
    private String needCredentialMessage() {
        if (config.hasOAuthCredentials()) {
            return tr("tubeoverlay.search.need_signin");
        }
        return tr("tubeoverlay.search.need_api_key");
    }

    private void onAuthPressed() {
        OAuthManager.State state = oauth.status().state();
        if (state == OAuthManager.State.SIGNED_IN) {
            oauth.signOut();
            requestSequence++;
            searching = false;
            results.clear();
            nextPageToken = "";
            activeToken = "";
            previousTokens.clear();
            submittedQuery = "";
            scrollOffset = 0;
            errorMessage = "";
            handoffUrl = "";
        } else if (state == OAuthManager.State.AWAITING_BROWSER || state == OAuthManager.State.EXCHANGING) {
            oauth.cancelSignIn();
        } else {
            oauth.startSignIn();
        }
        updateControls();
    }

    /**
     * An API key is enough for public search. Signing in is optional and used only when no key is saved.
     */
    private boolean canSearch() {
        return config.ytDlpSearch || config.hasApiKey()
                || (oauth.status().state() == OAuthManager.State.SIGNED_IN && oauth.hasSession());
    }

    private void triggerSearch() {
        String query = searchBox == null ? "" : searchBox.getValue().trim();
        if (query.isEmpty()) {
            errorMessage = tr("tubeoverlay.search.empty_query");
            return;
        }
        if (!canSearch()) {
            errorMessage = needCredentialMessage();
            return;
        }
        if (searching) {
            return;
        }
        int sequence = ++requestSequence;
        searching = true;
        errorMessage = "";
        submittedQuery = query;
        activeToken = "";
        nextPageToken = "";
        previousTokens.clear();
        results.clear();
        scrollOffset = 0;
        handoffUrl = "";
        updateControls();

        TubeOverlayClient.LOGGER.info("Search started (yt-dlp mode: {})", search.usesYtDlp());
        search.search(query).whenComplete((page, error) -> {
            if (this.minecraft == null) {
                return;
            }
            this.minecraft.execute(() -> {
                if (sequence != requestSequence) {
                    return;
                }
                searching = false;
                if (error != null) {
                    errorMessage = rootMessage(error);
                    TubeOverlayClient.LOGGER.warn("Search failed: {}", errorMessage);
                } else if (page != null) {
                    applyPage(page);
                    TubeOverlayClient.LOGGER.info("Search finished: {} results, next page token present: {}",
                            page.results().size(), page.hasMore());
                }
                updateControls();
            });
        });
    }

    private void requestNextPage() {
        if (nextPageToken.isBlank() || searching || submittedQuery.isBlank() || !canSearch()) {
            return;
        }
        requestPage(nextPageToken, true);
    }

    private void requestPreviousPage() {
        if (previousTokens.isEmpty() || searching || submittedQuery.isBlank() || !canSearch()) {
            return;
        }
        String token = previousTokens.pop();
        requestPage(token, false);
    }

    private void requestPage(String token, boolean movingForward) {
        int sequence = ++requestSequence;
        searching = true;
        errorMessage = "";
        if (movingForward) {
            previousTokens.push(activeToken);
        }
        updateControls();

        search.search(submittedQuery, token).whenComplete((page, error) -> {
            if (this.minecraft == null) {
                return;
            }
            this.minecraft.execute(() -> {
                if (sequence != requestSequence) {
                    return;
                }
                searching = false;
                if (error != null) {
                    if (movingForward) {
                        if (!previousTokens.isEmpty()) {
                            previousTokens.pop();
                        }
                    } else {
                        previousTokens.push(token);
                    }
                    errorMessage = rootMessage(error);
                    TubeOverlayClient.LOGGER.warn("Search page failed: {}", errorMessage);
                } else if (page != null) {
                    activeToken = token;
                    applyPage(page);
                    TubeOverlayClient.LOGGER.info("Search page finished: {} results", page.results().size());
                }
                updateControls();
            });
        });
    }

    private void applyPage(YouTubeClient.SearchPage page) {
        results.clear();
        results.addAll(page.results());
        nextPageToken = page.nextPageToken();
        scrollOffset = 0;
    }

    /**
     * Starts the result and keeps this screen open while the stream resolves, so the click
     * always shows a result: the video, the browser handoff, or an error message.
     */
    private void playResult(YouTubeClient.SearchResult item) {
        pendingTitle = "";
        handoffUrl = "";
        errorMessage = "";
        TubeOverlayClient.LOGGER.info("Opening result {} ({})", item.videoId(), item.title());
        lastOpenMs = System.currentTimeMillis();
        playback.play(item);
        if (playback.state() == PlaybackManager.State.IDLE) {
            errorMessage = tr("tubeoverlay.search.play_failed");
            return;
        }
        if (playback.state() == PlaybackManager.State.ERROR) {
            errorMessage = playback.errorMessage();
            return;
        }
        if (playback.state() == PlaybackManager.State.HANDOFF) {
            // Keep this screen open with the address, so a click always shows a result even
            // when the browser starts slowly or stays behind the game window.
            handoffUrl = playback.watchUrl();
            updateControls();
            return;
        }
        pendingTitle = item.title();
        updateControls();
    }

    /**
     * Closes the screen once playback started, or shows the failure while the screen is open.
     * The direct path resolves the stream and then waits for its first frame, so both
     * RESOLVING and BUFFERING keep this screen open with the opening indicator.
     */
    private void updatePendingPlayback() {
        if (pendingTitle.isBlank()) {
            return;
        }
        PlaybackManager.State state = playback.state();
        if (state == PlaybackManager.State.RESOLVING || state == PlaybackManager.State.BUFFERING) {
            return;
        }
        pendingTitle = "";
        if (state == PlaybackManager.State.ERROR) {
            String message = playback.errorMessage();
            errorMessage = message == null || message.isBlank() ? tr("tubeoverlay.search.play_failed") : message;
            TubeOverlayClient.LOGGER.warn("Playback failed to start: {}", errorMessage);
            updateControls();
            return;
        }
        if (state == PlaybackManager.State.IDLE) {
            errorMessage = tr("tubeoverlay.search.play_failed");
            updateControls();
            return;
        }
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public void onClose() {
        requestSequence++;
        searching = false;
        handoffUrl = "";
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (searchBox != null && searchBox.isFocused() && event.isConfirmation()) {
            triggerSearch();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        // Minecraft 26.4.1 remaps the left button to id 1, so use isLeftMouse() rather than
        // comparing the raw button id with 0.
        boolean primary = event.isLeftMouse();
        // Logged before any work, so the game log always shows that a press arrived.
        TubeOverlayClient.LOGGER.info("Search press at {},{} button {} primary {}", event.x(), event.y(),
                event.button(), primary);
        computeLayout();
        int index = rowIndexAt(event.x(), event.y(), panelX, panelWidth, rowsTop, rowsBottom,
                scrollOffset, results.size());
        if (primary && index >= 0 && isOverBanner(event.y())) {
            // The handoff or error banner is painted over the bottom of the list, so a press
            // there must not start the row hidden underneath it.
            index = -1;
        }
        if (primary && index >= 0) {
            TubeOverlayClient.LOGGER.info("Search click at {},{} hit row {} of {} ({}), state {}",
                    event.x(), event.y(), index, results.size(), submittedQuery, playback.state());
            // Ignore a second press for a moment, so a double click does not start the work twice.
            if (System.currentTimeMillis() - lastOpenMs < 1200L) {
                return true;
            }
            playResult(results.get(index));
            return true;
        }
        if (primary && event.x() >= panelX && event.x() < panelX + panelWidth
                && event.y() >= LIST_TOP && event.y() < listBottom) {
            if (TubeOverlayClient.LOGGER.isInfoEnabled()) {
                TubeOverlayClient.LOGGER.info("Search click at {},{} inside the list but not on a row",
                        event.x(), event.y());
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    /**
     * The handoff or error banner is drawn over the bottom 14 pixels of the results list.
     */
    private boolean isOverBanner(double mouseY) {
        boolean visible = !results.isEmpty() && (!handoffUrl.isBlank() || !errorMessage.isBlank());
        return isOverBanner(mouseY, rowsBottom, visible);
    }

    /**
     * True when a mouse position is on a visible handoff or error banner. Clicks there must
     * not reach the row hidden underneath. Public for tests.
     */
    public static boolean isOverBanner(double mouseY, int rowsBottom, boolean bannerVisible) {
        return bannerVisible && mouseY >= rowsBottom - 14 && mouseY < rowsBottom;
    }

    /**
     * Maps a mouse position to a result row. Returns -1 when the position is not on a row.
     * Public for tests.
     */
    public static int rowIndexAt(
            double mouseX,
            double mouseY,
            int panelX,
            int panelWidth,
            int rowsTop,
            int rowsBottom,
            double scrollOffset,
            int rowCount
    ) {
        if (rowCount <= 0 || mouseY < rowsTop || mouseY >= rowsBottom) {
            return -1;
        }
        int rowWidth = panelWidth - 12;
        if (mouseX < panelX + 2 || mouseX >= panelX + 2 + rowWidth) {
            return -1;
        }
        int index = (int) Math.floor((mouseY - rowsTop + scrollOffset) / ROW_HEIGHT);
        return index >= 0 && index < rowCount ? index : -1;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        computeLayout();
        if (mouseX >= panelX && mouseX < panelX + panelWidth && mouseY >= rowsTop && mouseY < rowsBottom) {
            double viewportHeight = Math.max(1, rowsBottom - rowsTop);
            double contentHeight = results.size() * (double) ROW_HEIGHT;
            double maxScroll = Math.max(0.0, contentHeight - viewportHeight);
            scrollOffset = Math.max(0.0, Math.min(maxScroll, scrollOffset - verticalAmount * 30.0));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        super.extractRenderState(graphics);
        computeLayout();

        // Header text.
        graphics.text(this.font, tr("tubeoverlay.search.heading"), panelX, 10, 0xFFFFFFFF);
        OAuthManager.Status status = oauth.status();
        boolean apiKeyMode = config.hasApiKey();
        String statusLine;
        int statusColor;
        if (config.ytDlpSearch) {
            statusLine = tr("tubeoverlay.search.status_ytdlp");
            statusColor = 0xFF7DE08B;
        } else if (apiKeyMode && status.state() != OAuthManager.State.SIGNED_IN) {
            statusLine = tr("tubeoverlay.search.status_api_key");
            statusColor = 0xFF7DE08B;
        } else {
            statusLine = status.message();
            if (statusLine == null || statusLine.isBlank()) {
                statusLine = switch (status.state()) {
                    case SIGNED_IN -> tr("tubeoverlay.search.status_signed_in");
                    case NOT_CONFIGURED -> tr("tubeoverlay.search.status_not_configured");
                    default -> tr("tubeoverlay.search.status_signed_out");
                };
            }
            statusColor = switch (status.state()) {
                case SIGNED_IN -> 0xFF7DE08B;
                case ERROR -> 0xFFFF8A8A;
                case AWAITING_BROWSER, EXCHANGING -> 0xFFFFD45C;
                default -> 0xFFB8B8B8;
            };
        }
        int statusMax = Math.max(20, panelWidth - 108);
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, statusLine, statusMax), panelX, 27, statusColor);

        // Results panel.
        int listHeight = Math.max(1, listBottom - LIST_TOP);
        graphics.fill(panelX - 1, LIST_TOP - 1, panelX + panelWidth + 1, listBottom + 1, 0xE0000000);
        graphics.fill(panelX, LIST_TOP, panelX + panelWidth, listBottom, 0xE8141218);
        graphics.fill(panelX, LIST_TOP, panelX + panelWidth, LIST_TOP + 1, 0xFF7A7A7A);
        graphics.fill(panelX, LIST_TOP, panelX + 1, listBottom, 0xFF7A7A7A);
        graphics.fill(panelX + panelWidth - 1, LIST_TOP, panelX + panelWidth, listBottom, 0xFF2E2E2E);
        graphics.fill(panelX, listBottom - 1, panelX + panelWidth, listBottom, 0xFF2E2E2E);
        graphics.fill(panelX + 1, LIST_TOP + LIST_HEADER_HEIGHT - 1, panelX + panelWidth - 1, LIST_TOP + LIST_HEADER_HEIGHT, 0xFF34303A);

        String listHeader = listHeaderText();
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, listHeader, panelWidth - 12), panelX + 6, LIST_TOP + 6, 0xFFE0E0E0);

        if (results.isEmpty()) {
            drawEmptyState(graphics, rowsTop, rowsBottom, panelWidth);
        } else {
            drawResults(graphics);
        }
    }

    private String listHeaderText() {
        if (searching) {
            return tr("tubeoverlay.search.searching");
        }
        if (!pendingTitle.isBlank()) {
            return tr("tubeoverlay.search.opening", pendingTitle);
        }
        if (!submittedQuery.isBlank()) {
            if (!results.isEmpty()) {
                return tr("tubeoverlay.search.results_header", results.size(), previousTokens.size() + 1, submittedQuery);
            }
            if (errorMessage.isBlank()) {
                return tr("tubeoverlay.search.no_results", submittedQuery);
            }
        }
        return tr("tubeoverlay.search.list_title");
    }

    private void drawEmptyState(GuiGraphicsExtractor graphics, int top, int bottom, int width) {
        int centerX = panelX + width / 2;
        int textWidth = Math.max(20, width - 28);
        int y = top + 8;
        if (searching) {
            graphics.centeredText(this.font, tr("tubeoverlay.search.searching"), centerX, Math.max(top + 8, (top + bottom) / 2 - 4), 0xFFFFD45C);
            return;
        }
        if (!errorMessage.isBlank()) {
            int maxLines = Math.max(1, (bottom - top - 12) / 10);
            for (String line : OverlayController.wrap(this.font, errorMessage, textWidth, maxLines)) {
                graphics.centeredText(this.font, line, centerX, y, 0xFFFFA0A0);
                y += 10;
            }
            return;
        }
        if (!submittedQuery.isBlank()) {
            graphics.centeredText(this.font, tr("tubeoverlay.search.no_results", submittedQuery), centerX, Math.max(top + 8, (top + bottom) / 2 - 4), 0xFFB8B8B8);
            return;
        }
        boolean configured = config.ytDlpSearch || config.hasApiKey() || oauth.hasCredentials();
        String hint = tr(configured ? "tubeoverlay.search.empty_hint" : "tubeoverlay.search.empty_hint_not_configured");
        int maxLines = Math.max(1, (bottom - top - 12) / 10);
        int startY = Math.max(top + 8, (top + bottom) / 2 - (Math.min(3, maxLines) * 10) / 2);
        for (String line : OverlayController.wrap(this.font, hint, textWidth, Math.min(4, maxLines))) {
            graphics.centeredText(this.font, line, centerX, startY, 0xFFB8B8B8);
            startY += 10;
        }
        if (errorMessage.isBlank()) {
            y = startY + 3;
            if (y + 9 < bottom) {
                String tip = canSearch() ? tr("tubeoverlay.search.empty_tip") : needCredentialMessage();
                graphics.centeredText(this.font, OverlayController.fitEllipsis(this.font, tip, textWidth), centerX, y, canSearch() ? 0xFF8F8F8F : 0xFFFFD45C);
            }
        }
    }

    private void drawResults(GuiGraphicsExtractor graphics) {
        int rowX = panelX + 2;
        int rowWidth = panelWidth - 12;
        int viewportHeight = Math.max(1, rowsBottom - rowsTop);
        int contentHeight = results.size() * ROW_HEIGHT;
        double maxScroll = Math.max(0.0, contentHeight - viewportHeight);
        scrollOffset = Math.max(0.0, Math.min(maxScroll, scrollOffset));
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();

        graphics.enableScissor(panelX + 1, rowsTop, panelX + panelWidth - 1, rowsBottom);
        for (int i = 0; i < results.size(); i++) {
            int rowY = rowsTop + i * ROW_HEIGHT - (int) Math.round(scrollOffset);
            if (rowY + ROW_HEIGHT <= rowsTop || rowY >= rowsBottom) {
                continue;
            }
            boolean hovered = mouseX >= rowX && mouseX < rowX + rowWidth && mouseY >= rowY && mouseY < rowY + ROW_HEIGHT;
            drawResultRow(graphics, results.get(i), i, rowX, rowY, rowWidth, hovered);
        }
        graphics.disableScissor();

        if (contentHeight > viewportHeight) {
            int trackX = panelX + panelWidth - SCROLLBAR_WIDTH + 1;
            int trackY = rowsTop + 1;
            int trackH = viewportHeight - 2;
            graphics.fill(trackX, trackY, trackX + 4, trackY + trackH, 0xFF252329);
            int thumbH = Math.max(16, (int) Math.round(trackH * (viewportHeight / (double) contentHeight)));
            int thumbY = trackY + (int) Math.round((trackH - thumbH) * (scrollOffset / maxScroll));
            graphics.fill(trackX, thumbY, trackX + 4, thumbY + thumbH, 0xFF8A8690);
        }

        boolean handoff = !handoffUrl.isBlank();
        String banner = handoff ? tr("tubeoverlay.search.opened_browser", handoffUrl) : errorMessage;
        if (!banner.isBlank()) {
            int bannerHeight = 14;
            int bannerTop = Math.max(rowsTop, rowsBottom - bannerHeight);
            graphics.fill(panelX + 1, bannerTop, panelX + panelWidth - 1, rowsBottom, 0xEE1E0D10);
            graphics.fill(panelX + 1, bannerTop, panelX + panelWidth - 1, bannerTop + 1,
                    handoff ? 0xFF3E6B45 : 0xFF7A2A2A);
            graphics.text(this.font,
                    OverlayController.fitEllipsis(this.font, banner, panelWidth - 16),
                    panelX + 7, bannerTop + 3, handoff ? 0xFF9BF0A6 : 0xFFFFA0A0);
        }
    }

    private void drawResultRow(GuiGraphicsExtractor graphics, YouTubeClient.SearchResult item, int index, int rowX, int rowY, int rowWidth, boolean hovered) {
        int top = rowY + 1;
        int bottom = rowY + ROW_HEIGHT - 1;
        graphics.fill(rowX, top, rowX + rowWidth, bottom, hovered ? 0xFF36313C : (index % 2 == 0 ? 0xFF201D24 : 0xFF1A181E));
        if (hovered) {
            graphics.fill(rowX, top, rowX + 2, bottom, 0xFFFF4747);
            graphics.fill(rowX, top, rowX + rowWidth, top + 1, 0xFF77717D);
        }
        graphics.fill(rowX, bottom - 1, rowX + rowWidth, bottom, 0xFF34303A);

        OverlayController.drawYouTubeBadge(graphics, rowX + 5, top + 6);

        int textX = rowX + 22;
        int rightEdge = rowX + rowWidth - 6;
        String duration = item.durationSeconds() > 0L ? OverlayController.formatTime(item.durationSeconds() * 1000L) : "";
        int durationWidth = duration.isEmpty() ? 0 : this.font.width(duration);
        if (!duration.isEmpty()) {
            graphics.text(this.font, duration, rightEdge - durationWidth, top + 6, 0xFFB8B8B8);
        }
        int titleWidth = Math.max(10, rightEdge - textX - (duration.isEmpty() ? 0 : durationWidth + 6));
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, item.title(), titleWidth), textX, top + 6, hovered ? 0xFFFFFFFF : 0xFFF0F0F0);

        String views = item.viewCount() > 0L ? tr("tubeoverlay.search.views", compactCount(item.viewCount())) : "";
        int viewsWidth = views.isEmpty() ? 0 : this.font.width(views);
        if (!views.isEmpty()) {
            graphics.text(this.font, views, rightEdge - viewsWidth, top + 19, 0xFF8F8F8F);
        }
        int metaWidth = Math.max(10, rightEdge - textX - (views.isEmpty() ? 0 : viewsWidth + 6));
        String meta = item.channelTitle();
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, meta, metaWidth), textX, top + 19, 0xFFA8A8A8);

        int descWidth = Math.max(10, rowWidth - 28);
        String description = item.description() == null || item.description().isBlank()
                ? tr("tubeoverlay.search.no_description")
                : item.description();
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, description, descWidth), textX, top + 32, 0xFF7F7F7F);
    }

    private static String compactCount(long value) {
        if (value >= 1_000_000_000L) {
            return String.format(Locale.ROOT, "%.1fB", value / 1_000_000_000.0);
        }
        if (value >= 1_000_000L) {
            return String.format(Locale.ROOT, "%.1fM", value / 1_000_000.0);
        }
        if (value >= 1_000L) {
            return String.format(Locale.ROOT, "%.1fK", value / 1_000.0);
        }
        return String.valueOf(value);
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        while ((current instanceof CompletionException || current instanceof ExecutionException) && current.getCause() != null) {
            current = current.getCause();
        }
        String message = current.getMessage();
        if (message == null || message.isBlank()) {
            message = current.getClass().getSimpleName();
        }
        TubeOverlayClient.LOGGER.debug("Search request failed: {}", message);
        return message;
    }

    private static String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }
}
