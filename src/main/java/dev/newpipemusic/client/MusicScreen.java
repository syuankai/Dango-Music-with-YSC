package dev.newpipemusic.client;

import dev.newpipemusic.player.MusicPlayer;
import net.minecraft.client.Minecraft;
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
    private final java.util.List<Button> resultButtons = new java.util.ArrayList<>();
    private long openedAt;

    public MusicScreen() {
        super(Component.translatable("screen.newpipemusic.title"));
    }

    @Override
    protected void init() {
        openedAt = System.currentTimeMillis();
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

        addRenderableWidget(Button.builder(Component.literal("＋ 加入播放清單"), b -> {
                    String text = input.getValue().trim();
                    if (!text.isEmpty()) MusicPlayer.get().enqueue(text);
                }).bounds(cx - 150, y + 112, 148, 20).build());
        addRenderableWidget(Button.builder(Component.literal("⏭ 下一首"), b ->
                        MusicPlayer.get().skip())
                .bounds(cx + 2, y + 112, 148, 20).build());
        addRenderableWidget(Button.builder(Component.literal("📋 管理播放清單"), b ->
                        Minecraft.getInstance().setScreen(new PlaylistScreen(this)))
                .bounds(cx - 150, y + 134, 300, 20).build());

        addRenderableWidget(Button.builder(overlayLabel(), b -> {
                    MusicConfig.setShowOverlay(!MusicConfig.showOverlay());
                    b.setMessage(overlayLabel());
                })
                .bounds(cx - 150, y + 84, 148, 20).build());
        addRenderableWidget(Button.builder(lyricsLabel(), b -> {
                    MusicConfig.setShowLyrics(!MusicConfig.showLyrics());
                    b.setMessage(lyricsLabel());
                })
                .bounds(cx + 2, y + 84, 148, 20).build());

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

    private static Component lyricsLabel() {
        return Component.literal(MusicConfig.showLyrics() ? "歌詞：開" : "歌詞：關");
    }

    private static Component overlayLabel() {
        return Component.translatable(MusicConfig.showOverlay()
                ? "screen.newpipemusic.overlay_on" : "screen.newpipemusic.overlay_off");
    }

    private void playInput() {
        String text = input.getValue().trim();
        if (text.isEmpty()) return;
        if (dev.newpipemusic.extractor.ExtractorService.looksLikeUrl(text)) {
            MusicPlayer.get().play(text);
            return;
        }
        // Keyword: show top-5 results to pick from instead of blindly taking #1.
        resultButtons.forEach(this::removeWidget);
        resultButtons.clear();
        dev.newpipemusic.extractor.ExtractorService.search(text).whenComplete((hits, err) ->
            Minecraft.getInstance().execute(() -> {
                if (err != null || hits == null) return;
                int cx = width / 2, y = height / 2 - 60;
                for (int i = 0; i < hits.size(); i++) {
                    var hit = hits.get(i);
                    String label = (i + 1) + ". " + hit.title();
                    if (label.length() > 52) label = label.substring(0, 51) + "…";
                    Button b = Button.builder(Component.literal(label),
                                    btn -> { if (net.minecraft.client.gui.screens.Screen.hasShiftDown()) MusicPlayer.get().enqueue(hit.url()); else MusicPlayer.get().play(hit.url()); })
                            .bounds(cx - 150, y + 162 + i * 22, 300, 20).build();
                    resultButtons.add(b);
                    addRenderableWidget(b);
                }
            }));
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
        // Slide-up + fade-in panel animation (ease-out, 220ms).
        float progress = Math.min(1f, (System.currentTimeMillis() - openedAt) / 220f);
        float eased = 1f - (1f - progress) * (1f - progress);
        int cx0 = width / 2, panelY = height / 2 - 92;
        int slide = (int) ((1f - eased) * 18);
        int alpha = (int) (0xB0 * eased) << 24;
        graphics.fill(cx0 - 162, panelY + slide, cx0 + 162, height / 2 + 118 + slide,
                alpha | 0x101418);
        graphics.renderOutline(cx0 - 162, panelY + slide, 324, 210,
                ((int) (0xFF * eased) << 24) | 0x55FF88);
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(0, slide, 0);
        super.render(graphics, mouseX, mouseY - slide, partialTick);
        int cx = width / 2;
        int y = height / 2 - 60;
        graphics.drawCenteredString(font, title, cx, y - 24, 0xFFFFFF);

        MusicPlayer player = MusicPlayer.get();
        String now = player.nowPlaying();
        int infoY = y + 162 + resultButtons.size() * 22 + (resultButtons.isEmpty() ? 0 : 6);
        if (!now.isEmpty()) {
            graphics.drawCenteredString(font,
                    Component.translatable("screen.newpipemusic.now_playing", now),
                    cx, infoY, 0xA0FFA0);
        }
        String status = player.statusMessage();
        if (!status.isEmpty()) {
            graphics.drawCenteredString(font, Component.literal(status), cx, infoY + 14, 0xCCCCCC);
        }
        pose.popPose();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
