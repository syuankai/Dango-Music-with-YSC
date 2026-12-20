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

    private static void load(String url) {
        CompletableFuture.runAsync(() -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                        .header("User-Agent", "Mozilla/5.0")
                        .timeout(Duration.ofSeconds(10)).GET().build();
                byte[] bytes = HTTP.send(request, HttpResponse.BodyHandlers.ofByteArray()).body();
                NativeImage image = NativeImage.read(new ByteArrayInputStream(bytes));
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
