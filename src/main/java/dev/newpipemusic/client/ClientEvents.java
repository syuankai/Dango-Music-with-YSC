package dev.newpipemusic.client;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import dev.newpipemusic.NewPipeMusicMod;
import dev.newpipemusic.player.MusicPlayer;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.util.Lazy;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;
import com.mojang.blaze3d.platform.InputConstants;

/** Keybind (default M), client tick handling and /music client commands. */
public final class ClientEvents {
    public static final Lazy<KeyMapping> OPEN_KEY = Lazy.of(() -> new KeyMapping(
            "key.newpipemusic.open",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_M, "key.categories.newpipemusic"));

    private ClientEvents() {
    }

    @Mod.EventBusSubscriber(modid = NewPipeMusicMod.MOD_ID,
            bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
    public static final class ModBus {
        @SubscribeEvent
        public static void registerKeys(RegisterKeyMappingsEvent event) {
            event.register(OPEN_KEY.get());
        }

        @SubscribeEvent
        public static void registerOverlays(RegisterGuiOverlaysEvent event) {
            event.registerAboveAll("now_playing", MusicOverlay.OVERLAY);
        }
    }

    @Mod.EventBusSubscriber(modid = NewPipeMusicMod.MOD_ID,
            bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class ForgeBus {
        @SubscribeEvent
        public static void onClientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) {
                return;
            }
            while (OPEN_KEY.get().consumeClick()) {
                Minecraft.getInstance().setScreen(new MusicScreen());
            }
        }

        @SubscribeEvent
        public static void registerCommands(RegisterClientCommandsEvent event) {
            event.getDispatcher().register(Commands.literal("music")
                    .then(Commands.literal("open").executes(ctx -> {
                        Minecraft mc = Minecraft.getInstance();
                        mc.execute(() -> mc.setScreen(new MusicScreen()));
                        return 1;
                    }))
                    .then(Commands.literal("spotify")
                            .then(Commands.literal("login").executes(ctx -> {
                                String url = dev.newpipemusic.extractor.SpotifyAccount.authorizeUrl();
                                ctx.getSource().sendSystemMessage(Component.literal(
                                        url.isEmpty()
                                                ? dev.newpipemusic.extractor.SpotifyAccount.reload()
                                                : "在瀏覽器開啟並授權，然後把跳轉網址貼回來："
                                                        + "\n" + url
                                                        + "\n/music spotify code <貼上整個網址>"));
                                return 1;
                            }))
                            .then(Commands.literal("code")
                                    .then(Commands.argument("code", StringArgumentType.greedyString())
                                            .executes(ctx -> {
                                                dev.newpipemusic.extractor.SpotifyAccount
                                                        .exchangeCode(StringArgumentType.getString(ctx, "code"))
                                                        .whenComplete((msg, err) ->
                                                                MusicPlayer.get().reportStatus(
                                                                        err == null ? msg : "Spotify 登入失敗"));
                                                return 1;
                                            })))
                            .then(Commands.literal("sync").executes(ctx -> {
                                MusicPlayer.get().syncSpotifyPlaylists();
                                return 1;
                            }))
                            .then(Commands.literal("status").executes(ctx -> {
                                ctx.getSource().sendSystemMessage(Component.literal(
                                        dev.newpipemusic.extractor.SpotifyAccount.reload()));
                                return 1;
                            }))));
        }
    }
}
