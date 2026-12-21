package dev.newpipemusic.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.newpipemusic.NewPipeMusicMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/** Downloads the current track's cover thumbnail and registers it as a texture. */
final class ThumbnailTexture {
    private static final ResourceLocation LOCATION =
            new ResourceLocation("newpipemusic", "cover");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NORMAL).build();
    private static String loadingUrl = "";
    private static final java.util.Set<String> attempted =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private static volatile boolean ready;

    private ThumbnailTexture() {}

    /** Returns the texture location if the cover for {@code url} is ready, else null. */
    static ResourceLocation get(String url) {
        if (url == null || url.isBlank()) return null;
        if (!url.equals(loadingUrl)) {
            loadingUrl = url;
            ready = false;
            // Primary thumbnails are often WebP (stb cannot decode); the classic
            // hqdefault.jpg is always JPEG.
            String jpeg = fallbackUrl(url);
            load(jpeg != null ? jpeg : url);
        }
        return ready ? LOCATION : null;
    }

    /** Decode JPEG/PNG/WebP via LWJGL stb_image (ImageIO is unreliable inside MC). */
    private static NativeImage decode(byte[] bytes) {
        java.nio.ByteBuffer buffer = org.lwjgl.system.MemoryUtil.memAlloc(bytes.length);
        try {
            buffer.put(bytes).flip();
            int[] w = new int[1], h = new int[1], channels = new int[1];
            java.nio.ByteBuffer pixels = org.lwjgl.stb.STBImage.stbi_load_from_memory(
                    buffer, w, h, channels, 4);
            if (pixels == null) return null;
            try {
                NativeImage image = new NativeImage(w[0], h[0], false);
                for (int y = 0; y < h[0]; y++) {
                    for (int x = 0; x < w[0]; x++) {
                        int i = (y * w[0] + x) * 4;
                        int r = pixels.get(i) & 0xFF, g = pixels.get(i + 1) & 0xFF;
                        int b = pixels.get(i + 2) & 0xFF, a = pixels.get(i + 3) & 0xFF;
                        // Rounded-corner mask: transparent outside corner radius
                        int radius = Math.min(w[0], h[0]) / 8;
                        int cx = x < radius ? radius - x : x >= w[0] - radius ? x - (w[0] - radius - 1) : 0;
                        int cy = y < radius ? radius - y : y >= h[0] - radius ? y - (h[0] - radius - 1) : 0;
                        if (cx > 0 && cy > 0 && cx * cx + cy * cy > radius * radius) a = 0;
                        image.setPixelRGBA(x, y, (a << 24) | (b << 16) | (g << 8) | r);
                    }
                }
                return image;
            } finally {
                org.lwjgl.stb.STBImage.stbi_image_free(pixels);
            }
        } finally {
            org.lwjgl.system.MemoryUtil.memFree(buffer);
        }
    }

    private static String fallbackUrl(String url) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("/vi(?:_webp)?/([A-Za-z0-9_-]{6,})/").matcher(url);
        return m.find() ? "https://i.ytimg.com/vi/" + m.group(1) + "/mqdefault.jpg" : null;
    }

    private static void load(String url) {
        CompletableFuture.runAsync(() -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                        .header("User-Agent", "Mozilla/5.0")
                        .timeout(Duration.ofSeconds(10)).GET().build();
                var response = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray());
                byte[] bytes = response.body();
                NativeImage image = response.statusCode() == 200 ? decode(bytes) : null;
                if (image == null) {
                    // Fallback: derive the classic JPEG thumbnail from the video id.
                    String fallback = fallbackUrl(url);
                    if (fallback != null && !fallback.equals(url) && attempted.add(fallback)) {
                        NewPipeMusicMod.LOGGER.info(
                                "Cover primary failed ({}), trying {}", response.statusCode(), fallback);
                        loadingUrl = fallback;
                        load(fallback);
                    } else {
                        NewPipeMusicMod.LOGGER.warn("Cover thumbnail undecodable: {} ({} bytes)",
                                url, bytes == null ? 0 : bytes.length);
                    }
                    return;
                }
                Minecraft mc = Minecraft.getInstance();
                mc.execute(() -> {
                    if (loadingUrl.isEmpty()) { image.close(); return; }
                    mc.getTextureManager().register(LOCATION, new DynamicTexture(image));
                    ready = true;
                });
            } catch (Exception e) {
                NewPipeMusicMod.LOGGER.warn("Cover thumbnail failed: {}", e.getMessage());
            }
        });
    }
}
