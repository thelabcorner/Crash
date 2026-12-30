package sh.kaden.crash.economy;

import org.bukkit.plugin.java.JavaPlugin;

/**
 * Reflection-only bridge to {@link VaultEconomyGateway}, for the same
 * reason as the wall bridge: direct references from always-loaded code
 * fail JVM verification/class-loading on servers without Vault.
 */
public final class EconomyBootstrap {

    private EconomyBootstrap() {
    }

    public static EconomyGateway createGateway(final JavaPlugin plugin) {
        try {
            if (plugin.getServer().getPluginManager().getPlugin("Vault") == null) {
                return new NoEconomyGateway("Vault is not installed (install Vault plus an economy plugin to enable betting)");
            }
            Class<?> gatewayClass = Class.forName("sh.kaden.crash.economy.VaultEconomyGateway",
                    true, EconomyBootstrap.class.getClassLoader());
            Object gateway = gatewayClass.getMethod("create", JavaPlugin.class).invoke(null, plugin);
            return (EconomyGateway) gateway;
        } catch (Throwable t) {
            Throwable c = t;
            while (c.getCause() != null) c = c.getCause();
            return new NoEconomyGateway("Vault economy unavailable: " + c.getMessage());
        }
    }
}
