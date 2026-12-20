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
    private static volatile boolean ready;

    private ThumbnailTexture() {}

    /** Returns the texture location if the cover for {@code url} is ready, else null. */
    static ResourceLocation get(String url) {
        if (url == null || url.isBlank()) return null;
        if (!url.equals(loadingUrl)) {
            loadingUrl = url;
            ready = false;
            load(url);
        }
        return ready ? LOCATION : null;
    }

    /** YouTube thumbnails are JPEG/WebP; NativeImage only reads PNG, so decode via ImageIO. */
    private static NativeImage decode(byte[] bytes) throws Exception {
        try {
            return NativeImage.read(new ByteArrayInputStream(bytes));
        } catch (Exception notPng) {
            java.awt.image.BufferedImage buffered =
                    javax.imageio.ImageIO.read(new ByteArrayInputStream(bytes));
            if (buffered == null) return null;
            int w = buffered.getWidth(), h = buffered.getHeight();
            NativeImage image = new NativeImage(w, h, false);
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = buffered.getRGB(x, y);
                    int abgr = (argb & 0xFF000000)
                            | ((argb & 0xFF) << 16)
                            | (argb & 0xFF00)
                            | ((argb >> 16) & 0xFF);
                    image.setPixelRGBA(x, y, abgr);
                }
            }
            return image;
        }
    }

    private static String fallbackUrl(String url) {
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("/vi(?:_webp)?/([A-Za-z0-9_-]{6,})/").matcher(url);
        return m.find() ? "https://i.ytimg.com/vi/" + m.group(1) + "/hqdefault.jpg" : null;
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
                    if (fallback != null && !fallback.equals(url)) {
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
                    if (!url.equals(loadingUrl)) { image.close(); return; }
                    mc.getTextureManager().register(LOCATION, new DynamicTexture(image));
                    ready = true;
                });
            } catch (Exception e) {
                NewPipeMusicMod.LOGGER.warn("Cover thumbnail failed: {}", e.getMessage());
            }
        });
    }
}
