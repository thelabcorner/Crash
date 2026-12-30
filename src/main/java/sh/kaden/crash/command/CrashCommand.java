package sh.kaden.crash.command;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import sh.kaden.crash.config.Config;
import sh.kaden.crash.config.Lang;
import sh.kaden.crash.exception.EconomyUnavailableException;
import sh.kaden.crash.exception.NotEnoughBalanceException;
import sh.kaden.crash.fair.FairCrash;
import sh.kaden.crash.fair.RoundRecord;
import sh.kaden.crash.game.crash.CrashManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code /crash} entry point (Paper BasicCommand, registered via the
 * lifecycle COMMANDS event — no plugin.yml command section required).
 *
 * <p>Subcommands: open menu · {@code <bet>} · cashout · history · verify ·
 * clientseed · fair · admin start|stop|pause|resume · wall status|setup|clear.</p>
 */
public class CrashCommand implements BasicCommand {

    private final CrashManager crashManager;
    private final Lang lang;
    private final Config config;

    public CrashCommand(final CrashManager crashManager, final Lang lang, final Config config) {
        this.crashManager = crashManager;
        this.lang = lang;
        this.config = config;
    }

    @Override
    public void execute(final CommandSourceStack stack, final String[] args) {
        CommandSender sender = stack.getSender();
        if (args.length == 0) {
            if (sender instanceof Player player) {
                crashManager.getMenuManager().showGameMenu(player);
            } else {
                sender.sendMessage(statusLine());
            }
            return;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "cashout" -> handleCashout(sender);
            case "history" -> handleHistory(sender, args);
            case "verify" -> handleVerify(sender, args);
            case "clientseed" -> handleClientSeed(sender, args);
            case "fair" -> sender.sendMessage(statusLine());
            case "admin" -> handleAdmin(sender, args);
            case "wall" -> handleWall(sender, args);
            default -> handleBet(sender, args[0]);
        }
    }

    private Component statusLine() {
        var fair = crashManager.getFairService();
        String commitment = fair.currentCommitment();
        return lang.c("fair-status", Map.of(
                "{nonce}", Long.toString(fair.currentNonce()),
                "{commitment}", commitment == null ? "-" : commitment.substring(0, Math.min(18, commitment.length())) + "...",
                "{edge}", String.format(Locale.ROOT, "%.2f%%", config.getHouseEdge() * 100),
                "{rtp}", String.format(Locale.ROOT, "%.2f%%", (1 - config.getHouseEdge()) * 100)));
    }

