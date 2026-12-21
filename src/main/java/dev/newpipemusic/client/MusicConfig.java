package dev.newpipemusic.client;

import net.minecraftforge.fml.loading.FMLPaths;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Tiny persisted client settings (config/newpipemusic.properties). */
public final class MusicConfig {
    private static boolean showOverlay = true;
    private static int volume = 80;
    private static boolean showLyrics = true;
    /** Panel background presets: name + ARGB glass body color. */
    public static final String[] PANEL_COLOR_NAMES = {"墨綠", "深藍", "紫夜", "酒紅", "炭黑", "櫻粉"};
    public static final int[] PANEL_COLORS = {
            0x8C10161C, 0x8C0E1626, 0x8C1A1026, 0x8C261014, 0x8C141414, 0x8C26141E};
    private static int panelColorIndex;
    private static int glassOpacity = 55; // percent
    private static int capsuleScale = 100; // percent
    private static boolean loaded;

    private MusicConfig() {
    }

    private static Path file() {
        return FMLPaths.CONFIGDIR.get().resolve("newpipemusic.properties");
    }

    private static synchronized void load() {
        if (loaded) {
            return;
        }
        loaded = true;
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file())) {
            props.load(in);
            showOverlay = Boolean.parseBoolean(props.getProperty("showOverlay", "true"));
            volume = Integer.parseInt(props.getProperty("volume", "80"));
            showLyrics = Boolean.parseBoolean(props.getProperty("showLyrics", "true"));
            panelColorIndex = Math.floorMod(
                    Integer.parseInt(props.getProperty("panelColor", "0")), PANEL_COLORS.length);
            glassOpacity = Math.max(15, Math.min(100,
                    Integer.parseInt(props.getProperty("glassOpacity", "55"))));
            capsuleScale = Math.max(60, Math.min(160,
                    Integer.parseInt(props.getProperty("capsuleScale", "100"))));
        } catch (IOException ignored) {
            // first run: defaults
        }
    }

    public static boolean showLyrics() { load(); return showLyrics; }

    public static synchronized void setShowLyrics(boolean value) {
        load(); showLyrics = value; save();
    }

    public static boolean showOverlay() {
        load();
        return showOverlay;
    }

    public static int volume() { load(); return volume; }

    public static synchronized void setVolume(int value) {
        load();
        volume = Math.max(0, Math.min(100, value));
        save();
    }

    public static synchronized void setShowOverlay(boolean value) {
        load();
        showOverlay = value;
        save();
    }

    public static int panelColor() { load(); return PANEL_COLORS[panelColorIndex]; }

    public static String panelColorName() { load(); return PANEL_COLOR_NAMES[panelColorIndex]; }

    public static synchronized String cyclePanelColor() {
        load();
        panelColorIndex = (panelColorIndex + 1) % PANEL_COLORS.length;
        save();
        return PANEL_COLOR_NAMES[panelColorIndex];
    }

    public static int glassOpacity() { load(); return glassOpacity; }

    public static synchronized void setGlassOpacity(int value) {
        load();
        glassOpacity = Math.max(15, Math.min(100, value));
        save();
    }

    public static int capsuleScale() { load(); return capsuleScale; }

    public static synchronized void setCapsuleScale(int value) {
        load();
        capsuleScale = Math.max(60, Math.min(160, value));
        save();
    }

    private static void save() {
        Properties props = new Properties();
        props.setProperty("showOverlay", Boolean.toString(showOverlay));
        props.setProperty("volume", Integer.toString(volume));
        props.setProperty("showLyrics", Boolean.toString(showLyrics));
        props.setProperty("panelColor", Integer.toString(panelColorIndex));
        props.setProperty("glassOpacity", Integer.toString(glassOpacity));
        props.setProperty("capsuleScale", Integer.toString(capsuleScale));
        try (OutputStream out = Files.newOutputStream(file())) {
            props.store(out, "NewPipe Music Player settings");
        } catch (IOException ignored) {
        }
    }
}
