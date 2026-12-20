package dev.newpipemusic.client;

import dev.newpipemusic.player.MusicPlayer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/** Playlist manager: list queued songs, delete one / all, add by URL or keyword. */
public class PlaylistScreen extends Screen {
    private static final int ROWS = 10;
    private final Screen parent;
    private EditBox input;
    private int scroll;
    private long openedAt;

    public PlaylistScreen(Screen parent) {
        super(Component.literal("管理播放清單"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        openedAt = System.currentTimeMillis();
        rebuild();
    }

    private void rebuild() {
        clearWidgets();
        int cx = width / 2;
        int top = height / 2 - 126;
        input = new EditBox(font, cx - 156, top, 228, 20, Component.literal("新增歌曲"));
        input.setMaxLength(512);
        input.setHint(Component.literal("貼網址或輸入關鍵字新增…"));
        addRenderableWidget(input);
        addRenderableWidget(Button.builder(Component.literal("＋ 新增"), b -> {
                    String text = input.getValue().trim();
                    if (!text.isEmpty()) {
                        MusicPlayer.get().enqueue(text);
                        input.setValue("");
                        Minecraft.getInstance().execute(this::rebuild);
                    }
                }).bounds(cx + 76, top, 80, 20).build());

        List<String> titles = MusicPlayer.get().queueTitles();
        scroll = Math.max(0, Math.min(scroll, Math.max(0, titles.size() - ROWS)));
        for (int row = 0; row < ROWS && scroll + row < titles.size(); row++) {
            int index = scroll + row;
            String label = (index + 1) + ". " + titles.get(index);
            if (label.length() > 42) label = label.substring(0, 41) + "…";
            int y = top + 26 + row * 22;
            addRenderableWidget(Button.builder(Component.literal(label), b -> {})
                    .bounds(cx - 156, y, 268, 20).build());
            addRenderableWidget(Button.builder(Component.literal("✕"), b -> {
                        MusicPlayer.get().removeFromQueue(index);
                        rebuild();
                    }).bounds(cx + 116, y, 40, 20).build());
        }

        int bottom = top + 26 + ROWS * 22 + 6;
        addRenderableWidget(Button.builder(Component.literal("🗑 清空整個播放清單"), b -> {
                    MusicPlayer.get().clearQueue();
                    scroll = 0;
                    rebuild();
                }).bounds(cx - 156, bottom, 152, 20).build());
        addRenderableWidget(Button.builder(Component.literal("← 返回"), b ->
                        Minecraft.getInstance().setScreen(parent))
                .bounds(cx + 4, bottom, 152, 20).build());
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int size = MusicPlayer.get().queueSize();
        int next = Math.max(0, Math.min(scroll - (int) Math.signum(delta),
                Math.max(0, size - ROWS)));
        if (next != scroll) {
            scroll = next;
            rebuild();
        }
        return true;
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
      try {
        renderBackground(graphics);
        int cx = width / 2;
        float eased = UiStyle.easeOut(Math.min(1f,
                (System.currentTimeMillis() - openedAt) / 280f));
        int slide = (int) ((1f - eased) * 22);
        UiStyle.panel(graphics, cx - 172, height / 2 - 156 + slide, 344, 300, eased);
        var pose = graphics.pose();
        pose.pushPose();
        pose.translate(0, slide, 0);
        super.render(graphics, mouseX, mouseY - slide, partialTick);
        pose.popPose();
        int count = MusicPlayer.get().queueSize();
        graphics.drawCenteredString(font,
                Component.literal("播放清單（" + count + " 首）" + (count > ROWS ? "　滾輪捲動" : "")),
                cx, height / 2 - 150, 0xFFFFFF);
        if (count == 0) {
            graphics.drawCenteredString(font, Component.literal("（目前是空的）"),
                    cx, height / 2 - 56, 0xAAAAAA);
        }
      } catch (Throwable e) {
        dev.newpipemusic.NewPipeMusicMod.LOGGER.error("Screen render failed", e);
      }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_ESCAPE) {
            Minecraft.getInstance().setScreen(parent);
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