    private void handleBet(final CommandSender sender, final String arg) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(lang.c("players-only"));
            return;
        }
        double bet;
        try {
            bet = Double.parseDouble(arg);
        } catch (NumberFormatException ex) {
            player.sendMessage(lang.c("not-a-number"));
            return;
        }
        if (bet <= 0 || Double.isNaN(bet) || Double.isInfinite(bet)) {
            player.sendMessage(lang.c("invalid-bet"));
            return;
        }
        if (config.getMaxBet() > 0 && bet > config.getMaxBet()) {
            player.sendMessage(lang.c("over-max-bet", Map.of("{max}", Lang.formatCurrency(config.getMaxBet()))));
            return;
        }
        if (crashManager.getBetManager().didBetEither(player)) {
            player.sendMessage(lang.c("already-bet"));
            return;
        }
        try {
            crashManager.getBetManager().placeBet(player, bet);
        } catch (EconomyUnavailableException ex) {
            player.sendMessage(lang.c("economy-unavailable", Map.of("{reason}", ex.getReason())));
        } catch (NotEnoughBalanceException ex) {
            player.sendMessage(lang.c("not-enough-balance"));
        }
    }

    private void handleCashout(final CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(lang.c("players-only"));
            return;
        }
        if (!crashManager.getBetManager().isEconomyAvailable()) {
            player.sendMessage(lang.c("economy-unavailable",
                    Map.of("{reason}", crashManager.getBetManager().economyUnavailableReason())));
            return;
        }
        if (crashManager.getGameState() != CrashManager.GameState.RUNNING) {
            player.sendMessage(lang.c("no-active-bet"));
            return;
        }
        long paid = crashManager.getBetManager().cashout(player);
        if (paid == 0) {
            player.sendMessage(lang.c("no-active-bet"));
        }
    }

    private void handleHistory(final CommandSender sender, final String[] args) {
        int limit = 10;
        if (args.length > 1) {
            try {
                limit = Math.max(1, Math.min(50, Integer.parseInt(args[1])));
            } catch (NumberFormatException ignored) {
            }
        }
        var records = crashManager.getFairService().recentRecords(limit);
        if (records.isEmpty()) {
            sender.sendMessage(lang.c("history-empty"));
            return;
        }
        sender.sendMessage(lang.c("history-header"));
        for (RoundRecord r : records) {
            NamedTextColor colour = r.crashCents() < 200 ? NamedTextColor.BLUE
                    : r.crashCents() < 1000 ? NamedTextColor.LIGHT_PURPLE : NamedTextColor.RED;
            sender.sendMessage(Component.text("  #" + r.nonce() + "  " + Lang.formatMultiplier(r.crashCents()), colour)
                    .append(Component.text("  " + r.status() + "  pool " + Lang.formatCurrency(r.poolCents() / 100.0), NamedTextColor.GRAY)));
        }
    }

    private void handleVerify(final CommandSender sender, final String[] args) {
        RoundRecord record;
        if (args.length > 1) {
            long nonce;
            try {
                nonce = Long.parseLong(args[1]);
            } catch (NumberFormatException ex) {
                sender.sendMessage(lang.c("not-a-number"));
                return;
            }
            record = crashManager.getFairService().findRecord(nonce);
            if (record == null) {
                sender.sendMessage(lang.c("verify-not-found", Map.of("{nonce}", Long.toString(nonce))));
                return;
            }
        } else {
            record = crashManager.getFairService().lastRecord();
            if (record == null) {
                sender.sendMessage(lang.c("history-empty"));
                return;
            }
        }
        sender.sendMessage(lang.c("verify-header", Map.of("{nonce}", Long.toString(record.nonce()))));
        sender.sendMessage(lang.c("verify-commitment", Map.of("{commitment}", record.commitment())));
        sender.sendMessage(lang.c("verify-server-seed", Map.of("{seed}", record.serverSeed())));
        String clientDisplay = record.contributors().isEmpty()
                ? record.clientSeed()
                : record.clientSeed() + " (combined from " + String.join(", ", record.contributors()) + ")";
        sender.sendMessage(lang.c("verify-client-seed", Map.of("{seed}", clientDisplay)));
        sender.sendMessage(lang.c("verify-crash", Map.of("{crash}", String.format(Locale.ROOT, "%.2f", record.crashMultiplier()))));
        sender.sendMessage(lang.c(record.verify() ? "verify-result-ok" : "verify-result-bad"));
    }

    private void handleClientSeed(final CommandSender sender, final String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(lang.c("players-only"));
            return;
        }
        var store = crashManager.getClientSeedStore();
        if (args.length == 1) {
            String current = store.get(player.getUniqueId());
            sender.sendMessage(lang.c("clientseed-show", Map.of("{seed}", current == null ? "(none - default will be used)" : current)));
            return;
        }
        String value = args[1];
        if (value.equalsIgnoreCase("clear")) {
            store.clear(player.getUniqueId());
            sender.sendMessage(lang.c("clientseed-cleared"));
            return;
        }
        if (!FairCrash.isValidClientSeed(value)) {
            sender.sendMessage(lang.c("clientseed-invalid"));
            return;
        }
        store.set(player.getUniqueId(), value);
        sender.sendMessage(lang.c("clientseed-set", Map.of("{seed}", value)));
    }

    private void handleAdmin(final CommandSender sender, final String[] args) {
        if (!sender.hasPermission("crash.admin")) {
            sender.sendMessage(lang.c("admin-no-permission"));
            return;
        }
        if (args.length < 2) {
            sender.sendMessage(lang.c("usage"));
            return;
        }
        switch (args[1].toLowerCase(Locale.ROOT)) {
            case "start" -> {
                if (crashManager.getGameState() != CrashManager.GameState.NOT_RUNNING) {
                    sender.sendMessage(lang.c("admin-already-running"));
                } else {
                    crashManager.startGame();
                    sender.sendMessage(lang.c("admin-start"));
                }
            }
            case "stop" -> {
                if (crashManager.getGameState() == CrashManager.GameState.NOT_RUNNING) {
                    sender.sendMessage(lang.c("admin-not-running"));
                } else {
                    crashManager.stopGame();
                    sender.sendMessage(lang.c("admin-stop"));
                }
            }
            case "pause" -> {
                if (crashManager.pauseGame()) {
                    sender.sendMessage(lang.c("admin-pause"));
                } else {
                    sender.sendMessage(lang.c("admin-pause-unsupported"));
                }
            }
            case "resume" -> {
                if (crashManager.resumeGame()) {
                    sender.sendMessage(lang.c("admin-resume"));
                } else {
                    sender.sendMessage(lang.c("admin-not-running"));
                }
            }
            default -> sender.sendMessage(lang.c("usage"));
        }
    }

    private void handleWall(final CommandSender sender, final String[] args) {
        String action = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "status";
        switch (action) {
            case "setup" -> {
                if (!sender.hasPermission("crash.wall") && !sender.hasPermission("crash.admin")) {
                    sender.sendMessage(lang.c("admin-no-permission"));
                    return;
                }
                Player player = sender instanceof Player p ? p : null;
                if (crashManager.getWallDisplay().setup(player)) {
                    if (player != null) {
                        sender.sendMessage(lang.c("wall-setup-done", Map.of(
                                "{width}", Integer.toString(config.getWallWidth()),
                                "{height}", Integer.toString(config.getWallHeight()))));
                    } else {
                        sender.sendMessage(lang.c("wall-setup-console"));
                    }
                } else {
                    sender.sendMessage(lang.c("wall-setup-need-imageframe"));
                }
            }
            case "clear" -> {
                if (!sender.hasPermission("crash.wall") && !sender.hasPermission("crash.admin")) {
                    sender.sendMessage(lang.c("admin-no-permission"));
                    return;
                }
                crashManager.getWallDisplay().clear();
                sender.sendMessage(lang.c("wall-clear-done"));
            }
            case "crosshair" -> handleWallCrosshair(sender, args);
            default -> {
                if (crashManager.getWallDisplay().isActive()) {
                    sender.sendMessage(lang.c("wall-status-on", Map.of(
                            "{width}", Integer.toString(config.getWallWidth()),
                            "{height}", Integer.toString(config.getWallHeight()),
                            "{fps}", Integer.toString(config.getWallFps()))));
                    String uiStatus = crashManager.getWallDisplay().uiStatus();
                    if (!uiStatus.isEmpty()) {
                        sender.sendMessage(Component.text(uiStatus));
                    }
                } else {
                    sender.sendMessage(lang.c("wall-status-off", Map.of("{reason}", crashManager.getWallDisplay().status())));
                }
            }
        }
    }

    private void handleWallCrosshair(final CommandSender sender, final String[] args) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(lang.c("wall-crosshair-need-player"));
            return;
        }
        if (!sender.hasPermission("crash.play")) {
            sender.sendMessage(lang.c("admin-no-permission"));
            return;
        }
        String value = args.length > 2 ? args[2].toLowerCase(Locale.ROOT) : "toggle";
        Boolean target;
        switch (value) {
            case "on" -> target = Boolean.TRUE;
            case "off" -> target = Boolean.FALSE;
            case "toggle" -> target = null;
            default -> {
                sender.sendMessage(lang.c("usage"));
                return;
            }
        }
        boolean effective = target != null
                ? crashManager.getWallDisplay().setCrosshair(player, target)
                : crashManager.getWallDisplay().setCrosshair(player,
                        !crashManager.getWallDisplay().isCrosshair(player));
        sender.sendMessage(lang.c(effective ? "wall-crosshair-on" : "wall-crosshair-off"));
    }

    @Override
    public Collection<String> suggest(final CommandSourceStack stack, final String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length <= 1) {
            String prefix = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
            List<String> subs = new ArrayList<>(List.of("cashout", "history", "verify", "clientseed", "fair"));
            if (stack.getSender().hasPermission("crash.admin")) {
                subs.add("admin");
            }
            subs.add("wall");
            for (String s : subs) {
                if (s.startsWith(prefix)) out.add(s);
            }
            if (args.length == 1 && args[0].isEmpty()) {
                out.addAll(0, List.of("100", "500", "1000", "5000", "10000"));
            }
        } else if (args.length == 2) {
            String sub = args[0].toLowerCase(Locale.ROOT);
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> options = switch (sub) {
                case "admin" -> List.of("start", "stop", "pause", "resume");
                case "wall" -> List.of("status", "setup", "clear", "crosshair");
                case "clientseed" -> List.of("clear");
                case "verify" -> crashManager.getFairService().recentRecords(10).stream()
                        .map(r -> Long.toString(r.nonce())).toList();
                default -> List.of();
            };
            for (String o : options) {
                if (o.startsWith(prefix)) out.add(o);
            }
        } else if (args.length == 3) {
            if (args[0].equalsIgnoreCase("wall") && args[1].equalsIgnoreCase("crosshair")) {
                String prefix = args[2].toLowerCase(Locale.ROOT);
                for (String o : List.of("on", "off", "toggle")) {
                    if (o.startsWith(prefix)) out.add(o);
                }
            }
        }
        return out;
    }

    @Override
    public boolean canUse(final CommandSender sender) {
        return sender.hasPermission("crash.play") || sender.hasPermission("crash.admin");
    }
}
