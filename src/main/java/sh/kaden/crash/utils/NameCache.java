package sh.kaden.crash.utils;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Caches player names so menu/wall rendering never needs a per-tick
 * Bukkit player lookup or world scan.
 */
public final class NameCache implements Listener {

    private final Map<UUID, String> names = new ConcurrentHashMap<>();

    public String get(final UUID uuid) {
        String cached = names.get(uuid);
        if (cached != null) {
            return cached;
        }
        OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
        String name = offline.getName();
        if (name == null) {
            name = uuid.toString().substring(0, 8);
        }
        names.putIfAbsent(uuid, name);
        return name;
    }

    public void put(final UUID uuid, final String name) {
        if (name != null) {
            names.put(uuid, name);
        }
    }

    @EventHandler
    public void onJoin(final PlayerJoinEvent event) {
        put(event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }

    @EventHandler
    public void onQuit(final PlayerQuitEvent event) {
        // Keep the name: bettors may be offline when payouts history renders.
        put(event.getPlayer().getUniqueId(), event.getPlayer().getName());
    }
}
