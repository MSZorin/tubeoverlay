package dev.tubeoverlay.screen;

import dev.tubeoverlay.TubeOverlayClient;
import dev.tubeoverlay.config.TubeOverlayConfig;
import dev.tubeoverlay.overlay.OverlayController;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Interactive screen for moving and resizing the overlay over the full window.
 */
public final class ArrangeOverlayScreen extends Screen {
    private final Screen parent;
    private final TubeOverlayConfig config;
    private final OverlayController overlay;

    public ArrangeOverlayScreen(Screen parent, TubeOverlayConfig config, OverlayController overlay) {
        super(Component.translatable("tubeoverlay.arrange.title"));
        this.parent = parent;
        this.config = config;
        this.overlay = overlay;
    }

    @Override
    protected void init() {
        overlay.setArrangeMode(true);
        int buttonWidth = 92;
        int gap = 6;
        int total = buttonWidth * 2 + gap;
        int x = (this.width - total) / 2;
        int y = Math.max(4, this.height - 27);

        Button done = Button.builder(Component.translatable("tubeoverlay.arrange.done"), button -> onClose())
                .bounds(x, y, buttonWidth, 20)
                .build();
        addRenderableWidget(done);

        Button reset = Button.builder(Component.translatable("tubeoverlay.arrange.reset"), button -> {
            config.resetLayout();
            config.save();
        }).bounds(x + buttonWidth + gap, y, buttonWidth, 20)
                .tooltip(Tooltip.create(Component.translatable("tubeoverlay.arrange.reset.tooltip")))
                .build();
        addRenderableWidget(reset);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        overlay.renderInteractive(graphics, this);
        String hint = Component.translatable("tubeoverlay.arrange.hint").getString();
        int hintWidth = this.font.width(hint);
        int hintX = Math.max(4, (this.width - hintWidth) / 2);
        int hintY = Math.max(3, this.height - 38);
        graphics.fill(hintX - 4, hintY - 2, hintX + hintWidth + 4, hintY + 10, 0xB0000000);
        graphics.text(this.font, hint, hintX, hintY, 0xFFE0E0E0);
        // The screen widgets are drawn last, so Done and Reset stay visible on top of the card.
        super.extractRenderState(graphics);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        // The screen buttons are asked first, so they still work when the card covers them
        // and the arrange drag would consume every press inside the card.
        if (super.mouseClicked(event, doubleClick)) {
            return true;
        }
        return overlay.mouseClicked(event.x(), event.y(), event.isLeftMouse(), this, this.width, this.height);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (overlay.mouseDragged(event.x(), event.y(), this.width, this.height)) {
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (overlay.mouseReleased(event.x(), event.y(), event.isLeftMouse(), this.width, this.height)) {
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public void onClose() {
        overlay.cancelGesture(true);
        overlay.setArrangeMode(false);
        TubeOverlayClient.LOGGER.info("Arrange closed. Rectangle {},{} {}x{} of {}x{}",
                config.layout().resolve(this.width, this.height).x(),
                config.layout().resolve(this.width, this.height).y(),
                config.layout().resolve(this.width, this.height).w(),
                config.layout().resolve(this.width, this.height).h(),
                this.width, this.height);
        this.minecraft.setScreenAndShow(parent);
    }
}
