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

/**
 * Player GUI: big cover art on top, seekable progress bar, icon-only
 * transport controls, small stream URL, then search/input controls.
 */
public class MusicScreen extends Screen {
    private EditBox input;
    private Button pauseButton;
    private final java.util.List<Button> resultButtons = new java.util.ArrayList<>();
    private long openedAt;

    // Layout (relative to panel top)
    private static final int PANEL_W = 340;
    private static final int COVER_W = 192, COVER_H = 108;
    private static final int PROGRESS_Y = 150;
    private static final int BASE_H = 372;

    public MusicScreen() {
        super(Component.translatable("screen.newpipemusic.title"));
    }

    private int panelX() { return width / 2 - PANEL_W / 2; }
    private int panelY() { return Math.max(6, height / 2 - BASE_H / 2); }

    @Override
    protected void init() {
        openedAt = System.currentTimeMillis();
        int cx = width / 2;
        int top = panelY();

        // Icon-only transport: restart / play-pause / stop / next
        int iconY = top + 172;
        addRenderableWidget(Button.builder(Component.literal("⏮"),
                        b -> MusicPlayer.get().seekToFraction(0))
                .bounds(cx - 88, iconY, 40, 24).build());
        pauseButton = Button.builder(Component.literal("⏸"),
                        b -> MusicPlayer.get().togglePause())
                .bounds(cx - 44, iconY, 40, 24).build();
        addRenderableWidget(pauseButton);
        addRenderableWidget(Button.builder(Component.literal("⏹"),
                        b -> MusicPlayer.get().stop())
                .bounds(cx, iconY, 40, 24).build());
        addRenderableWidget(Button.builder(Component.literal("⏭"),
                        b -> MusicPlayer.get().skip())
                .bounds(cx + 44, iconY, 40, 24).build());

        input = new EditBox(font, cx - 150, top + 212, 300, 20,
                Component.translatable("screen.newpipemusic.input"));
        input.setMaxLength(512);
        input.setHint(Component.translatable("screen.newpipemusic.input_hint"));
        addRenderableWidget(input);
        setInitialFocus(input);

        addRenderableWidget(Button.builder(Component.literal("▶ 播放"), b -> playInput())
                .bounds(cx - 150, top + 236, 148, 20).build());
        addRenderableWidget(Button.builder(Component.literal("＋ 加入播放清單"), b -> {
                    String text = input.getValue().trim();
                    if (!text.isEmpty()) MusicPlayer.get().enqueue(text);
                }).bounds(cx + 2, top + 236, 148, 20).build());

        addRenderableWidget(new AbstractSliderButton(cx - 150, top + 260, 300, 20,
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

        addRenderableWidget(Button.builder(overlayLabel(), b -> {
                    MusicConfig.setShowOverlay(!MusicConfig.showOverlay());
                    b.setMessage(overlayLabel());
                }).bounds(cx - 150, top + 284, 148, 20).build());
        addRenderableWidget(Button.builder(lyricsLabel(), b -> {
                    MusicConfig.setShowLyrics(!MusicConfig.showLyrics());
                    b.setMessage(lyricsLabel());
                }).bounds(cx + 2, top + 284, 148, 20).build());

        addRenderableWidget(Button.builder(Component.literal("📋 管理播放清單"), b ->
                        Minecraft.getInstance().setScreen(new PlaylistScreen(this)))
                .bounds(cx - 150, top + 308, 300, 20).build());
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
        resultButtons.forEach(this::removeWidget);
        resultButtons.clear();
        dev.newpipemusic.extractor.ExtractorService.search(text).whenComplete((hits, err) ->
            Minecraft.getInstance().execute(() -> {
                if (err != null || hits == null) return;
                int cx = width / 2, top = panelY();
                for (int i = 0; i < hits.size(); i++) {
                    var hit = hits.get(i);
                    String label = (i + 1) + ". " + hit.title();
                    if (label.length() > 52) label = label.substring(0, 51) + "…";
                    Button b = Button.builder(Component.literal(label),
                                    btn -> { if (Screen.hasShiftDown()) MusicPlayer.get().enqueue(hit.url()); else MusicPlayer.get().play(hit.url()); })
                            .bounds(cx - 150, top + BASE_H + 4 + i * 22, 300, 20).build();
                    resultButtons.add(b);
                    addRenderableWidget(b);
                }
            }));
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int cx = width / 2, top = panelY();
        // Click on progress bar to seek.
        if (mouseX >= cx - 150 && mouseX <= cx + 150
                && mouseY >= top + PROGRESS_Y - 3 && mouseY <= top + PROGRESS_Y + 9) {
            MusicPlayer.get().seekToFraction((mouseX - (cx - 150)) / 300.0);
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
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
        pauseButton.setMessage(Component.literal(paused ? "▶" : "⏸"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
      try {
        renderBackground(graphics);
        float progress = Math.min(1f, (System.currentTimeMillis() - openedAt) / 280f);
        float eased = UiStyle.easeOut(progress);
        int cx = width / 2, top = panelY();
        int slide = (int) ((1f - eased) * 22);
        int panelH = BASE_H + (resultButtons.isEmpty() ? 0 : 8 + resultButtons.size() * 22);
        UiStyle.panel(graphics, panelX(), top + slide, PANEL_W, panelH, eased);

        MusicPlayer player = MusicPlayer.get();
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx, height / 2, 0);
        float scale = 0.96f + 0.04f * eased;
        pose.scale(scale, scale, 1f);
        pose.translate(-cx, -height / 2 + slide, 0);

        // Cover art (16:9) or placeholder
        var cover = ThumbnailTexture.get(player.currentThumbnailUrl());
        int coverX = cx - COVER_W / 2, coverY = top + 12;
        if (cover != null) {
            graphics.blit(cover, coverX, coverY, COVER_W, COVER_H, 0f, 0f, 180, 100, 180, 100);
            graphics.renderOutline(coverX, coverY, COVER_W, COVER_H, 0x8855FF88);
        } else {
            graphics.fill(coverX, coverY, coverX + COVER_W, coverY + COVER_H, 0x55141820);
            graphics.renderOutline(coverX, coverY, COVER_W, COVER_H, 0x4455FF88);
            graphics.drawCenteredString(font, Component.literal("♪"),
                    cx, coverY + COVER_H / 2 - 4, 0x88FFAA);
        }

        String now = player.nowPlaying();
        String titleLine = now.isEmpty() ? "尚未播放" : now;
        if (titleLine.length() > 52) titleLine = titleLine.substring(0, 51) + "…";
        graphics.drawCenteredString(font, Component.literal(titleLine),
                cx, top + 126, 0xFFFFFF);

        // Progress bar + time
        long pos = player.positionMs() / 1000, dur = player.durationMs() / 1000;
        int barX = cx - 150, barY = top + PROGRESS_Y;
        graphics.fill(barX, barY, barX + 300, barY + 5, 0x66FFFFFF);
        if (dur > 0) {
            int filled = (int) (300 * Math.min(1.0, (double) pos / dur));
            graphics.fill(barX, barY, barX + filled, barY + 5, 0xFF55FF88);
            graphics.fill(barX + filled - 2, barY - 2, barX + filled + 2, barY + 7, 0xFFFFFFFF);
        }
        String time = dur > 0
                ? String.format("%d:%02d / %d:%02d", pos / 60, pos % 60, dur / 60, dur % 60)
                : "--:-- / --:--";
        graphics.drawCenteredString(font, Component.literal(time), cx, barY + 8, 0xAAAAAA);

        // Small stream URL under the controls
        String stream = player.currentStreamUrl();
        if (!stream.isEmpty()) {
            String shown = stream.length() > 68 ? stream.substring(0, 67) + "…" : stream;
            var p2 = graphics.pose();
            p2.pushPose();
            p2.translate(cx, top + 202, 0);
            p2.scale(0.7f, 0.7f, 1f);
            graphics.drawCenteredString(font, Component.literal(shown), 0, 0, 0x777777);
            p2.popPose();
        }

        String status = player.statusMessage();
        if (!status.isEmpty()) {
            graphics.drawCenteredString(font, Component.literal(status),
                    cx, top + 334, 0xCCCCCC);
        }

        super.render(graphics, mouseX, mouseY - slide, partialTick);
        pose.popPose();
      } catch (Throwable e) {
        dev.newpipemusic.NewPipeMusicMod.LOGGER.error("Screen render failed", e);
      }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
