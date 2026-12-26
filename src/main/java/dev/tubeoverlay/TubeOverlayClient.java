package dev.tubeoverlay;

import com.mojang.blaze3d.Blaze3D;
import com.mojang.blaze3d.platform.InputConstants;
import dev.tubeoverlay.config.TubeOverlayConfig;
import dev.tubeoverlay.oauth.OAuthManager;
import dev.tubeoverlay.overlay.OverlayController;
import dev.tubeoverlay.playback.PlaybackManager;
import dev.tubeoverlay.screen.SearchScreen;
import dev.tubeoverlay.youtube.SearchService;
import dev.tubeoverlay.youtube.YouTubeClient;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingContext;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.nio.file.Path;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Client entrypoint. Wires config, OAuth, YouTube search, playback and the overlay UI.
 */
public final class TubeOverlayClient implements ClientModInitializer {
    public static final String MOD_ID = "tubeoverlay";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    private static final Identifier HUD_ELEMENT_ID = Identifier.fromNamespaceAndPath(MOD_ID, "overlay");

    private TubeOverlayConfig config;
    private ExecutorService workerExecutor;
    private OAuthManager oauth;
    private YouTubeClient youtube;
    private SearchService search;
    private PlaybackManager playback;
    private OverlayController overlay;
    private KeyMapping openSearchKey;

    @Override
    public void onInitializeClient() {
        config = TubeOverlayConfig.load();
        workerExecutor = Executors.newFixedThreadPool(3, runnable -> {
            Thread thread = new Thread(runnable, "tubeoverlay-worker-" + THREAD_COUNTER.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });

        Consumer<URI> browserOpener = Blaze3D::openUri;
        Path tokenPath = configPath().resolveSibling("tubeoverlay-tokens.json");
        oauth = new OAuthManager(config, tokenPath, workerExecutor, browserOpener);
        youtube = new YouTubeClient(oauth, () -> config.youtubeApiKey, workerExecutor);
        search = new SearchService(youtube, () -> config.ytDlpSearch, () -> config.ytDlpPath,
                () -> config.ytDlpCookiesBrowser, () -> config.ytDlpCookiesFile, workerExecutor);

        openSearchKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
                "key.tubeoverlay.open_search",
                InputConstants.Type.KEYBOARD,
                InputConstants.KEY_Y,
                KeyMapping.Category.MISC
        ), KeyMappingContext.IN_GAME);

        ClientTickEvents.END_CLIENT_TICK.register(this::onEndTick);
        ClientLifecycleEvents.CLIENT_STARTED.register(this::onClientStarted);
        ClientLifecycleEvents.CLIENT_STOPPING.register(this::onClientStopping);

        HudElementRegistry.addLast(HUD_ELEMENT_ID, graphics -> {
            if (overlay != null) {
                overlay.renderHud(graphics);
            }
        });

        ScreenEvents.AFTER_INIT.register((minecraft, screen, scaledWidth, scaledHeight) -> {
            if (screen instanceof PauseScreen) {
                registerPauseOverlay(screen);
            }
        });

        LOGGER.info("TubeOverlay client entrypoint initialized.");
    }

    /**
     * Client entrypoints run before the Minecraft object exists, so everything that needs the
     * client instance (options, font, sound settings) is created once the client has started.
     */
    private void onClientStarted(Minecraft client) {
        playback = new PlaybackManager(client, config, workerExecutor, Blaze3D::openUri);
        overlay = new OverlayController(client, config, playback, this::openSearchFromOverlay);
        LOGGER.info("TubeOverlay ready. Search key: {}", openSearchKey.getTranslatedKeyMessage().getString());
    }

    private static Path configPath() {
        return TubeOverlayConfig.configPath();
    }

    private void onEndTick(Minecraft client) {
        if (overlay == null || playback == null) {
            return;
        }
        playback.tick();
        while (openSearchKey != null && openSearchKey.consumeClick()) {
            if (client.gui.screen() == null) {
                openSearchFromOverlay(null);
            }
        }
    }

    private void onClientStopping(Minecraft client) {
        if (playback != null) {
            playback.shutdown();
        }
        if (oauth != null) {
            oauth.close();
        }
        if (workerExecutor != null) {
            workerExecutor.shutdownNow();
        }
    }

    private void openSearchFromOverlay(Screen host) {
        if (overlay == null) {
            return;
        }
        Screen parent = host != null ? host : Minecraft.getInstance().gui.screen();
        Minecraft.getInstance().setScreenAndShow(new SearchScreen(parent, config, oauth, search, playback, overlay));
    }

    private void registerPauseOverlay(Screen screen) {
        ScreenEvents.afterForeground(screen).register((pauseScreen, graphics) -> {
            if (overlay.shouldRenderOnPause()) {
                overlay.renderInteractive(graphics, pauseScreen);
            }
        });

        ScreenMouseEvents.allowMouseClick(screen).register((pauseScreen, event) -> {
            if (!overlay.shouldRenderOnPause()) {
                return true;
            }
            boolean consumed = overlay.mouseClicked(event.x(), event.y(), event.isLeftMouse(), pauseScreen, pauseScreen.width, pauseScreen.height);
            return !consumed;
        });

        ScreenMouseEvents.allowMouseDrag(screen).register((pauseScreen, event, dragX, dragY) -> {
            if (!overlay.shouldRenderOnPause() || !overlay.isCapturingMouse()) {
                return true;
            }
            overlay.mouseDragged(event.x(), event.y(), pauseScreen.width, pauseScreen.height);
            return false;
        });

        ScreenMouseEvents.allowMouseRelease(screen).register((pauseScreen, event) -> {
            if (!overlay.shouldRenderOnPause() || !overlay.isCapturingMouse()) {
                return true;
            }
            boolean consumed = overlay.mouseReleased(event.x(), event.y(), event.isLeftMouse(), pauseScreen.width, pauseScreen.height);
            return !consumed;
        });

        ScreenEvents.remove(screen).register(removed -> overlay.cancelGesture(true));
    }

    private static final AtomicInteger THREAD_COUNTER = new AtomicInteger();
}
