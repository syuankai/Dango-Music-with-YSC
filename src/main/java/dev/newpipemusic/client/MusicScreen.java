package dev.newpipemusic.client;

import dev.newpipemusic.player.MusicPlayer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Simple player GUI: input box (URL or search keywords), transport buttons, volume slider. */
public class MusicScreen extends Screen {
    private EditBox input;
    private Button pauseButton;

    public MusicScreen() {
        super(Component.translatable("screen.newpipemusic.title"));
    }

    @Override
    protected void init() {
        int cx = width / 2;
        int y = height / 2 - 60;

        input = new EditBox(font, cx - 150, y, 300, 20,
                Component.translatable("screen.newpipemusic.input"));
        input.setMaxLength(512);
        input.setHint(Component.translatable("screen.newpipemusic.input_hint"));
        addRenderableWidget(input);
        setInitialFocus(input);

        addRenderableWidget(Button.builder(
                        Component.translatable("screen.newpipemusic.play"), b -> playInput())
                .bounds(cx - 150, y + 28, 96, 20).build());
        pauseButton = Button.builder(
                        Component.translatable("screen.newpipemusic.pause"),
                        b -> MusicPlayer.get().togglePause())
                .bounds(cx - 48, y + 28, 96, 20).build();
        addRenderableWidget(pauseButton);
        addRenderableWidget(Button.builder(
                        Component.translatable("screen.newpipemusic.stop"),
                        b -> MusicPlayer.get().stop())
                .bounds(cx + 54, y + 28, 96, 20).build());

        addRenderableWidget(Button.builder(overlayLabel(), b -> {
                    MusicConfig.setShowOverlay(!MusicConfig.showOverlay());
                    b.setMessage(overlayLabel());
                })
                .bounds(cx - 150, y + 84, 300, 20).build());

        addRenderableWidget(new AbstractSliderButton(cx - 150, y + 56, 300, 20,
                Component.empty(), MusicPlayer.get().volume() / 100.0) {
            @Override
            protected void updateMessage() {
                setMessage(Component.translatable("screen.newpipemusic.volume",
                        (int) Math.round(value * 100)));
            }

            @Override
            protected void applyValue() {
                MusicPlayer.get().setVolume((int) Math.round(value * 100));
            }
        });
    }

    private static Component overlayLabel() {
        return Component.translatable(MusicConfig.showOverlay()
                ? "screen.newpipemusic.overlay_on" : "screen.newpipemusic.overlay_off");
    }

    private void playInput() {
        String text = input.getValue().trim();
        if (!text.isEmpty()) {
            MusicPlayer.get().play(text);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            playInput();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void tick() {
        super.tick();
        input.tick();
        boolean paused = MusicPlayer.get().state() == MusicPlayer.State.PAUSED;
        pauseButton.setMessage(Component.translatable(
                paused ? "screen.newpipemusic.resume" : "screen.newpipemusic.pause"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        int cx = width / 2;
        int y = height / 2 - 60;
        graphics.drawCenteredString(font, title, cx, y - 24, 0xFFFFFF);

        MusicPlayer player = MusicPlayer.get();
        String now = player.nowPlaying();
        if (!now.isEmpty()) {
            graphics.drawCenteredString(font,
                    Component.translatable("screen.newpipemusic.now_playing", now),
                    cx, y + 116, 0xA0FFA0);
        }
        String status = player.statusMessage();
        if (!status.isEmpty()) {
            graphics.drawCenteredString(font, Component.literal(status), cx, y + 130, 0xCCCCCC);
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
