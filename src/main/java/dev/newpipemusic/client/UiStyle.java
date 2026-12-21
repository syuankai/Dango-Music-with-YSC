package dev.newpipemusic.client;

import net.minecraft.client.gui.GuiGraphics;

/** Frosted-glass-ish panels + easing helpers. Pure GuiGraphics fills, no shaders. */
final class UiStyle {
    private UiStyle() {}

    /** Cubic ease-out: fast start, soft landing. */
    static float easeOut(float t) {
        t = Math.max(0f, Math.min(1f, t));
        float u = 1f - t;
        return 1f - u * u * u;
    }

    static int withAlpha(int argb, float alpha) {
        int a = (int) (((argb >>> 24) & 0xFF) * Math.max(0f, Math.min(1f, alpha)));
        return (a << 24) | (argb & 0x00FFFFFF);
    }

    /**
     * Layered translucent panel: drop shadow, dark glass body, lighter top
     * sheen (fake blur highlight), hairline border with green tint.
     */
    /** Rounded-corner glass panel (pill style), radius in pixels. */
    static void roundedPanel(GuiGraphics g, int x, int y, int w, int h, int radius, float alpha) {
        int body = (MusicConfig.panelColor() & 0x00FFFFFF)
                | ((MusicConfig.glassOpacity() * 255 / 100) << 24);
        int color = withAlpha(body, alpha);
        // shadow
        roundedFill(g, x + 2, y + 3, w, h, radius, withAlpha(0x55000000, alpha));
        roundedFill(g, x, y, w, h, radius, color);
        // top sheen
        roundedFill(g, x + 1, y + 1, w - 2, Math.min(18, h / 2), radius - 1,
                withAlpha(0x22FFFFFF, alpha));
        // hairline border (top/bottom/left/right, corners approximated)
        int border = withAlpha(0x8855FF88, alpha);
        g.fill(x + radius, y, x + w - radius, y + 1, border);
        g.fill(x + radius, y + h - 1, x + w - radius, y + h, border);
        g.fill(x, y + radius, x + 1, y + h - radius, border);
        g.fill(x + w - 1, y + radius, x + w, y + h - radius, border);
    }

    private static void roundedFill(GuiGraphics g, int x, int y, int w, int h,
                                    int radius, int color) {
        int r = Math.max(0, Math.min(radius, Math.min(w, h) / 2));
        g.fill(x + r, y, x + w - r, y + h, color);
        g.fill(x, y + r, x + w, y + h - r, color);
        for (int i = 0; i < r; i++) {
            int inset = r - (int) Math.sqrt(r * r - (r - i - 1) * (r - i - 1));
            g.fill(x + inset, y + i, x + r, y + i + 1, color);
            g.fill(x + w - r, y + i, x + w - inset, y + i + 1, color);
            g.fill(x + inset, y + h - i - 1, x + r, y + h - i, color);
            g.fill(x + w - r, y + h - i - 1, x + w - inset, y + h - i, color);
        }
    }

    static void panel(GuiGraphics g, int x, int y, int w, int h, float alpha) {
        roundedPanel(g, x, y, w, h, 12, alpha);
        if (true) return;
        // shadow
        g.fill(x + 3, y + 4, x + w + 3, y + h + 4, withAlpha(0x66000000, alpha));
        // glass body
        int body = (MusicConfig.panelColor() & 0x00FFFFFF)
                | ((MusicConfig.glassOpacity() * 255 / 100) << 24);
        g.fill(x, y, x + w, y + h, withAlpha(body, alpha));
        // top sheen gradient (three bands, fading down)
        int sheenH = Math.min(36, h / 3);
        g.fill(x + 1, y + 1, x + w - 1, y + 1 + sheenH / 3, withAlpha(0x2EFFFFFF, alpha));
        g.fill(x + 1, y + 1 + sheenH / 3, x + w - 1, y + 1 + sheenH * 2 / 3, withAlpha(0x1AFFFFFF, alpha));
        g.fill(x + 1, y + 1 + sheenH * 2 / 3, x + w - 1, y + 1 + sheenH, withAlpha(0x0DFFFFFF, alpha));
        // bottom accent glow
        g.fill(x + 1, y + h - 3, x + w - 1, y + h - 1, withAlpha(0x3355FF88, alpha));
        // border + top edge highlight
        g.renderOutline(x, y, w, h, withAlpha(0xCC55FF88, alpha));
        g.fill(x + 1, y, x + w - 1, y + 1, withAlpha(0xAAFFFFFF, alpha));
    }
}
