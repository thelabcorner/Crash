package sh.kaden.crash.economy;

import net.milkbowl.vault.economy.Economy;
import org.bukkit.OfflinePlayer;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vault-backed gateway. Only loaded (via the reflection bridge in
 * {@link EconomyBootstrap}) when the Vault plugin is present and joined
 * on the classpath.
 */
public final class VaultEconomyGateway implements EconomyGateway {

    private final Economy economy;
    private final String unavailableReason;

    private VaultEconomyGateway(final Economy economy, final String unavailableReason) {
        this.economy = economy;
        this.unavailableReason = unavailableReason;
    }

    public static EconomyGateway create(final JavaPlugin plugin) {
        try {
            RegisteredServiceProvider<Economy> rsp =
                    plugin.getServer().getServicesManager().getRegistration(Economy.class);
            if (rsp == null) {
                return new NoEconomyGateway(
                        "Vault is installed but no economy provider is registered (install an economy plugin such as EssentialsX)");
            }
            return new VaultEconomyGateway(rsp.getProvider(), null);
        } catch (Throwable t) {
            return new NoEconomyGateway("Vault economy lookup failed: " + t.getMessage());
        }
    }

    @Override public boolean isAvailable() { return economy != null; }
    @Override public String unavailableReason() { return unavailableReason; }
    @Override public double balance(final OfflinePlayer player) { return economy.getBalance(player); }
    @Override public boolean withdraw(final OfflinePlayer player, final double amount) {
        return economy.withdrawPlayer(player, amount).transactionSuccess();
    }
    @Override public boolean deposit(final OfflinePlayer player, final double amount) {
        return economy.depositPlayer(player, amount).transactionSuccess();
    }
}
