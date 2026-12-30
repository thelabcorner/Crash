package sh.kaden.crash.wall;

import com.loohp.imageframe.objectholders.ImageMapLoaders;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Isolated ImageFrame-touching registration. This class is only loaded
 * after the caller has confirmed ImageFrame is present (and joined via
 * paper-plugin.yml {@code join-classpath}), so servers without ImageFrame
 * never link these types.
 */
public final class WallRegistrar {

    private static volatile LiveWallImageMapLoader loader;

    private WallRegistrar() {
    }

    public static boolean ensureRegistered(final JavaPlugin plugin) {
        if (loader != null) {
            return true;
        }
        try {
            loader = ImageMapLoaders.registerLoader(new LiveWallImageMapLoader());
            plugin.getLogger().info("Registered Crash live-wall ImageMapLoader with ImageFrame (crash:live_wall).");
            return true;
        } catch (Throwable t) {
            plugin.getLogger().warning("ImageFrame live-wall loader registration failed: " + t);
            return false;
        }
    }

    public static LiveWallImageMapLoader getLoader() {
        return loader;
    }
}
