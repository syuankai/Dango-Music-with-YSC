package dev.newpipemusic;

import com.mojang.logging.LogUtils;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;

/**
 * NewPipe Music Player - client-side only music player for Forge 1.20.1.
 * All real work lives in client/extractor/player packages; this entry point
 * intentionally does nothing on a dedicated server (mods.toml also declares
 * clientSideOnly=true).
 */
@Mod(NewPipeMusicMod.MOD_ID)
public class NewPipeMusicMod {
    public static final String MOD_ID = "newpipemusic";
    public static final Logger LOGGER = LogUtils.getLogger();

    public NewPipeMusicMod() {
        LOGGER.info("NewPipe Music Player loaded. Press M in game or use /music open.");
    }
}
