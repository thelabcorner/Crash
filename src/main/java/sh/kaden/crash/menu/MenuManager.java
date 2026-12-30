package sh.kaden.crash.menu;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextReplacementConfig;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.config.Config;
import sh.kaden.crash.config.Lang;
import sh.kaden.crash.config.MenuConfig;
import sh.kaden.crash.config.MenuIconData;
import sh.kaden.crash.config.RunningMenuIconData;
import sh.kaden.crash.fair.ClientSeedStore;
import sh.kaden.crash.game.crash.CrashManager;
import sh.kaden.crash.utils.ItemBuilder;
import sh.kaden.crash.utils.NameCache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Lightweight diffed menus (no InventoryFramework).
 *
 * <p>Performance contract: one inventory per viewer is created on open and
 * then mutated in place. The centre icon is rebuilt only when its display
 * signature changes (state, countdown second, multiplier cents, revealed
 * crash, round nonce, or the O(1) bets-version counter). Other-bets lore
 * is additionally throttled to at most one rebuild per second per viewer.
 * Click/drag handling is O(1) via the holder type check.</p>
 */
public class MenuManager implements Listener {

    private static final int CENTRE_SLOT = 22;
    private static final long LORE_THROTTLE_MS = 1000;

    private final JavaPlugin plugin;
    private final CrashManager crashManager;
    private final Config config;
    private final Lang lang;
    private final MenuConfig menuConfig;
    private final ClientSeedStore clientSeedStore;
    private final NameCache nameCache;
    private final Map<UUID, Session> sessions = new HashMap<>();

    private static final class Session {
        Inventory inventory;
        long mainSignature = Long.MIN_VALUE;
        long betsVersion = -1;
        long lastLoreBuildMs;
    }

    public MenuManager(
            final JavaPlugin plugin,
            final CrashManager crashManager,
            final Config config,
            final Lang lang,
            final MenuConfig menuConfig,
            final ClientSeedStore clientSeedStore,
            final NameCache nameCache
    ) {
        this.plugin = plugin;
        this.crashManager = crashManager;
        this.config = config;
        this.lang = lang;
        this.menuConfig = menuConfig;
        this.clientSeedStore = clientSeedStore;
        this.nameCache = nameCache;
    }

    public void showGameMenu(final Player player) {
        Session session = sessions.get(player.getUniqueId());
        if (session != null) {
            updateSession(player, session, true);
            return;
        }
        CrashMenuHolder holder = new CrashMenuHolder();
        Inventory inventory = Bukkit.createInventory(holder, 54, lang.c("crash-inventory-title"));
        holder.bind(inventory);
        ItemStack filler = new ItemBuilder(Material.GRAY_STAINED_GLASS_PANE).build();
        for (int slot = 0; slot < 54; slot++) {
            inventory.setItem(slot, filler);
        }
        session = new Session();
        session.inventory = inventory;
        sessions.put(player.getUniqueId(), session);
        updateSession(player, session, true);
        player.openInventory(inventory);
    }

    /** Cheap per-tick refresh: diffs signatures, rebuilds nothing when unchanged. */
    public void updateMenus() {
        if (sessions.isEmpty()) {
            return;
        }
        // Snapshot of UUIDs (sessions are few); no world/player scans.
        for (UUID uuid : new ArrayList<>(sessions.keySet())) {
            Session session = sessions.get(uuid);
            if (session == null) {
                continue;
            }
            Player player = Bukkit.getPlayer(uuid);
            if (player == null) {
                sessions.remove(uuid);
                continue;
            }
            updateSession(player, session, false);
        }
    }

