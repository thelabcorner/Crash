package sh.kaden.crash.wall;

import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.config.Config;

/**
 * Isolated ImageFrame-touching construction, loaded only when ImageFrame
 * is present and joined on the classpath.
 */
public final class WallRuntime {

    private WallRuntime() {
    }

    public static WallDisplay createDisplay(final JavaPlugin plugin, final Config config) {
        return new ImageFrameWallDisplay(plugin, config);
    }
}
