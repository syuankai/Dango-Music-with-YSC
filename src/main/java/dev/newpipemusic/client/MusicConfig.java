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
        } catch (IOException ignored) {
            // first run: defaults
        }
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

    private static void save() {
        Properties props = new Properties();
        props.setProperty("showOverlay", Boolean.toString(showOverlay));
        props.setProperty("volume", Integer.toString(volume));
        try (OutputStream out = Files.newOutputStream(file())) {
            props.store(out, "NewPipe Music Player settings");
        } catch (IOException ignored) {
        }
    }
}
