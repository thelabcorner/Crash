package sh.kaden.crash.wall;

import org.bukkit.entity.Player;

/** Wall display used whenever the ImageFrame wall cannot run. Gameplay/GUI are unaffected. */
public final class UnavailableWallDisplay implements WallDisplay {

    private final String reason;

    public UnavailableWallDisplay(final String reason) {
        this.reason = reason;
    }

    @Override public void publish(final WallSnapshot snapshot) { }
    @Override public void shutdown() { }
    @Override public boolean isActive() { return false; }
    @Override public String status() { return reason; }
    @Override public boolean setup(final Player player) { return false; }
    @Override public boolean clear() { return false; }
}
