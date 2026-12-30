package sh.kaden.crash.fair;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

/**
 * Persists each player's personal client seed. Written only when a player
 * changes their seed (a command), never on the tick/bet hot path.
 */
public final class ClientSeedStore {

    private final Path file;
    private final Map<UUID, String> seeds = new HashMap<>();

    public ClientSeedStore(final Path file) {
        this.file = file;
        load();
    }

    public synchronized String get(final UUID player) {
        return seeds.get(player);
    }

    public synchronized void set(final UUID player, final String seed) {
        seeds.put(player, seed);
        saveQuietly();
    }

    public synchronized void clear(final UUID player) {
        seeds.remove(player);
        saveQuietly();
    }

    public synchronized boolean has(final UUID player) {
        return seeds.containsKey(player);
    }

    private void load() {
        if (!Files.exists(file)) {
            return;
        }
        Properties p = new Properties();
        try (var in = Files.newInputStream(file)) {
            p.load(in);
            for (String key : p.stringPropertyNames()) {
                try {
                    String value = p.getProperty(key);
                    if (FairCrash.isValidClientSeed(value)) {
                        seeds.put(UUID.fromString(key), value);
                    }
                } catch (IllegalArgumentException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }

    private void saveQuietly() {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Properties p = new Properties();
            for (Map.Entry<UUID, String> e : seeds.entrySet()) {
                p.setProperty(e.getKey().toString(), e.getValue());
            }
            try (var out = Files.newOutputStream(file)) {
                p.store(out, "crash client seeds");
            }
        } catch (IOException ignored) {
        }
    }
}