    private void updateSession(final Player player, final Session session, final boolean force) {
        long mainSig = mainSignature(player);
        long betsVer = crashManager.getBetManager().betsVersion();
        long now = System.currentTimeMillis();
        boolean betsChanged = betsVer != session.betsVersion;
        boolean loreDue = now - session.lastLoreBuildMs >= LORE_THROTTLE_MS;
        if (!force && mainSig == session.mainSignature && !(betsChanged && loreDue)) {
            return;
        }
        // Rebuild icon when the main display changed, or when lore is due
        // (bets changed and throttle elapsed). On a forced call always build.
        if (force || mainSig != session.mainSignature || (betsChanged && loreDue)) {
            session.inventory.setItem(CENTRE_SLOT, buildCentreItem(player));
            session.mainSignature = mainSig;
            if (betsChanged && loreDue || force) {
                session.betsVersion = betsVer;
                session.lastLoreBuildMs = now;
            }
        }
    }

    private long mainSignature(final Player player) {
        long sig = crashManager.getGameState().ordinal() * 1_000_000_007L;
        sig ^= crashManager.getFairService().currentNonce() * 31L;
        switch (crashManager.getGameState()) {
            case PRE_GAME -> sig ^= crashManager.getPreGameCountdown();
            case RUNNING -> {
                sig ^= crashManager.getCurrentMultiplierCents();
                if (crashManager.getBetManager().didBet(player)) {
                    sig ^= 0x5eedL;
                }
            }
            case POST_GAME -> sig ^= crashManager.getLastCrashCents();
            case PAUSED -> sig ^= crashManager.getPausedFrom() == null ? 0 : crashManager.getPausedFrom().ordinal();
            default -> { }
        }
        return sig;
    }

    private ItemStack buildCentreItem(final Player player) {
        return switch (crashManager.getGameState()) {
            case PRE_GAME -> preGameItem(player);
            case RUNNING -> runningItem(player);
            case POST_GAME -> postGameItem();
            case PAUSED -> pausedItem();
            default -> notRunningItem();
        };
    }

