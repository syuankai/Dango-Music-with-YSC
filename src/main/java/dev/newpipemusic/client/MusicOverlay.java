package dev.newpipemusic.client;

import dev.newpipemusic.player.MusicPlayer;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

/** Floating now-playing box in the top-right corner. */
public final class MusicOverlay {
    private static String cachedKey = "";
    private static int cachedWidth;
    private static String lastNow = "";
    private static long songChangedAt;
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
        // Mini player: now playing + time + next in queue.
        String line = (player.state() == MusicPlayer.State.PAUSED ? "⏸ " : "♪ ") + now;
        if (line.length() > 48) line = line.substring(0, 47) + "…";
        long pos = player.positionMs() / 1000, dur = player.durationMs() / 1000;
        String time = dur > 0 ? String.format("%d:%02d / %d:%02d", pos / 60, pos % 60, dur / 60, dur % 60) : "";
        String next = player.nextTitle();
        String sub = (next.isEmpty() ? "" : "⏭ " + next)
                + (player.queueSize() > 0 ? "  （清單 " + player.queueSize() + " 首）" : "");
        if (sub.length() > 48) sub = sub.substring(0, 47) + "…";
        String lyric = MusicConfig.showLyrics() ? player.currentLyric() : "";
        if (lyric.length() > 48) lyric = lyric.substring(0, 47) + "…";
        String key = line + "|" + sub + "|" + lyric;
        if (!key.equals(cachedKey)) {
            cachedKey = key;
            cachedWidth = Math.max(mc.font.width(line), Math.max(mc.font.width(sub), mc.font.width(lyric) + 14));
        }
        var cover = ThumbnailTexture.get(player.currentThumbnailUrl());
        int coverSize = cover == null ? 0 : 32;
        int textWidth = Math.max(cachedWidth, mc.font.width(time));
        int boxWidth = Math.min(textWidth + 12 + coverSize, width - 8);
        int boxHeight = Math.max((sub.isEmpty() ? 32 : 44) + (lyric.isEmpty() ? 0 : 12),
                coverSize + 8);
        if (!now.equals(lastNow)) { lastNow = now; songChangedAt = System.currentTimeMillis(); }
        // Slide in from the right edge on song change (ease-out, 300ms).
        float slideProgress = Math.min(1f, (System.currentTimeMillis() - songChangedAt) / 300f);
        float eased = 1f - (1f - slideProgress) * (1f - slideProgress);
        int x = width - boxWidth - 4 + (int) ((1f - eased) * (boxWidth + 8));
        int y = 4;
        graphics.fill(x, y, x + boxWidth, y + boxHeight, 0x90000000);
        int tx = x + 6 + coverSize;
        if (cover != null) {
            // Cover thumbnails are 16:9; crop center square via UV.
            graphics.blit(cover, x + 4, y + 4, 28, 28, 40f, 0f, 100, 100, 180, 100);
        }
        graphics.drawString(mc.font, line, tx, y + 4, 0xFFFFFF, false);
        if (!time.isEmpty()) {
            graphics.drawString(mc.font, time, tx, y + 16, 0xAAAAAA, false);
        }
        if (!sub.isEmpty()) {
            graphics.drawString(mc.font, sub, tx, y + 28, 0x88CCFF, false);
        }
        if (!lyric.isEmpty()) {
            graphics.drawString(mc.font, "🎤 " + lyric, tx,
                    y + boxHeight - 14, 0xFFE8A0, false);
        }
        if (dur > 0) {
            int filled = (int) (boxWidth * Math.min(1.0, (double) pos / dur));
            graphics.fill(x, y + boxHeight - 2, x + filled, y + boxHeight, 0xFF55FF55);
        }
    };

    private MusicOverlay() {
    }
}
