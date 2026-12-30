package sh.kaden.crash.economy;

import org.bukkit.OfflinePlayer;

/**
 * Economy abstraction with no Vault types in its signatures, so the game
 * layer loads and runs cleanly on servers without Vault (betting paths
 * then fail gracefully with an explanatory message).
 */
public interface EconomyGateway {

    boolean isAvailable();

    /** Human-readable reason when {@link #isAvailable()} is false. */
    String unavailableReason();

    double balance(OfflinePlayer player);

    boolean withdraw(OfflinePlayer player, double amount);

    boolean deposit(OfflinePlayer player, double amount);
}
