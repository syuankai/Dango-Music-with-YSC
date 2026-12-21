package dev.newpipemusic.client;

import dev.newpipemusic.player.MusicPlayer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/** Play history: newest first, click to replay, stored locally. */
public class HistoryScreen extends Screen {
    private static final int ROWS = 10;
    private static final DateTimeFormatter FORMAT =
            DateTimeFormatter.ofPattern("MM/dd HH:mm").withZone(ZoneId.systemDefault());
    private final Screen parent;
    private int scroll;
    private long openedAt;

    public HistoryScreen(Screen parent) {
        super(Component.literal("播放歷史"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        openedAt = System.currentTimeMillis();
        rebuild();
    }

    private int panelW() { return Math.min(440, Math.max(300, width - 16)); }

    private void rebuild() {
        clearWidgets();
        int cx = width / 2;
        int top = Math.max(8, height / 2 - 140);
        int w = panelW();
        List<String[]> history = MusicPlayer.get().playHistory();
        scroll = Math.max(0, Math.min(scroll, Math.max(0, history.size() - ROWS)));
        for (int row = 0; row < ROWS && scroll + row < history.size(); row++) {
            String[] entry = history.get(scroll + row);
            String when;
            try {
                when = FORMAT.format(Instant.ofEpochSecond(Long.parseLong(entry[0])));
            } catch (Exception e) { when = ""; }
            String label = when + "  " + entry[1];
            int maxChars = Math.max(16, (w - 40) / 6);
            if (label.length() > maxChars) label = label.substring(0, maxChars - 1) + "…";
            String url = entry[2];
            addRenderableWidget(Button.builder(Component.literal(label), b -> {
                        MusicPlayer.get().play(url);
                        onClose();
                    }).bounds(cx - w / 2 + 12, top + 26 + row * 22, w - 24, 20).build());
        }
        int bottom = top + 26 + ROWS * 22 + 6;
        addRenderableWidget(Button.builder(Component.literal("🗑 清空歷史"), b -> {
                    MusicPlayer.get().clearHistory();
                    rebuild();
                }).bounds(cx - w / 2 + 12, bottom, (w - 28) / 2, 20).build());
        addRenderableWidget(Button.builder(Component.literal("← 返回"), b -> onClose())
                .bounds(cx + 2, bottom, (w - 28) / 2, 20).build());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int size = MusicPlayer.get().playHistory().size();
        int next = Math.max(0, Math.min(scroll - (int) Math.signum(delta),
                Math.max(0, size - ROWS)));
        if (next != scroll) { scroll = next; rebuild(); }
        return true;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
      try {
        renderBackground(graphics);
        float eased = UiStyle.easeOut((System.currentTimeMillis() - openedAt) / 280f);
        int slide = (int) ((1 - eased) * 14);
        int cx = width / 2;
        int top = Math.max(8, height / 2 - 140);
        int w = panelW();
        UiStyle.panel(graphics, cx - w / 2, top - 6 + slide, w, 300, eased);
        graphics.drawCenteredString(font, "📜 播放歷史（點選重播）", cx, top + 8, 0xFFE8FFF0);
        if (MusicPlayer.get().playHistory().isEmpty()) {
            graphics.drawCenteredString(font, "還沒有播放紀錄", cx, top + 60, 0xFF9FB8A8);
        }
        super.render(graphics, mouseX, mouseY, partialTick);
      } catch (Throwable e) {
        dev.newpipemusic.NewPipeMusicMod.LOGGER.error("HistoryScreen render error", e);
      }
    }

    @Override
    public void onClose() {
        net.minecraft.client.Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() { return false; }
}
