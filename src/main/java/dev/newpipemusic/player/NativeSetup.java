package dev.newpipemusic.player;

import dev.newpipemusic.NewPipeMusicMod;
import net.minecraftforge.fml.loading.FMLPaths;

import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Locale;

/**
 * Lavaplayer's native loader reads /natives/... resources from its own
 * module, which fails when the natives jar is nested via JarInJar
 * (cross-module resource encapsulation). So we bundle the natives in our
 * own jar, extract them ourselves, and point lava.native.*.path at them.
 */
final class NativeSetup {
    private static boolean done;

    private NativeSetup() {
    }

    static synchronized void ensure() {
        if (done) return;
        done = true;
        try {
            String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
            String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
            boolean arm = arch.contains("aarch64") || arch.contains("arm64");
            String system;
            String connectorFile;
            if (os.contains("win")) {
                system = arch.contains("64") ? "win-x86-64" : "win-x86";
                connectorFile = "connector.dll";
            } else if (os.contains("mac") || os.contains("darwin")) {
                system = "darwin";
                connectorFile = "libconnector.dylib";
            } else {
                system = arm ? "linux-aarch64" : "linux-x86-64";
                connectorFile = "libconnector.so";
            }
            Path dir = FMLPaths.CONFIGDIR.get().resolve("newpipemusic-natives").resolve(system);
            Files.createDirectories(dir);
            if (system.startsWith("win")) {
                Path mpg = extract(system, "libmpg123-0.dll", dir);
                if (mpg != null) {
                    System.setProperty("lava.native.libmpg123-0.path", mpg.toString());
                }
            }
            Path connector = extract(system, connectorFile, dir);
            if (connector != null) {
                System.setProperty("lava.native.connector.path", connector.toString());
                NewPipeMusicMod.LOGGER.info("Native connector extracted to {}", connector);
            } else {
                NewPipeMusicMod.LOGGER.warn("Native connector resource not found for {}", system);
            }
        } catch (Exception e) {
            NewPipeMusicMod.LOGGER.error("Failed to set up native libraries", e);
        }
    }

    private static Path extract(String system, String file, Path dir) throws Exception {
        String resource = "/natives/" + system + "/" + file;
        try (InputStream in = NativeSetup.class.getResourceAsStream(resource)) {
            if (in == null) return null;
            Path out = dir.resolve(file);
            Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            return out;
        }
    }
}
