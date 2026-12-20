package dev.newpipemusic.client;

import dev.newpipemusic.player.MusicPlayer;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

/** Floating now-playing box in the top-right corner. */
public final class MusicOverlay {
    public static final IGuiOverlay OVERLAY = (gui, graphics, partialTick, width, height) -> {
        if (!MusicConfig.showOverlay()) {
            return;
        }
        MusicPlayer player = MusicPlayer.get();
        String now = player.nowPlaying();
        if (now.isEmpty() || player.state() == MusicPlayer.State.IDLE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        String line = (player.state() == MusicPlayer.State.PAUSED ? "⏸ " : "♪ ") + now;
        if (line.length() > 48) line = line.substring(0, 47) + "…";
        int textWidth = mc.font.width(line);
        int boxWidth = Math.min(textWidth + 12, width - 8);
        int x = width - boxWidth - 4;
        int y = 4;
        graphics.fill(x, y, x + boxWidth, y + 20, 0x90000000);
        long dur = player.durationMs();
        if (dur > 0) {
            int filled = (int) (boxWidth * Math.min(1.0, (double) player.positionMs() / dur));
            graphics.fill(x, y + 18, x + filled, y + 20, 0xFF55FF55);
        }
        graphics.drawString(mc.font, line, x + 6, y + 4, 0xFFFFFF, false);
    };

    private MusicOverlay() {
    }
}
