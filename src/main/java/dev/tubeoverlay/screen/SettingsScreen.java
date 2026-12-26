package dev.tubeoverlay.screen;

import dev.tubeoverlay.config.TubeOverlayConfig;
import dev.tubeoverlay.oauth.OAuthManager;
import dev.tubeoverlay.overlay.OverlayController;
import dev.tubeoverlay.playback.PlaybackManager;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;

import java.util.List;

/**
 * Local settings screen. Changes are kept as a draft until Save is pressed.
 */
public final class SettingsScreen extends Screen {
    private static final int[] MAX_HEIGHTS = {240, 360, 480, 720, 1080};
    private static final int MIN_PANEL_HEIGHT = 200;
    private static final int MAX_PANEL_HEIGHT = 210;

    private final Screen parent;
    private final TubeOverlayConfig config;
    private final OAuthManager oauth;
    private final PlaybackManager playback;

    private String draftApiKey;
    private String draftClientId;
    private String draftClientSecret;
    private String draftCookiesBrowser;
    private String draftCookiesFile;
    private String draftYtDlpPath;
    private String draftFfmpegPath;
    private boolean draftShowOnHud;
    private boolean draftShowOnPauseScreen;
    private boolean draftAudioOnly;
    private boolean draftExperimentalDirect;
    private boolean draftYtDlpSearch;
    private int draftMaxHeight;

    private EditBox apiKeyBox;
    private EditBox clientIdBox;
    private EditBox clientSecretBox;
    private EditBox ytDlpBox;
    private EditBox ffmpegBox;
    private EditBox cookiesFileBox;
    private Button hudButton;
    private Button pauseButton;
    private Button audioButton;
    private Button directButton;
    private Button maxHeightButton;
    private Button cookiesButton;
    private Button ytdlpSearchButton;

    private int panelX;
    private int panelY;
    private int panelWidth;
    private int panelHeight;
    private int columnX;
    private int rightColumnX;
    private int columnWidth;
    private int footerY;
    private String saveError = "";

    public SettingsScreen(Screen parent, TubeOverlayConfig config, OAuthManager oauth, PlaybackManager playback) {
        super(Component.translatable("tubeoverlay.settings.title"));
        this.parent = parent;
        this.config = config;
        this.oauth = oauth;
        this.playback = playback;

        this.draftApiKey = config.youtubeApiKey;
        this.draftClientId = config.googleClientId;
        this.draftClientSecret = config.googleClientSecret;
        this.draftCookiesBrowser = config.ytDlpCookiesBrowser;
        this.draftCookiesFile = config.ytDlpCookiesFile;
        this.draftYtDlpPath = config.ytDlpPath;
        this.draftFfmpegPath = config.ffmpegPath;
        this.draftShowOnHud = config.showOnHud;
        this.draftShowOnPauseScreen = config.showOnPauseScreen;
        this.draftAudioOnly = config.audioOnly;
        this.draftExperimentalDirect = config.experimentalDirectOverlay;
        this.draftYtDlpSearch = config.ytDlpSearch;
        this.draftMaxHeight = nearestHeight(config.directMaxHeight);
    }

