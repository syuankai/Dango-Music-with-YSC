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
    private java.util.List<dev.newpipemusic.extractor.ExtractorService.SearchHit> resultHits =
            java.util.List.of();
    private boolean resultSiblings;
    private int resultScroll;

    private int visibleRows() {
        int available = height - (panelY() + baseH() + 8);
        return Math.max(1, Math.min(8, available / 22));
    }

    private void rebuildResults() {
        resultButtons.forEach(this::removeWidget);
        resultButtons.clear();
        int rows = visibleRows();
        resultScroll = Math.max(0, Math.min(resultScroll,
                Math.max(0, resultHits.size() - rows)));
        int cx = width / 2, top = panelY();
        int w = innerW();
        for (int row = 0; row < rows && resultScroll + row < resultHits.size(); row++) {
            var hit = resultHits.get(resultScroll + row);
            String label = resultSiblings
                    ? "🔀 " + hit.title() + (hit.uploader() == null || hit.uploader().isBlank()
                            ? "" : " - " + hit.uploader())
                    : (resultScroll + row + 1) + ". " + hit.title();
            if (label.length() > 52) label = label.substring(0, 51) + "…";
            Button b = Button.builder(Component.literal(label), btn -> {
                        if (resultSiblings) MusicPlayer.get().switchSource(hit.url());
                        else if (Screen.hasShiftDown()) MusicPlayer.get().enqueue(hit.url());
                        else MusicPlayer.get().play(hit.url());
                    }).bounds(cx - w / 2, top + baseH() + 4 + row * 22, w, 20).build();
            resultButtons.add(b);
            addRenderableWidget(b);
        }
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        if (!resultHits.isEmpty()) {
            int next = resultScroll - (int) Math.signum(delta);
            next = Math.max(0, Math.min(next,
                    Math.max(0, resultHits.size() - visibleRows())));
            if (next != resultScroll) { resultScroll = next; rebuildResults(); }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, delta);
    }
    private long openedAt;
    private boolean settingsMode;
    private double dragFraction = -1;

    // Layout (relative to panel top)
    private static final int PANEL_W = 460;
    private static final int COVER_W = 192, COVER_H = 108;
    private static final int PROGRESS_Y = 146;
    private static final int BASE_H = 308;

    public MusicScreen() {
        super(Component.translatable("screen.newpipemusic.title"));
    }

    private int panelW() { return width; }
    private int panelX() { return 0; }
    /** Pixels to compress vertically when the window is short (GUI scale). */
    private int shrink() { return Math.max(0, Math.min(96, BASE_H + 20 - height)); }
    private int baseH() { return BASE_H - shrink(); }
    private int innerW() { return Math.min(560, width - 32); }
    private int panelY() { return Math.max(0, (height - baseH()) / 2); }

    @Override
    protected void init() {
        openedAt = System.currentTimeMillis();
        int cx = width / 2;
        int top = panelY();
        // Top bar: tabs left, Spotify account right (reference layout)
        addRenderableWidget(Button.builder(Component.literal("播放器"), b -> {
                    settingsMode = false; rebuildWidgets();
                }).bounds(16, 10, 72, 20).build());
        addRenderableWidget(Button.builder(Component.literal("播放清單"), b ->
                        Minecraft.getInstance().setScreen(new PlaylistScreen(this)))
                .bounds(92, 10, 84, 20).build());
        addRenderableWidget(Button.builder(Component.literal("設定"), b -> {
                    settingsMode = true; rebuildWidgets();
                }).bounds(180, 10, 64, 20).build());
        addRenderableWidget(Button.builder(Component.literal("🟢 Spotify"), b ->
                        MusicPlayer.get().reportStatus(
                                dev.newpipemusic.extractor.SpotifyAccount.reload()
                                        + "（/music spotify login 登入）"))
                .bounds(width - 116, 10, 100, 20).build());
        if (settingsMode) {
            initSettings(cx, top);
            return;
        }

        // Icon-only transport: restart / play-pause / stop / next
        int iconY = top + 166 - shrink();
        addRenderableWidget(Button.builder(Component.literal("⏮"),
                        b -> MusicPlayer.get().seekToFraction(0))
                .bounds(cx - 104, iconY, 48, 24).build());
        pauseButton = Button.builder(Component.literal("⏸"),
                        b -> MusicPlayer.get().togglePause())
                .bounds(cx - 52, iconY, 48, 24).build();
        addRenderableWidget(pauseButton);
        addRenderableWidget(Button.builder(Component.literal("⏹"),
                        b -> MusicPlayer.get().stop())
                .bounds(cx, iconY, 48, 24).build());
        addRenderableWidget(Button.builder(Component.literal("⏭"),
                        b -> MusicPlayer.get().skip())
                .bounds(cx + 52, iconY, 48, 24).build());

        input = new EditBox(font, cx - innerW() / 2, top + 204 - shrink(), innerW(), 20,
                Component.translatable("screen.newpipemusic.input"));
        input.setMaxLength(512);
        input.setHint(Component.translatable("screen.newpipemusic.input_hint"));
        addRenderableWidget(input);
        setInitialFocus(input);

        addRenderableWidget(Button.builder(Component.literal("▶ 播放"), b -> playInput())
                .bounds(cx - innerW() / 2, top + 228 - shrink(), (innerW() - 4) / 2, 20).build());
        addRenderableWidget(Button.builder(Component.literal("＋ 加入播放清單"), b -> {
                    String text = input.getValue().trim();
                    if (!text.isEmpty()) MusicPlayer.get().enqueue(text);
                }).bounds(cx + 2, top + 228 - shrink(), (innerW() - 4) / 2, 20).build());

        addRenderableWidget(new AbstractSliderButton(cx - innerW() / 2, top + 252 - shrink(), innerW(), 20,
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

        int innerW = innerW();
        int left = cx - innerW / 2;
        int third = (innerW - 12) / 4;
        addRenderableWidget(Button.builder(Component.literal("📋 播放清單"), b ->
                        Minecraft.getInstance().setScreen(new PlaylistScreen(this)))
                .bounds(left, top + 276 - shrink(), third, 20).build());
        addRenderableWidget(Button.builder(Component.literal("📜 歷史"), b ->
                        Minecraft.getInstance().setScreen(new HistoryScreen(this)))
                .bounds(left + third + 4, top + 276 - shrink(), third, 20).build());
        addRenderableWidget(Button.builder(Component.literal("🔀 切換歌曲"), b ->
                        showSiblings())
                .bounds(left + (third + 4) * 2, top + 276 - shrink(), third, 20).build());
        addRenderableWidget(Button.builder(Component.literal("⚙ 設定"), b -> {
                    settingsMode = true;
                    rebuildWidgets();
                }).bounds(left + (third + 4) * 3, top + 276 - shrink(), innerW - (third + 4) * 3, 20).build());
    }

    /** Second-level menu: toggles, theme color, glass opacity. */
    private void initSettings(int cx, int top) {
        addRenderableWidget(Button.builder(overlayLabel(), b -> {
                    MusicConfig.setShowOverlay(!MusicConfig.showOverlay());
                    b.setMessage(overlayLabel());
                }).bounds(cx - innerW() / 2, top + 204 - shrink(), (innerW() - 4) / 2, 20).build());
        addRenderableWidget(Button.builder(lyricsLabel(), b -> {
                    MusicConfig.setShowLyrics(!MusicConfig.showLyrics());
                    b.setMessage(lyricsLabel());
                }).bounds(cx + 2, top + 204 - shrink(), (innerW() - 4) / 2, 20).build());
        addRenderableWidget(Button.builder(
                        Component.literal("🎨 背景色：" + MusicConfig.panelColorName()), b ->
                        b.setMessage(Component.literal(
                                "🎨 背景色：" + MusicConfig.cyclePanelColor())))
                .bounds(cx - innerW() / 2, top + 228 - shrink(), innerW(), 20).build());
        addRenderableWidget(new AbstractSliderButton(cx - innerW() / 2, top + 252 - shrink(), innerW(), 20,
                Component.empty(), (MusicConfig.glassOpacity() - 15) / 85.0) {
            @Override
            protected void updateMessage() {
                setMessage(Component.literal("毛玻璃透明度：" + MusicConfig.glassOpacity() + "%"));
            }

            @Override
            protected void applyValue() {
                MusicConfig.setGlassOpacity(15 + (int) Math.round(value * 85));
                updateMessage();
            }
        });
        addRenderableWidget(Button.builder(Component.literal("👤 Spotify 帳號"), b ->
                        MusicPlayer.get().reportStatus(
                                dev.newpipemusic.extractor.SpotifyAccount.reload()))
                .bounds(cx - innerW() / 2, top + 276 - shrink(), (innerW() - 4) / 2, 20).build());
        addRenderableWidget(Button.builder(Component.literal("🟢 同步 Spotify 清單"), b ->
                        MusicPlayer.get().syncSpotifyPlaylists())
                .bounds(cx + 2, top + 276 - shrink(), (innerW() - 4) / 2, 20).build());
        addRenderableWidget(new AbstractSliderButton(cx - innerW() / 2, top + 300 - shrink(),
                (innerW() - 4) / 2, 20, Component.empty(),
                (MusicConfig.capsuleScale() - 60) / 100.0) {
            @Override
            protected void updateMessage() {
                setMessage(Component.literal("膠囊大小：" + MusicConfig.capsuleScale() + "%"));
            }
            @Override
            protected void applyValue() {
                MusicConfig.setCapsuleScale(60 + (int) Math.round(value * 100));
                updateMessage();
            }
        });
        addRenderableWidget(Button.builder(Component.literal("← 返回"), b -> {
                    settingsMode = false;
                    rebuildWidgets();
                }).bounds(cx + 2, top + 300 - shrink(), (innerW() - 4) / 2, 20).build());
    }

    /** Hardware decode / GPU info box in the settings submenu. */
    private void drawDecodeInfo(GuiGraphics graphics, int cx, int top) {
        int x = cx - innerW() / 2, y = top + 10, w = innerW(), h = 48;
        graphics.fill(x, y, x + w, y + h, 0x66000000);
        graphics.renderOutline(x, y, w, h, 0x8855FF88);
        String gpu = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_RENDERER);
        String gl = org.lwjgl.opengl.GL11.glGetString(org.lwjgl.opengl.GL11.GL_VERSION);
        String format = MusicPlayer.get().currentFormatInfo();
        graphics.drawString(font, "解碼資訊", x + 6, y + 4, 0x55FF88);
        graphics.drawString(font, "GPU: " + (gpu == null ? "?" : gpu), x + 6, y + 15, 0xCCCCCC);
        graphics.drawString(font, "OpenGL: " + (gl == null ? "?" : gl)
                + "  |  音訊: " + (format.isEmpty() ? "Opus/MP3 (Lavaplayer 原生解碼)" : format),
                x + 6, y + 26, 0xCCCCCC);
        graphics.drawString(font, "輸出: PCM 44.1kHz 16bit 立體聲  |  封面: stb_image 硬體紋理",
                x + 6, y + 37, 0x999999);
    }

    private static Component lyricsLabel() {
        return Component.literal(MusicConfig.showLyrics() ? "歌詞：開" : "歌詞：關");
    }

    private static Component overlayLabel() {
        return Component.translatable(MusicConfig.showOverlay()
                ? "screen.newpipemusic.overlay_on" : "screen.newpipemusic.overlay_off");
    }

    /** Spotube-style siblings: search current title+artist, pick alternative source. */
    private void showSiblings() {
        String query = MusicPlayer.get().nowPlaying();
        if (query == null || query.isBlank()) {
            MusicPlayer.get().reportStatus("目前沒有播放中的歌曲");
            return;
        }
        resultButtons.forEach(this::removeWidget);
        resultButtons.clear();
        MusicPlayer.get().reportStatus("搜尋備援來源：" + query);
        dev.newpipemusic.extractor.ExtractorService.search(query).whenComplete((hits, err) ->
            Minecraft.getInstance().execute(() -> {
                if (err != null || hits == null || hits.isEmpty()) {
                    MusicPlayer.get().reportStatus("找不到備援來源");
                    return;
                }
                resultHits = hits;
                resultSiblings = true;
                resultScroll = 0;
                rebuildResults();
            }));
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
                if (err != null || hits == null) {
                    MusicPlayer.get().reportStatus("搜尋失敗，請再試一次");
                    return;
                }
                if (hits.isEmpty()) {
                    MusicPlayer.get().reportStatus("搜尋不到結果");
                    return;
                }
                resultHits = hits;
                resultSiblings = false;
                resultScroll = 0;
                rebuildResults();
            }));
    }

    private boolean draggingProgress;

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (draggingProgress) {
            int cx = width / 2;
            dragFraction = Math.max(0, Math.min(1, (mouseX - (cx - innerW() / 2)) / (double) innerW()));
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (draggingProgress && dragFraction >= 0) {
            MusicPlayer.get().seekToFraction(dragFraction);
        }
        draggingProgress = false;
        dragFraction = -1;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        int cx = width / 2, top = panelY();
        // Click on progress bar to seek.
        if (mouseX >= cx - innerW() / 2 && mouseX <= cx + innerW() / 2
                && mouseY >= top + PROGRESS_Y - shrink() - 3 && mouseY <= top + PROGRESS_Y - shrink() + 9) {
            draggingProgress = true;
            dragFraction = Math.max(0, Math.min(1, (mouseX - (cx - innerW() / 2)) / (double) innerW()));
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            Minecraft.getInstance().setScreen(null);
            return true;
        }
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
        int panelH = baseH() + (resultButtons.isEmpty() ? 0 : 8 + resultButtons.size() * 22);
        UiStyle.panel(graphics, 0, slide, width, height, eased);

        MusicPlayer player = MusicPlayer.get();
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(cx, height / 2, 0);
        float scale = 0.96f + 0.04f * eased;
        pose.scale(scale, scale, 1f);
        pose.translate(-cx, -height / 2 + slide, 0);

        // Left sidebar: queue preview (reference-inspired layout)
        if (width >= 700 && !settingsMode) {
            int sideW = 200;
            UiStyle.roundedPanel(graphics, 12, 12, sideW, height - 24, 14, eased);
            graphics.drawString(font, "♪ 正在播放", 24, 24, 0xFFFFFFFF, false);
            var titles = new java.util.ArrayList<String>();
            if (!player.nowPlaying().isEmpty()) titles.add("▶ " + player.nowPlaying());
            titles.addAll(player.queueTitles());
            int rows = Math.min(titles.size(), (height - 90) / 18);
            for (int i = 0; i < rows; i++) {
                String label = (i + 1) + ". " + titles.get(i);
                if (label.length() > 24) label = label.substring(0, 23) + "…";
                graphics.drawString(font, label, 24, 44 + i * 18, 0xFFB8C8BE, false);
            }
            if (titles.isEmpty()) {
                graphics.drawString(font, "（清單是空的）", 24, 44, 0xFF7A8A80, false);
            }
            graphics.drawString(font, "共 " + titles.size() + " 首", 24, height - 36, 0xFF7A8A80, false);
            String fmt = player.currentFormatInfo();
            if (!fmt.isEmpty()) graphics.drawString(font, "解碼 " + fmt, 24, height - 52, 0xFF7A8A80, false);
        }

        // Cover art (16:9) or placeholder
        var cover = ThumbnailTexture.get(player.currentThumbnailUrl());
        int coverX = cx - COVER_W / 2, coverY = top + 12;
        if (cover != null) {
            graphics.blit(cover, coverX, coverY, COVER_W, COVER_H - shrink(), 0f, 0f, 192, 108, 192, 108);
            graphics.renderOutline(coverX, coverY, COVER_W, COVER_H - shrink(), 0x8855FF88);
        } else {
            graphics.fill(coverX, coverY, coverX + COVER_W, coverY + COVER_H - shrink(), 0x55141820);
            graphics.renderOutline(coverX, coverY, COVER_W, COVER_H - shrink(), 0x4455FF88);
            graphics.drawCenteredString(font, Component.literal("♪"),
                    cx, coverY + (COVER_H - shrink()) / 2 - 4, 0x88FFAA);
        }

        String now = player.nowPlaying();
        String titleLine = now.isEmpty() ? "尚未播放" : now;
        if (titleLine.length() > 64) titleLine = titleLine.substring(0, 63) + "…";
        graphics.drawCenteredString(font, Component.literal(titleLine),
                cx, top + 124 - shrink(), 0xFFFFFF);

        // Progress bar + time
        long pos = player.positionMs() / 1000, dur = player.durationMs() / 1000;
        int barX = cx - innerW() / 2, barY = top + PROGRESS_Y - shrink();
        graphics.fill(barX - 1, barY - 1, barX + 421, barY + 6, 0xFF000000);
        graphics.fill(barX, barY, barX + innerW(), barY + 5, 0xFF2B2B2B);
        int filled = (int) (innerW() * (dragFraction >= 0 ? dragFraction
                : Math.min(1.0, dur > 0 ? (double) pos / dur : 0)));
        if (filled > 0) {
            graphics.fill(barX, barY, barX + filled, barY + 5, 0xFF3FA33F);
            graphics.fill(barX, barY, barX + filled, barY + 2, 0xFF5FC75F);
        }
        int handleX = barX + Math.max(0, Math.min(414, filled - 3));
        graphics.fill(handleX - 1, barY - 3, handleX + 7, barY + 8, 0xFF000000);
        graphics.fill(handleX, barY - 2, handleX + 6, barY + 7, 0xFFC6C6C6);
        graphics.fill(handleX, barY - 2, handleX + 6, barY - 1, 0xFFFFFFFF);
        String time = dur > 0
                ? String.format("%d:%02d / %d:%02d", pos / 60, pos % 60, dur / 60, dur % 60)
                : "--:-- / --:--";
        graphics.drawCenteredString(font, Component.literal(time), cx, barY + 8, 0xAAAAAA);

        // Small stream URL under the controls
        String stream = player.currentStreamUrl();
        if (!stream.isEmpty()) {
            String shown = stream.length() > 72 ? stream.substring(0, 71) + "…" : stream;
            String formatInfo = player.currentFormatInfo();
            if (!formatInfo.isEmpty()) shown = shown + "  [" + formatInfo + "]";
            var p2 = graphics.pose();
            p2.pushPose();
            p2.translate(cx, top + 194 - shrink(), 0);
            p2.scale(0.7f, 0.7f, 1f);
            graphics.drawCenteredString(font, Component.literal(shown), 0, 0, 0x777777);
            p2.popPose();
        }

        String status = player.statusMessage();
        if (!status.isEmpty()) {
            graphics.drawCenteredString(font, Component.literal(status),
                    cx, top + 300 - shrink(), 0xCCCCCC);
        }

        // Bottom player bar (modern layout, our own styling)
        UiStyle.roundedPanel(graphics, 12, height - 64, width - 24, 52, 16, eased);
        String fmt = player.currentFormatInfo();
        if (!fmt.isEmpty()) {
            graphics.drawString(font, "解碼 " + fmt, width - 12 - font.width("解碼 " + fmt) - 8,
                    height - 34, 0xFF9FB8A8, false);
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