    private ItemStack preGameItem(final Player player) {
        MenuIconData icon = menuConfig.getPreGameIconData(crashManager.getPreGameCountdown());
        List<Component> lore = new ArrayList<>(icon.getLore());
        String commitment = crashManager.getFairService().currentCommitment();
        long nonce = crashManager.getFairService().currentNonce();
        lore.add(Component.text("Round #" + nonce + " · fairness hash", NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        lore.add(Component.text(shortHash(commitment), NamedTextColor.AQUA)
                .decoration(TextDecoration.ITALIC, false));
        if (!crashManager.getBetManager().isEconomyAvailable()) {
            lore.add(Component.text("Economy unavailable — betting disabled", NamedTextColor.RED)
                    .decoration(TextDecoration.ITALIC, false));
        }
        String yourSeed = clientSeedStore.get(player.getUniqueId());
        lore.add(yourSeed != null
                ? Component.text("Your client seed: " + yourSeed, NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false)
                : Component.text("Set a client seed: /crash clientseed <seed>", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false));
        addOtherBets(lore, menuConfig.isPreGameOtherBetsList(), menuConfig.getPreGameOtherBetsAmount());
        Component name = icon.getName() == null ? Component.text("Crash") : icon.getName();
        return MenuIconData.constructItemStack(icon.getMaterial(), name, lore);
    }

    private ItemStack runningItem(final Player player) {
        RunningMenuIconData icon = menuConfig.getRunningIconData(crashManager.getCurrentMultiplier());
        Component name = icon.getName() == null ? Component.text("Crash") : icon.getName();
        String mult = String.format(java.util.Locale.ROOT, "%.2f", crashManager.getCurrentMultiplier());
        name = name.replaceText(TextReplacementConfig.builder().matchLiteral("{multiplier}").replacement(mult).build());
        boolean didBet = crashManager.getBetManager().didBet(player);
        List<Component> lore = new ArrayList<>();
        if (didBet) {
            String cashout = Lang.formatCurrency(crashManager.getBetManager().getCashout(player));
            for (Component line : icon.getDidBetLore()) {
                lore.add(line.replaceText(TextReplacementConfig.builder().matchLiteral("{multiplied-bet}").replacement(cashout).build()));
            }
            lore.add(Component.text("or use /crash cashout", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false));
        } else {
            lore.addAll(icon.getLore());
        }
        lore.add(Component.text("Round #" + crashManager.getFairService().currentNonce()
                + " · /crash verify after the crash", NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false));
        addOtherBets(lore, menuConfig.isRunningOtherBetsList(), menuConfig.getRunningOtherBetsAmount());
        return MenuIconData.constructItemStack(icon.getMaterial(), name, lore);
    }

    private ItemStack postGameItem() {
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("Round #" + crashManager.getFairService().getLastRevealedNonce()
                + " · /crash verify " + crashManager.getFairService().getLastRevealedNonce(), NamedTextColor.GRAY)
                .decoration(TextDecoration.ITALIC, false));
        String next = crashManager.getFairService().currentCommitment();
        if (next != null) {
            lore.add(Component.text("Next round hash: " + shortHash(next), NamedTextColor.DARK_GRAY).decoration(TextDecoration.ITALIC, false));
        }
        return new ItemBuilder(Material.RED_STAINED_GLASS_PANE)
                .name(Component.text("CRASHED @ " + Lang.formatMultiplier(crashManager.getLastCrashCents()))
                        .decorate(TextDecoration.BOLD).color(NamedTextColor.RED).decoration(TextDecoration.ITALIC, false))
                .loreComponent(lore)
                .build();
    }

    private ItemStack pausedItem() {
        return new ItemBuilder(Material.CLOCK)
                .name(Component.text("Paused", NamedTextColor.YELLOW).decoration(TextDecoration.ITALIC, false))
                .loreAdd(Component.text("The game is paused by an admin.", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false))
                .build();
    }

    private ItemStack notRunningItem() {
        List<Component> lore = new ArrayList<>();
        lore.add(Component.text("An admin can start it with /crash admin start", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false));
        return new ItemBuilder(Material.BARRIER)
                .name(Component.text("Crash is not running", NamedTextColor.RED).decoration(TextDecoration.ITALIC, false))
                .loreComponent(lore)
                .build();
    }

    private void addOtherBets(final List<Component> lore, final boolean enabled, final int amount) {
        if (!enabled) {
            return;
        }
        Map<UUID, Double> bets = crashManager.getBetManager().getBets();
        if (bets.isEmpty()) {
            return;
        }
        lore.add(menuConfig.getOtherBetsListHeader());
        List<Map.Entry<UUID, Double>> sorted = new ArrayList<>(bets.entrySet());
        sorted.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        int shown = 0;
        for (Map.Entry<UUID, Double> e : sorted) {
            if (shown++ >= amount) break;
            Component line = menuConfig.getOtherBetsListFormat()
                    .replaceText(TextReplacementConfig.builder().matchLiteral("{player}").replacement(nameCache.get(e.getKey())).build())
                    .replaceText(TextReplacementConfig.builder().matchLiteral("{bet}").replacement(Lang.formatCurrency(e.getValue())).build());
            lore.add(line);
        }
    }

    private static String shortHash(final String hash) {
        if (hash == null) return "";
        return hash.length() <= 18 ? hash : hash.substring(0, 18) + "...";
    }

    // ---------------------------------------------------------------- events

    @EventHandler
    public void onClick(final InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof CrashMenuHolder)) {
            return;
        }
        event.setCancelled(true);
        if (crashManager.getGameState() == CrashManager.GameState.RUNNING
                && event.getRawSlot() == CENTRE_SLOT
                && event.getWhoClicked() instanceof Player player) {
            crashManager.getBetManager().cashout(player);
            // Force a signature refresh so the cashed lore updates immediately.
            Session session = sessions.get(player.getUniqueId());
            if (session != null) {
                updateSession(player, session, true);
            }
        }
    }

    @EventHandler
    public void onDrag(final InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof CrashMenuHolder) {
            event.setCancelled(true);
        }
    }

    @EventHandler
    public void onClose(final InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof CrashMenuHolder) {
            sessions.remove(event.getPlayer().getUniqueId());
        }
    }

    public void inventoryClosed(final Inventory inventory) {
        sessions.values().removeIf(s -> s.inventory == inventory);
    }

    public int openSessionCount() {
        return sessions.size();
    }
}
