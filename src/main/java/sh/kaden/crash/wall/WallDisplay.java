package sh.kaden.crash.wall;

import org.bukkit.entity.Player;

/**
 * Abstraction over the optional in-world wall. The no-op implementation is
 * used when ImageFrame is absent or the wall is not configured, so the
 * game layer never branches on rendering concerns in the tick loop.
 */
public interface WallDisplay {

    WallDisplay NO_OP = new WallDisplay() {
        @Override public void publish(final WallSnapshot snapshot) { }
        @Override public void shutdown() { }
        @Override public boolean isActive() { return false; }
        @Override public String status() { return "unavailable"; }
        @Override public boolean setup(final Player player) { return false; }
        @Override public boolean clear() { return false; }
    };

    /** Latest-frame-wins handoff. Implementations must not queue snapshots. */
    void publish(WallSnapshot snapshot);

    void shutdown();

    boolean isActive();

    String status();

    /** Admin setup flow; returns true if setup was initiated/handled. */
    boolean setup(Player player);

    boolean clear();

    /**
     * Per-player wall crosshair override: {@code true}/{@code false} forces
     * the crosshair on/off for that player, {@code null} clears the override
     * back to the stream default. Returns the effective state after applying.
     */
    default boolean setCrosshair(Player player, Boolean enabled) {
        return false;
    }

    /** Effective per-player crosshair state (stream default when no override). */
    default boolean isCrosshair(Player player) {
        return false;
    }

    /** One-line interactive-UI counters for status output, or empty when unavailable/disabled. */
    default String uiStatus() {
        return "";
    }
}
