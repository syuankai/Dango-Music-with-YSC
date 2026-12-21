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
      try {
        if (!MusicConfig.showOverlay()) {
            return;
        }
        MusicPlayer player = MusicPlayer.get();
        String now = player.nowPlaying();
        if (now.isEmpty() || player.state() == MusicPlayer.State.IDLE) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        // Pill mini-player: cover left, title/artist, progress with times.
        String title = now;
        String artist = "";
        int split = now.lastIndexOf(" - ");
        if (split > 0) {
            title = now.substring(0, split);
            artist = now.substring(split + 3);
        }
        if (player.state() == MusicPlayer.State.PAUSED) title = "⏸ " + title;
        long pos = player.positionMs() / 1000, dur = player.durationMs() / 1000;
        String lyric = "";
        if (MusicConfig.showLyrics()) {
            lyric = player.currentLyric();
            if (lyric.isEmpty() && "notfound".equals(player.lyricsState())) lyric = "無法獲取歌詞";
            else if (lyric.isEmpty() && "loading".equals(player.lyricsState())) lyric = "歌詞載入中…";
        }
        var cover = ThumbnailTexture.get(player.currentThumbnailUrl());
        int boxWidth = Math.min(300 * MusicConfig.capsuleScale() / 100, width - 8);
        int boxHeight = (lyric.isEmpty() ? 62 : 76) * MusicConfig.capsuleScale() / 100;
        if (!now.equals(lastNow)) { lastNow = now; songChangedAt = System.currentTimeMillis(); }
        float slideProgress = Math.min(1f, (System.currentTimeMillis() - songChangedAt) / 380f);
        float eased = UiStyle.easeOut(slideProgress);
        int x = width - boxWidth - 6 + (int) ((1f - eased) * (boxWidth + 12));
        int y = 6;
        UiStyle.roundedPanel(graphics, x, y, boxWidth, boxHeight, 14, Math.max(0.35f, eased));
        int coverSize = 44;
        if (cover != null) {
            graphics.blit(cover, x + 9, y + 9, coverSize, coverSize, 40f, 0f, 100, 100, 180, 100);
        } else {
            graphics.fill(x + 9, y + 9, x + 9 + coverSize, y + 9 + coverSize, 0x55141820);
            graphics.drawCenteredString(mc.font, "♪", x + 9 + coverSize / 2, y + 26, 0xFF9FB8A8);
        }
        int tx = x + 9 + coverSize + 10;
        int textW = boxWidth - (tx - x) - 12;
        graphics.drawString(mc.font, truncate(mc, title, textW), tx, y + 10, 0xFFFFFFFF, false);
        if (!artist.isEmpty()) {
            graphics.drawString(mc.font, truncate(mc, artist, textW), tx, y + 23, 0xFFB8C8BE, false);
        }
        // progress bar with elapsed / remaining
        int barY = y + 44;
        int barX = tx;
        int barW = textW;
        graphics.fill(barX, barY, barX + barW, barY + 3, 0x55FFFFFF);
        if (dur > 0) {
            int filled = (int) (barW * Math.min(1.0, (double) pos / dur));
            graphics.fill(barX, barY, barX + filled, barY + 3, 0xFFFFFFFF);
            String elapsed = String.format("%d:%02d", pos / 60, pos % 60);
            String remain = String.format("-%d:%02d", (dur - pos) / 60, (dur - pos) % 60);
            graphics.drawString(mc.font, elapsed, barX, barY + 6, 0xFFB8C8BE, false);
            graphics.drawString(mc.font, remain,
                    barX + barW - mc.font.width(remain), barY + 6, 0xFFB8C8BE, false);
        }
        if (!lyric.isEmpty()) {
            graphics.drawString(mc.font, truncate(mc, "🎤 " + lyric, boxWidth - 24),
                    x + 12, y + boxHeight - 14, 0xFFE8A0, false);
        }
      } catch (Throwable e) {
        dev.newpipemusic.NewPipeMusicMod.LOGGER.error("Overlay render failed", e);
      }
    };

    private MusicOverlay() {
    }
    /** Truncate by pixel width (CJK chars are wide; char count is not enough). */
    private static String truncate(Minecraft mc, String s, int maxWidth) {
        if (mc.font.width(s) <= maxWidth) return s;
        String ellipsis = "…";
        int lo = 0, hi = s.length();
        while (lo < hi) {
            int mid = (lo + hi + 1) / 2;
            if (mc.font.width(s.substring(0, mid) + ellipsis) <= maxWidth) lo = mid;
            else hi = mid - 1;
        }
        return s.substring(0, lo) + ellipsis;
    }

}
