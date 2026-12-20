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
    static void panel(GuiGraphics g, int x, int y, int w, int h, float alpha) {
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
