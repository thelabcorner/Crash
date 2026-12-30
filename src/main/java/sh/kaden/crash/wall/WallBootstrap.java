package sh.kaden.crash.wall;

import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.config.Config;
import sh.kaden.crash.game.crash.CrashManager;

import java.lang.reflect.InvocationTargetException;

/**
 * Entry points called from {@code CrashPlugin}.
 *
 * <p><b>Reflection-only bridge:</b> this class must never contain direct
 * references to ImageFrame-touching classes. JVM verification eagerly
 * loads classes referenced from method bodies, so even a branch-guarded
 * {@code new LiveWallImageMapLoader()} fails with
 * {@code NoClassDefFoundError} at plugin-init time on servers without
 * ImageFrame (proven by the 26.3 smoke server). All ImageFrame access is
 * therefore via reflective calls into {@link WallRegistrar} /
 * {@link WallRuntime}, which are loaded only after ImageFrame's presence
 * (and {@code join-classpath} visibility) has been confirmed.</p>
 */
public final class WallBootstrap {

    private WallBootstrap() {
    }

    /** onLoad hook: registration here can precede ImageFrame's map loading. */
    public static void registerImageFrameLoaderIfPresent(final JavaPlugin plugin) {
        try {
            if (plugin.getServer().getPluginManager().getPlugin("ImageFrame") == null) {
                return;
            }
            invokeBridge("sh.kaden.crash.wall.WallRegistrar", "ensureRegistered",
                    new Class<?>[]{JavaPlugin.class}, new Object[]{plugin});
        } catch (Throwable t) {
            plugin.getLogger().warning("Crash live-wall loader registration skipped: " + rootMessage(t));
        }
    }

    public static void initWallIfPresent(final JavaPlugin plugin, final CrashManager manager, final Config config) {
        try {
            if (!config.isWallEnabled()) {
                manager.setWallDisplay(new UnavailableWallDisplay("disabled in config.yml (wall.enabled=false)"));
                return;
            }
            Plugin imageFrame = plugin.getServer().getPluginManager().getPlugin("ImageFrame");
            if (imageFrame == null || !imageFrame.isEnabled()) {
                manager.setWallDisplay(new UnavailableWallDisplay("ImageFrame not installed or not enabled"));
                return;
            }
            Object registered = invokeBridge("sh.kaden.crash.wall.WallRegistrar", "ensureRegistered",
                    new Class<?>[]{JavaPlugin.class}, new Object[]{plugin});
            if (!Boolean.TRUE.equals(registered)) {
                manager.setWallDisplay(new UnavailableWallDisplay("ImageFrame live-wall loader registration failed (see console)"));
                return;
            }
            Object display = invokeBridge("sh.kaden.crash.wall.WallRuntime", "createDisplay",
                    new Class<?>[]{JavaPlugin.class, Config.class}, new Object[]{plugin, config});
            manager.setWallDisplay((WallDisplay) display);
        } catch (Throwable t) {
            plugin.getLogger().warning("Failed to start ImageFrame wall: " + rootMessage(t));
            manager.setWallDisplay(new UnavailableWallDisplay("ImageFrame wall failed to start: " + rootMessage(t)));
        }
    }

    private static Object invokeBridge(final String className, final String method,
                                       final Class<?>[] paramTypes, final Object[] args) throws Exception {
        Class<?> bridge = Class.forName(className, true, WallBootstrap.class.getClassLoader());
        try {
            return bridge.getMethod(method, paramTypes).invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof Exception ex) throw ex;
            if (cause instanceof Error err) throw err;
            throw e;
        }
    }

    private static String rootMessage(final Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) c = c.getCause();
        return String.valueOf(c.getMessage());
    }
}
