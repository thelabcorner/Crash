package sh.kaden.crash.game.crash;

import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import sh.kaden.crash.config.Lang;
import sh.kaden.crash.economy.EconomyGateway;
import sh.kaden.crash.exception.EconomyUnavailableException;
import sh.kaden.crash.exception.NotEnoughBalanceException;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Bet bookkeeping. All methods run on the main/global thread.
 *
 * <p>Performance: bets live in two insertion-ordered maps (current round /
 * next round). A monotonically increasing {@code betsVersion} lets menus
 * detect changes in O(1) instead of iterating the maps per viewer per
 * tick. No IO happens here except Vault calls from explicit player/admin
 * actions.</p>
 */
public class BetManager {

    public enum BetTarget { CURRENT, NEXT }

    private final EconomyGateway economy;
    private final CrashManager crashManager;
    private final Lang lang;

    private final Map<UUID, Double> currentBets = new LinkedHashMap<>();
    private final Map<UUID, Double> nextBets = new LinkedHashMap<>();
    private final Map<UUID, Long> cashedOutMultiplierCents = new HashMap<>();
    private final Map<UUID, Long> cashedOutPaidCents = new HashMap<>();
    private long betsVersion = 0;
    private long totalPaidCents = 0;

    public BetManager(final EconomyGateway economy, final CrashManager crashManager, final Lang lang) {
        this.crashManager = crashManager;
        this.lang = lang;
        this.economy = economy;
    }

    public EconomyGateway getEconomy() {
        return economy;
    }

    public boolean isEconomyAvailable() {
        return economy.isAvailable();
    }

    public String economyUnavailableReason() {
        return economy.unavailableReason();
    }

    public Map<UUID, Double> getBets() {
        return new HashMap<>(currentBets);
    }

    public Map<UUID, Double> getNextBets() {
        return new HashMap<>(nextBets);
    }

    /** O(1) change signature for menu diffing. */
    public long betsVersion() {
        return betsVersion;
    }

    public void placeBet(final Player player, final double bet) throws NotEnoughBalanceException {
        if (bet <= 0 || Double.isNaN(bet) || Double.isInfinite(bet)) {
            throw new IllegalArgumentException("bet must be a positive finite amount");
        }
        if (!economy.isAvailable()) {
            throw new EconomyUnavailableException(economy.unavailableReason());
        }
        UUID id = player.getUniqueId();
        if (currentBets.containsKey(id) || nextBets.containsKey(id)) {
            return; // command/menu layer already guard; never double-withdraw
        }
        double balance = economy.balance(player);
        if (balance < bet) {
            throw new NotEnoughBalanceException(player, bet, balance);
        }
        if (!economy.withdraw(player, bet)) {
            throw new NotEnoughBalanceException(player, bet, balance);
        }
        if (crashManager.betTarget() == BetTarget.CURRENT) {
            currentBets.put(id, bet);
            player.sendMessage(lang.c("bet-message", Map.of("{money}", Lang.formatCurrency(bet))));
        } else {
            nextBets.put(id, bet);
            player.sendMessage(lang.c("bet-queued-message", Map.of("{money}", Lang.formatCurrency(bet))));
        }
        betsVersion++;
    }

    public double getBet(final OfflinePlayer player) {
        return currentBets.getOrDefault(player.getUniqueId(), 0D);
    }

    public boolean didBet(final OfflinePlayer player) {
        return currentBets.containsKey(player.getUniqueId());
    }

    public boolean didBetNext(final OfflinePlayer player) {
        return nextBets.containsKey(player.getUniqueId());
    }

    public boolean didBetEither(final OfflinePlayer player) {
        return didBet(player) || didBetNext(player);
    }

    public long getBetCents(final OfflinePlayer player) {
        return Math.round(getBet(player) * 100.0);
    }

    /** Cashout value right now, in integer cents (round-half-up). */
    public long getCashoutCents(final OfflinePlayer player) {
        if (!didBet(player)) {
            return 0;
        }
        long betCents = getBetCents(player);
        long multCents = crashManager.getCurrentMultiplierCents();
        return (betCents * multCents + 50) / 100;
    }

    public double getCashout(final OfflinePlayer player) {
        return getCashoutCents(player) / 100.0;
    }

    public Set<UUID> getCashedOutPlayers() {
        return cashedOutMultiplierCents.keySet();
    }

    public int getCashedCount() {
        return cashedOutMultiplierCents.size();
    }

    public long getTotalPaidCents() {
        return totalPaidCents;
    }

    /**
     * Pool of not-yet-cashed current bets. The authoritative round pool is
     * the value captured by the fairness service at lock time; this live
     * figure (wall display) decreases on cashout.
     */
    public long currentPoolCents() {
        long sum = 0;
        for (double bet : currentBets.values()) {
            sum += Math.round(bet * 100.0);
        }
        return sum;
    }

    public int currentBettorCount() {
        return currentBets.size() + cashedOutMultiplierCents.size();
    }

    /** Moves next-round bets into the current round at the crash boundary. */
    public void newGame() {
        currentBets.clear();
        currentBets.putAll(nextBets);
        nextBets.clear();
        cashedOutMultiplierCents.clear();
        cashedOutPaidCents.clear();
        totalPaidCents = 0;
        betsVersion++;
    }

    /** Refunds every outstanding bet (current + next). Cashed-out winnings are kept. */
    public int refundAll() {
        int refunded = 0;
        refunded += refundMap(currentBets);
        refunded += refundMap(nextBets);
        currentBets.clear();
        nextBets.clear();
        cashedOutMultiplierCents.clear();
        cashedOutPaidCents.clear();
        totalPaidCents = 0;
        betsVersion++;
        return refunded;
    }

    private int refundMap(final Map<UUID, Double> bets) {
        int count = 0;
        for (Map.Entry<UUID, Double> e : bets.entrySet()) {
            OfflinePlayer player = org.bukkit.Bukkit.getOfflinePlayer(e.getKey());
            if (economy.isAvailable()) {
                economy.deposit(player, e.getValue());
            }
            if (player.isOnline()) {
                ((Player) player).sendMessage(lang.c("bet-refunded-message",
                        Map.of("{money}", Lang.formatCurrency(e.getValue()))));
            }
            count++;
        }
        return count;
    }

    /** Clears all maps without refunding (internal state transitions only). */
    public void reset() {
        currentBets.clear();
        nextBets.clear();
        cashedOutMultiplierCents.clear();
        cashedOutPaidCents.clear();
        totalPaidCents = 0;
        betsVersion++;
    }

    /**
     * Cashes a player out at the current multiplier.
     *
     * @return cents paid, or 0 if there was nothing to cash out.
     */
    public long cashout(final OfflinePlayer player) {
        UUID id = player.getUniqueId();
        if (!currentBets.containsKey(id)) {
            return 0;
        }
        if (crashManager.getGameState() != CrashManager.GameState.RUNNING) {
            return 0;
        }
        long cashCents = getCashoutCents(player);
        if (cashCents <= 0) {
            return 0;
        }
        double amount = cashCents / 100.0;
        if (!economy.isAvailable() || !economy.deposit(player, amount)) {
            return 0;
        }
        currentBets.remove(id);
        cashedOutMultiplierCents.put(id, crashManager.getCurrentMultiplierCents());
        cashedOutPaidCents.put(id, cashCents);
        totalPaidCents += cashCents;
        betsVersion++;
        if (player.isOnline()) {
            ((Player) player).sendMessage(lang.c("cashout-message",
                    Map.of("{money}", Lang.formatCurrency(amount))));
        }
        return cashCents;
    }
}
