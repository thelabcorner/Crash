package sh.kaden.crash.wall;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.config.Config;
import sh.kaden.crash.game.crash.CrashManager;

import java.lang.reflect.InvocationTargetException;

/**
 * Crash-side bridge to the imageframe-svg-stream library plugin.
 *
 * <p>This class contains no library/ImageFrame type references: the
 * adapter ({@link LibraryWallDisplay}) is instantiated reflectively only
 * after confirming the library plugin is present and enabled. When it is
 * absent (with or without ImageFrame), the wall degrades to
 * {@link UnavailableWallDisplay} and gameplay is unaffected. (Direct
 * references would fail JVM verification on servers without the library —
 * the same lesson as the former WallRegistrar bridge.)</p>
 */
public final class WallBootstrap {

    private WallBootstrap() {
    }

    public static void initWallIfPresent(final JavaPlugin plugin, final CrashManager manager, final Config config) {
        try {
            if (!config.isWallEnabled()) {
                manager.setWallDisplay(new UnavailableWallDisplay("disabled in config.yml (wall.enabled=false)"));
                return;
            }
            Plugin library = plugin.getServer().getPluginManager().getPlugin("ImageFrameSvgStream");
            if (library == null || !library.isEnabled()) {
                manager.setWallDisplay(new UnavailableWallDisplay(
                        "ImageFrameSvgStream library not installed or not enabled (wall requires ImageFrame via the library)"));
                return;
            }
            Class<?> adapter = Class.forName("sh.kaden.crash.wall.LibraryWallDisplay",
                    true, plugin.getClass().getClassLoader());
            Object display = adapter.getConstructor(JavaPlugin.class, CrashManager.class, Config.class)
                    .newInstance(plugin, manager, config);
            manager.setWallDisplay((WallDisplay) display);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            plugin.getLogger().warning("Failed to start library wall display: " + cause);
            manager.setWallDisplay(new UnavailableWallDisplay("wall failed to start: " + cause.getMessage()));
        } catch (Throwable t) {
            plugin.getLogger().warning("Failed to start library wall display: " + t);
            manager.setWallDisplay(new UnavailableWallDisplay("wall failed to start: " + t.getMessage()));
        }
    }
}
