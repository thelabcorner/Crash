package sh.kaden.crash.economy;

import org.bukkit.OfflinePlayer;

/** Null-object gateway used when Vault/a provider is absent. */
public final class NoEconomyGateway implements EconomyGateway {

    private final String reason;

    public NoEconomyGateway(final String reason) {
        this.reason = reason;
    }

    @Override public boolean isAvailable() { return false; }
    @Override public String unavailableReason() { return reason; }
    @Override public double balance(final OfflinePlayer player) { return 0; }
    @Override public boolean withdraw(final OfflinePlayer player, final double amount) { return false; }
    @Override public boolean deposit(final OfflinePlayer player, final double amount) { return false; }
}
