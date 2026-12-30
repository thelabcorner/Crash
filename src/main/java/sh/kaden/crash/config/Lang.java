package sh.kaden.crash.config;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.plugin.java.JavaPlugin;
import org.spongepowered.configurate.ConfigurationNode;
import org.spongepowered.configurate.ConfigurateException;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.NumberFormat;
import java.util.Map;

/**
 * MiniMessage language file access (lang.yml).
 */
public class Lang {

    private final JavaPlugin plugin;
    private ConfigurationNode root;

    public Lang(final JavaPlugin plugin) {
        this.plugin = plugin;
        if (!Files.exists(Path.of(this.plugin.getDataFolder().getAbsolutePath(), "lang.yml"))) {
            plugin.saveResource("lang.yml", false);
        }
        final YamlConfigurationLoader loader = YamlConfigurationLoader.builder()
                .path(Paths.get(plugin.getDataFolder().getAbsolutePath(), "lang.yml"))
                .build();
        try {
            root = loader.load();
        } catch (ConfigurateException e) {
            plugin.getLogger().severe("There was an error loading the lang file:");
            e.printStackTrace();
            plugin.getLogger().severe("Crash will continue loading, but you should fix lang.yml.");
        }
    }

    public Component c(final String key) {
        return c(key, Map.of());
    }

    public String s(final String key) {
        return LegacyComponentSerializer.legacySection().serialize(c(key));
    }

    public Component c(final String key, final Map<String, String> replacements) {
        String value = null;
        if (root != null) {
            value = root.node((Object[]) key.split("\\.")).getString();
        }
        if (value == null) {
            plugin.getLogger().severe("Tried to load lang key '" + key + "', but it didn't exist. Using default value.");
            value = "<red>ERR (" + key + ")</red>";
        }
        for (Map.Entry<String, String> entry : replacements.entrySet()) {
            value = value.replace(entry.getKey(), entry.getValue());
        }
        return MiniMessage.miniMessage().deserialize(value);
    }

    public static String formatCurrency(final double amount) {
        return NumberFormat.getCurrencyInstance().format(amount);
    }

    /** Formats integer cents as a multiplier like {@code 2.83x}. */
    public static String formatMultiplier(final long cents) {
        return String.format(java.util.Locale.ROOT, "%.2fx", cents / 100.0);
    }
}
