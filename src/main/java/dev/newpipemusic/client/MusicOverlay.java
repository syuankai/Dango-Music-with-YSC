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
        // Mini player: now playing + time + next in queue.
        String line = (player.state() == MusicPlayer.State.PAUSED ? "⏸ " : "♪ ") + now;
        line = truncate(mc, line, 260);
        long pos = player.positionMs() / 1000, dur = player.durationMs() / 1000;
        String time = dur > 0 ? String.format("%d:%02d / %d:%02d", pos / 60, pos % 60, dur / 60, dur % 60) : "";
        String next = player.nextTitle();
        String sub = (next.isEmpty() ? "" : "⏭ " + next)
                + (player.queueSize() > 0 ? "  （清單 " + player.queueSize() + " 首）" : "");
        sub = truncate(mc, sub, 260);
        String lyric = "";
        if (MusicConfig.showLyrics()) {
            lyric = player.currentLyric();
            if (lyric.isEmpty() && "notfound".equals(player.lyricsState())) {
                lyric = "無法獲取歌詞";
            } else if (lyric.isEmpty() && "loading".equals(player.lyricsState())) {
                lyric = "歌詞載入中…";
            }
        }
        lyric = truncate(mc, lyric, 246);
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
        float slideProgress = Math.min(1f, (System.currentTimeMillis() - songChangedAt) / 380f);
        float eased = UiStyle.easeOut(slideProgress);
        int x = width - boxWidth - 4 + (int) ((1f - eased) * (boxWidth + 8));
        int y = 4;
        UiStyle.panel(graphics, x, y, boxWidth, boxHeight, Math.max(0.35f, eased));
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
            graphics.fill(x + 1, y + boxHeight - 3, x + filled, y + boxHeight - 1, 0xFF55FF88);
            graphics.fill(x + 1, y + boxHeight - 4, x + filled, y + boxHeight - 3, 0x6655FF88);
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