    private static int nearestHeight(int value) {
        int best = MAX_HEIGHTS[0];
        int bestDistance = Integer.MAX_VALUE;
        for (int option : MAX_HEIGHTS) {
            int distance = Math.abs(option - value);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = option;
            }
        }
        return best;
    }

    private static String nextCookiesBrowser(String current) {
        String[] options = TubeOverlayConfig.COOKIES_BROWSERS;
        for (int i = 0; i < options.length; i++) {
            if (options[i].equals(current)) {
                return i + 1 < options.length ? options[i + 1] : "";
            }
        }
        return options[0];
    }

    private int nextHeight(int current) {
        for (int option : MAX_HEIGHTS) {
            if (option > current) {
                return option;
            }
        }
        return MAX_HEIGHTS[0];
    }

    @Override
    protected void init() {
        computeLayout();

        int row1 = panelY + 31;
        int row2 = panelY + 52;
        int row3 = panelY + 73;
        int toggle1 = panelY + 130;
        int toggle2 = panelY + 151;
        int toggle3 = panelY + 172;
        int rightToggle = panelY + 33;
        int rightRow1 = panelY + 56;
        int rightRow2 = panelY + 77;
        int rightRow3 = panelY + 98;
        int rightCookies = panelY + 121;
        int rightCookiesFile = panelY + 142;
        int rightYtDlpSearch = panelY + 165;

        apiKeyBox = new EditBox(this.font, columnX, row1, columnWidth, 18, Component.translatable("tubeoverlay.settings.api_key"));
        apiKeyBox.setHint(Component.translatable("tubeoverlay.settings.api_key_hint"));
        apiKeyBox.setMaxLength(128);
        apiKeyBox.setValue(draftApiKey);
        apiKeyBox.setResponder(value -> draftApiKey = value == null ? "" : value);
        addRenderableWidget(apiKeyBox);

        clientIdBox = new EditBox(this.font, columnX, row2, columnWidth, 18, Component.translatable("tubeoverlay.settings.client_id"));
        clientIdBox.setHint(Component.translatable("tubeoverlay.settings.client_id_hint"));
        clientIdBox.setMaxLength(256);
        clientIdBox.setValue(draftClientId);
        clientIdBox.setResponder(value -> draftClientId = value == null ? "" : value);
        addRenderableWidget(clientIdBox);

        clientSecretBox = new EditBox(this.font, columnX, row3, columnWidth, 18, Component.translatable("tubeoverlay.settings.client_secret"));
        clientSecretBox.setHint(Component.translatable("tubeoverlay.settings.client_secret_hint"));
        clientSecretBox.setMaxLength(256);
        clientSecretBox.addFormatter((value, cursor) -> FormattedCharSequence.forward(
                "*".repeat(value == null ? 0 : value.length()), Style.EMPTY));
        clientSecretBox.setValue(draftClientSecret);
        clientSecretBox.setResponder(value -> draftClientSecret = value == null ? "" : value);
        addRenderableWidget(clientSecretBox);

        hudButton = Button.builder(Component.empty(), button -> {
            draftShowOnHud = !draftShowOnHud;
            refreshControls();
        }).bounds(columnX, toggle1, columnWidth, 20).build();
        addRenderableWidget(hudButton);

        pauseButton = Button.builder(Component.empty(), button -> {
            draftShowOnPauseScreen = !draftShowOnPauseScreen;
            refreshControls();
        }).bounds(columnX, toggle2, columnWidth, 20).build();
        addRenderableWidget(pauseButton);

        audioButton = Button.builder(Component.empty(), button -> {
            draftAudioOnly = !draftAudioOnly;
            refreshControls();
        }).bounds(columnX, toggle3, columnWidth, 20).build();
        addRenderableWidget(audioButton);

        directButton = Button.builder(Component.empty(), button -> onDirectToggle())
                .bounds(rightColumnX, rightToggle, columnWidth, 20)
                .tooltip(Tooltip.create(Component.translatable("tubeoverlay.settings.direct_tooltip")))
                .build();
        addRenderableWidget(directButton);

        ytDlpBox = new EditBox(this.font, rightColumnX, rightRow1, columnWidth, 18, Component.translatable("tubeoverlay.settings.ytdlp"));
        ytDlpBox.setHint(Component.translatable("tubeoverlay.settings.ytdlp_hint"));
        ytDlpBox.setMaxLength(512);
        ytDlpBox.setValue(draftYtDlpPath);
        ytDlpBox.setResponder(value -> draftYtDlpPath = value == null ? "" : value);
        addRenderableWidget(ytDlpBox);

        ffmpegBox = new EditBox(this.font, rightColumnX, rightRow2, columnWidth, 18, Component.translatable("tubeoverlay.settings.ffmpeg"));
        ffmpegBox.setHint(Component.translatable("tubeoverlay.settings.ffmpeg_hint"));
        ffmpegBox.setMaxLength(512);
        ffmpegBox.setValue(draftFfmpegPath);
        ffmpegBox.setResponder(value -> draftFfmpegPath = value == null ? "" : value);
        addRenderableWidget(ffmpegBox);

        maxHeightButton = Button.builder(Component.empty(), button -> {
            draftMaxHeight = nextHeight(draftMaxHeight);
            refreshControls();
        }).bounds(rightColumnX, rightRow3, columnWidth, 20)
                .tooltip(Tooltip.create(Component.translatable("tubeoverlay.settings.max_height.tooltip")))
                .build();
        addRenderableWidget(maxHeightButton);

        cookiesButton = Button.builder(Component.empty(), button -> {
            draftCookiesBrowser = nextCookiesBrowser(draftCookiesBrowser);
            refreshControls();
        }).bounds(rightColumnX, rightCookies, columnWidth, 20)
                .tooltip(Tooltip.create(Component.translatable("tubeoverlay.settings.cookies.tooltip")))
                .build();
        addRenderableWidget(cookiesButton);

        cookiesFileBox = new EditBox(this.font, rightColumnX, rightCookiesFile, columnWidth, 18,
                Component.translatable("tubeoverlay.settings.cookies_file"));
        cookiesFileBox.setHint(Component.translatable("tubeoverlay.settings.cookies_file_hint"));
        cookiesFileBox.setMaxLength(512);
        cookiesFileBox.setValue(draftCookiesFile);
        cookiesFileBox.setResponder(value -> {
            draftCookiesFile = value == null ? "" : value;
            if (!saveError.isBlank()) {
                saveError = "";
            }
        });
        addRenderableWidget(cookiesFileBox);

        ytdlpSearchButton = Button.builder(Component.empty(), button -> onYtDlpSearchToggle())
                .bounds(rightColumnX, rightYtDlpSearch, columnWidth, 20)
                .tooltip(Tooltip.create(Component.translatable("tubeoverlay.settings.ytdlp_search.tooltip")))
                .build();
        addRenderableWidget(ytdlpSearchButton);

        int saveWidth = Math.min(80, Math.max(50, (this.width - 24) / 3));
        int cancelWidth = saveWidth;
        int resetWidth = Math.min(118, Math.max(70, this.width - 24 - saveWidth * 2 - 8));
        int total = resetWidth + cancelWidth + saveWidth + 8;
        int startX = (this.width - total) / 2;
        Button resetButton = Button.builder(Component.translatable("tubeoverlay.settings.reset_layout"), button -> {
            config.resetLayout();
            config.save();
            refreshControls();
        }).bounds(startX, footerY, resetWidth, 20)
                .tooltip(Tooltip.create(Component.translatable("tubeoverlay.settings.reset_layout.tooltip")))
                .build();
        addRenderableWidget(resetButton);

        Button cancelButton = Button.builder(Component.translatable("tubeoverlay.settings.cancel"), button -> onClose())
                .bounds(startX + resetWidth + 4, footerY, cancelWidth, 20)
                .build();
        addRenderableWidget(cancelButton);

        Button saveButton = Button.builder(Component.translatable("tubeoverlay.settings.save"), button -> saveAndClose())
                .bounds(startX + resetWidth + 4 + cancelWidth + 4, footerY, saveWidth, 20)
                .build();
        addRenderableWidget(saveButton);

        refreshControls();
    }

    private void computeLayout() {
        panelWidth = Math.max(260, Math.min(560, this.width - 20));
        panelHeight = Math.min(MAX_PANEL_HEIGHT, Math.max(MIN_PANEL_HEIGHT, this.height - 44));
        panelX = (this.width - panelWidth) / 2;
        panelY = Math.max(8, (this.height - 34 - panelHeight) / 2);
        int gap = 14;
        columnWidth = Math.max(90, (panelWidth - 24 - gap) / 2);
        columnX = panelX + 12;
        rightColumnX = columnX + columnWidth + gap;
        footerY = Math.max(panelY + panelHeight + 4, this.height - 26);
    }

    private void onYtDlpSearchToggle() {
        if (draftYtDlpSearch) {
            draftYtDlpSearch = false;
            refreshControls();
            return;
        }
        draftYtDlpSearch = false;
        refreshControls();
        this.minecraft.setScreenAndShow(new ConfirmScreen(confirmed -> {
            draftYtDlpSearch = confirmed;
            this.minecraft.setScreenAndShow(this);
            refreshControls();
        },
                Component.translatable("tubeoverlay.settings.ytdlp_search_confirm.title"),
                Component.translatable("tubeoverlay.settings.ytdlp_search_confirm.message"),
                Component.translatable("tubeoverlay.settings.ytdlp_search_confirm.yes"),
                Component.translatable("tubeoverlay.settings.ytdlp_search_confirm.no")));
    }

    private void onDirectToggle() {
        if (draftExperimentalDirect) {
            draftExperimentalDirect = false;
            refreshControls();
            return;
        }
        draftExperimentalDirect = false;
        refreshControls();
        this.minecraft.setScreenAndShow(new ConfirmScreen(confirmed -> {
            draftExperimentalDirect = confirmed;
            this.minecraft.setScreenAndShow(this);
            refreshControls();
        },
                Component.translatable("tubeoverlay.settings.direct_confirm.title"),
                Component.translatable("tubeoverlay.settings.direct_confirm.message"),
                Component.translatable("tubeoverlay.settings.direct_confirm.yes"),
                Component.translatable("tubeoverlay.settings.direct_confirm.no")));
    }

    private void refreshControls() {
        if (hudButton != null) {
            hudButton.setMessage(toggleLabel("tubeoverlay.settings.show_hud", draftShowOnHud));
        }
        if (pauseButton != null) {
            pauseButton.setMessage(toggleLabel("tubeoverlay.settings.show_pause", draftShowOnPauseScreen));
        }
        if (audioButton != null) {
            audioButton.setMessage(toggleLabel("tubeoverlay.settings.audio_only", draftAudioOnly));
        }
        if (directButton != null) {
            directButton.setMessage(toggleLabel("tubeoverlay.settings.direct", draftExperimentalDirect));
        }
        if (maxHeightButton != null) {
            maxHeightButton.setMessage(Component.translatable("tubeoverlay.settings.max_height", draftMaxHeight));
            maxHeightButton.active = draftExperimentalDirect;
        }
        if (ffmpegBox != null) {
            ffmpegBox.setEditable(draftExperimentalDirect);
        }
        if (ytdlpSearchButton != null) {
            ytdlpSearchButton.setMessage(toggleLabel("tubeoverlay.settings.ytdlp_search", draftYtDlpSearch));
        }
        if (ytDlpBox != null) {
            ytDlpBox.setEditable(draftExperimentalDirect || draftYtDlpSearch);
        }
        if (cookiesButton != null) {
            String browser = draftCookiesBrowser == null ? "" : draftCookiesBrowser;
            cookiesButton.setMessage(browser.isBlank()
                    ? Component.translatable("tubeoverlay.settings.cookies", Component.translatable("tubeoverlay.settings.cookies_off"))
                    : Component.translatable("tubeoverlay.settings.cookies", capitalize(browser)));
            cookiesButton.active = draftExperimentalDirect || draftYtDlpSearch;
        }
        if (cookiesFileBox != null) {
            cookiesFileBox.setEditable(draftExperimentalDirect || draftYtDlpSearch);
        }
    }

    private static String capitalize(String value) {
        if (value == null || value.isBlank()) {
            return "";
        }
        return Character.toUpperCase(value.charAt(0)) + value.substring(1);
    }

    private static Component toggleLabel(String labelKey, boolean value) {
        return Component.translatable("tubeoverlay.settings.toggle",
                Component.translatable(labelKey),
                Component.translatable(value ? "tubeoverlay.settings.on" : "tubeoverlay.settings.off"));
    }

    private void saveAndClose() {
        if (TubeOverlayConfig.looksLikeCookieFileContents(draftCookiesFile)) {
            // Do not save pasted cookie contents into the config file. Keep the screen open so
            // the user can clear the field or replace it with a path to cookies.txt.
            saveError = tr("tubeoverlay.settings.cookies_file_invalid");
            refreshControls();
            return;
        }
        saveError = "";
        String newApiKey = draftApiKey == null ? "" : draftApiKey.trim();
        String newId = draftClientId == null ? "" : draftClientId.trim();
        String newSecret = draftClientSecret == null ? "" : draftClientSecret.trim();
        boolean credentialsChanged = !newId.equals(config.googleClientId) || !newSecret.equals(config.googleClientSecret);
        boolean audioOnlyChanged = draftAudioOnly != config.audioOnly;
        boolean heightChanged = draftMaxHeight != config.directMaxHeight;

        config.youtubeApiKey = newApiKey;
        config.googleClientId = newId;
        config.googleClientSecret = newSecret;
        config.ytDlpCookiesBrowser = draftCookiesBrowser == null ? "" : draftCookiesBrowser;
        config.ytDlpCookiesFile = draftCookiesFile == null ? "" : draftCookiesFile;
        config.showOnHud = draftShowOnHud;
        config.showOnPauseScreen = draftShowOnPauseScreen;
        config.audioOnly = draftAudioOnly;
        config.experimentalDirectOverlay = draftExperimentalDirect;
        config.ytDlpSearch = draftYtDlpSearch;
        config.ytDlpPath = draftYtDlpPath == null ? "" : draftYtDlpPath;
        config.ffmpegPath = draftFfmpegPath == null ? "" : draftFfmpegPath;
        config.directMaxHeight = draftMaxHeight;
        config.sanitize();
        config.save();

        if (credentialsChanged) {
            oauth.credentialsChanged();
        }
        playback.onSettingsChanged(audioOnlyChanged, heightChanged);
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreenAndShow(parent);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        computeLayout();

        // Panel background.
        graphics.fill(panelX - 1, panelY - 1, panelX + panelWidth + 1, panelY + panelHeight + 1, 0xC0000000);
        graphics.fill(panelX, panelY, panelX + panelWidth, panelY + panelHeight, 0xF0141218);
        graphics.fill(panelX, panelY, panelX + panelWidth, panelY + 1, 0xFF9A9A9A);
        graphics.fill(panelX, panelY, panelX + 1, panelY + panelHeight, 0xFF9A9A9A);
        graphics.fill(panelX + panelWidth - 1, panelY, panelX + panelWidth, panelY + panelHeight, 0xFF2B2B2B);
        graphics.fill(panelX, panelY + panelHeight - 1, panelX + panelWidth, panelY + panelHeight, 0xFF2B2B2B);
        graphics.fill(panelX + 1, panelY + 18, panelX + panelWidth - 1, panelY + 19, 0xFFFF4747);

        super.extractRenderState(graphics);

        OverlayController.drawYouTubeBadge(graphics, panelX + 8, panelY + 6);
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, tr("tubeoverlay.settings.title"), panelWidth - 34),
                panelX + 22, panelY + 6, 0xFFFFFFFF);

        int dim = 0xFF8F8F8F;
        int captionY = panelY + 20;
        String caption = tr("tubeoverlay.settings.oauth_section");
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, caption, columnWidth), columnX, captionY, 0xFFFF6B6B);

        int sectionY = panelY + 118;
        graphics.text(this.font, OverlayController.fitEllipsis(this.font, tr("tubeoverlay.settings.playback_section"), columnWidth),
                columnX, sectionY, 0xFFFFD45C);

        String oauthCaption = tr("tubeoverlay.settings.oauth_caption");
        int lineY = panelY + 95;
        for (String line : OverlayController.wrap(this.font, oauthCaption, columnWidth, 2)) {
            graphics.text(this.font, line, columnX, lineY, dim);
            lineY += 9;
        }

        graphics.text(this.font, OverlayController.fitEllipsis(this.font, tr("tubeoverlay.settings.direct_section"), columnWidth),
                rightColumnX, captionY, 0xFFFF6B6B);

        // The experimental warning lives in the tooltip of the Direct overlay button. When a
        // save was refused, the validation error replaces the small footer note and spans the
        // full panel width so the user can read the whole message.
        if (saveError.isBlank()) {
            graphics.text(this.font, OverlayController.fitEllipsis(this.font, tr("tubeoverlay.settings.ytdlp_limits"), columnWidth),
                    rightColumnX, panelY + 188, dim);
        } else {
            graphics.text(this.font, OverlayController.fitEllipsis(this.font, saveError, panelWidth - 24),
                    columnX, panelY + 188, 0xFFFF8A8A);
        }
    }

    private static String tr(String key, Object... args) {
        return Component.translatable(key, args).getString();
    }
}
