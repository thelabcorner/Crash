package sh.kaden.crash.game.crash;

import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.config.Config;
import sh.kaden.crash.config.Lang;
import sh.kaden.crash.config.MenuConfig;
import sh.kaden.crash.economy.EconomyGateway;
import sh.kaden.crash.fair.ClientSeedStore;
import sh.kaden.crash.fair.FairCrash;
import sh.kaden.crash.fair.FairRoundService;
import sh.kaden.crash.fair.RoundRecord;
import sh.kaden.crash.menu.MenuManager;
import sh.kaden.crash.utils.NameCache;
import sh.kaden.crash.wall.WallDisplay;
import sh.kaden.crash.wall.WallSnapshot;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The round state machine: PRE_GAME (Act I, betting) → RUNNING (Act II,
 * climbing) → POST_GAME (Act III, crash presentation) → next PRE_GAME.
 *
 * <p>Performance contract (hard constraint): the per-tick work is a few
 * integer operations and a ring-buffer push. Menus are diff-updated by
 * {@link MenuManager}; the wall receives an immutable snapshot on tick /
 * transition events only. No crypto, IO, rendering, or inventory rebuilds
 * happen here — crypto runs once at lock, IO once per round transition.</p>
 *
 * <p>The locked crash point is never exposed to menus or the wall before
 * the crash event: the manager only asks the fairness service
 * {@code hasCrashed(cents)}.</p>
 */
public class CrashManager {

    private static final int MAX_SAMPLES = 512;
    private static final int MAX_HISTORY = 32;

    private final JavaPlugin plugin;
    private final Config config;
    private final Lang lang;
    private final FairRoundService fairService;
    private final ClientSeedStore clientSeedStore;
    private final BetManager betManager;
    private final MenuManager menuManager;

    private volatile WallDisplay wallDisplay = WallDisplay.NO_OP;

    private GameState gameState = GameState.NOT_RUNNING;
    private GameState pausedFrom;
    private long currentMultiplierCents = 0;
    private int preGameCountdown;
    private long elapsedTicks = 0;
    private long crashAtEpochMs = 0;

    private ScheduledTask countdownTask;
    private ScheduledTask gameTask;
    private ScheduledTask postTask;

    private final long[] samples = new long[MAX_SAMPLES];
    private int sampleCount = 0;
    private int sampleHead = 0;

    private final Deque<Long> historyCents = new ArrayDeque<>();
    private long lastCrashCents = 0;

    public CrashManager(
            final JavaPlugin plugin,
            final Config config,
            final Lang lang,
            final MenuConfig menuConfig,
            final FairRoundService fairService,
            final ClientSeedStore clientSeedStore,
            final NameCache nameCache,
            final sh.kaden.crash.economy.EconomyGateway economyGateway
    ) {
        this.plugin = plugin;
        this.config = config;
        this.lang = lang;
        this.fairService = fairService;
        this.clientSeedStore = clientSeedStore;
        this.betManager = new BetManager(economyGateway, this, lang);
        this.menuManager = new MenuManager(plugin, this, config, lang, menuConfig, clientSeedStore, nameCache);
        for (RoundRecord r : fairService.recentRecords(MAX_HISTORY)) {
            historyCents.addLast(r.crashCents());
        }
        RoundRecord last = fairService.getLastRevealed();
        if (last != null) {
            lastCrashCents = last.crashCents();
        }
    }

    // ---------------------------------------------------------------- lifecycle

    public void startGame() {
        if (gameState != GameState.NOT_RUNNING) {
            return;
        }
        plugin.getLogger().info("Starting crash game.");
        enterPreGame();
    }

    public boolean stopGame() {
        if (gameState == GameState.NOT_RUNNING) {
            return false;
        }
        boolean wasRunning = gameState == GameState.RUNNING
                || (gameState == GameState.PAUSED && pausedFrom == GameState.RUNNING);
        // Capture payout totals BEFORE refundAll() resets the counters.
        long paidBeforeStop = betManager.getTotalPaidCents();
        int cashedBeforeStop = betManager.getCashedCount();
        cancelAllTasks();
        int refunded = betManager.refundAll();
        if (wasRunning && fairService.isLocked()) {
            fairService.revealAndPrepareNext(RoundRecord.STATUS_VOID_REFUNDED,
                    paidBeforeStop, cashedBeforeStop);
            syncFromLastRecord();
        }
        pausedFrom = null;
        gameState = GameState.NOT_RUNNING;
        currentMultiplierCents = 0;
        plugin.getLogger().info("Crash game stopped; refunded " + refunded + " bet(s).");
        menuManager.updateMenus();
        publishWall();
        return true;
    }

    public boolean pauseGame() {
        if (gameState != GameState.PRE_GAME && gameState != GameState.RUNNING) {
            return false;
        }
        pausedFrom = gameState;
        cancelAllTasks();
        gameState = GameState.PAUSED;
        menuManager.updateMenus();
        publishWall();
        return true;
    }

    public boolean resumeGame() {
        if (gameState != GameState.PAUSED || pausedFrom == null) {
            return false;
        }
        GameState from = pausedFrom;
        pausedFrom = null;
        gameState = from;
        if (from == GameState.PRE_GAME) {
            scheduleCountdown();
        } else {
            scheduleGame();
        }
        menuManager.updateMenus();
        publishWall();
        return true;
    }

    /** Plugin disable: refund bets, void a locked round honestly, stop tasks. */
    public void shutdown() {
        try {
            boolean wasLocked = fairService.isLocked();
            long paid = betManager.getTotalPaidCents();
            int cashed = betManager.getCashedCount();
            cancelAllTasks();
            betManager.refundAll();
            if (wasLocked) {
                fairService.revealAndPrepareNext(RoundRecord.STATUS_VOID_REFUNDED, paid, cashed);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Error while shutting down crash game cleanly: " + e.getMessage());
        } finally {
            wallDisplay.shutdown();
            fairService.close();
        }
    }

    // ---------------------------------------------------------------- phases

    private void enterPreGame() {
        cancelAllTasks();
        fairService.beginRound(config.getHouseEdge(), config.getMaxCrashCapCents());
        gameState = GameState.PRE_GAME;
        preGameCountdown = config.getCountdownTime();
        currentMultiplierCents = 100;
        elapsedTicks = 0;
        clearSamples();
        pushSample(100);
        scheduleCountdown();
        menuManager.updateMenus();
        publishWall();
    }

    private void scheduleCountdown() {
        countdownTask = plugin.getServer().getGlobalRegionScheduler().runAtFixedRate(
                plugin, task -> {
                    if (preGameCountdown <= 0) {
                        task.cancel();
                        countdownTask = null;
                        lockAndRun();
                        return;
                    }
                    menuManager.updateMenus();
                    publishWall();
                    preGameCountdown--;
                }, 1, 20);
    }

    private void lockAndRun() {
        // Combine the personal seeds of this round's bettors (explicit seeds only).
        Map<String, String> contributors = new HashMap<>();
        for (UUID bettor : betManager.getBets().keySet()) {
            String seed = clientSeedStore.get(bettor);
            if (seed != null) {
                contributors.put(bettor.toString(), seed);
            }
        }
        String combined = FairCrash.combineClientSeeds(contributors, config.getDefaultClientSeed());
        fairService.lockRound(combined, FairCrash.contributorLines(contributors),
                betManager.currentPoolCents(), betManager.currentBettorCount());

        gameState = GameState.RUNNING;
        currentMultiplierCents = 100;
        elapsedTicks = 0;
        clearSamples();
        pushSample(100);
        scheduleGame();
        menuManager.updateMenus();
        publishWall();
    }

    private void scheduleGame() {
        gameTask = plugin.getServer().getGlobalRegionScheduler().runAtFixedRate(
                plugin, task -> tickGame(task), 1, Math.max(1, config.getGameTick()));
    }

    private void tickGame(final ScheduledTask task) {
        long next = Math.round(currentMultiplierCents * (1.0 + config.getCrashSpeedMultiplier()));
        if (next <= currentMultiplierCents) {
            next = currentMultiplierCents + 1;
        }
        currentMultiplierCents = next;
        elapsedTicks += Math.max(1, config.getGameTick());
        pushSample(next);

        if (fairService.hasCrashed(next)) {
            task.cancel();
            gameTask = null;
            crashNow();
            return;
        }
        menuManager.updateMenus();
        publishWall();
    }

    private void crashNow() {
        gameState = GameState.POST_GAME;
        crashAtEpochMs = System.currentTimeMillis();
        long paid = betManager.getTotalPaidCents();
        int cashed = betManager.getCashedCount();
        RoundRecord record = fairService.revealAndPrepareNext(RoundRecord.STATUS_COMPLETED, paid, cashed);
        lastCrashCents = record.crashCents();
        historyCents.addLast(record.crashCents());
        while (historyCents.size() > MAX_HISTORY) {
            historyCents.pollFirst();
        }
        betManager.newGame();
        menuManager.updateMenus();
        publishWall();
        postTask = plugin.getServer().getGlobalRegionScheduler().runDelayed(
                plugin, task -> {
                    postTask = null;
                    enterPreGame();
                }, Math.max(1, config.getPostGameTime() * 20L));
    }

    private void syncFromLastRecord() {
        RoundRecord last = fairService.getLastRevealed();
        if (last != null) {
            lastCrashCents = last.crashCents();
            if (historyCents.isEmpty() || historyCents.peekLast() != last.crashCents()) {
                historyCents.addLast(last.crashCents());
                while (historyCents.size() > MAX_HISTORY) {
                    historyCents.pollFirst();
                }
            }
        }
    }

    private void cancelAllTasks() {
        if (countdownTask != null) { countdownTask.cancel(); countdownTask = null; }
        if (gameTask != null) { gameTask.cancel(); gameTask = null; }
        if (postTask != null) { postTask.cancel(); postTask = null; }
    }

    // ---------------------------------------------------------------- bets routing

    public BetManager.BetTarget betTarget() {
        return switch (gameState) {
            case PRE_GAME, NOT_RUNNING -> BetManager.BetTarget.CURRENT;
            case PAUSED -> pausedFrom == GameState.PRE_GAME
                    ? BetManager.BetTarget.CURRENT : BetManager.BetTarget.NEXT;
            default -> BetManager.BetTarget.NEXT;
        };
    }

    // ---------------------------------------------------------------- wall

    public void setWallDisplay(final WallDisplay display) {
        this.wallDisplay = display == null ? WallDisplay.NO_OP : display;
        publishWall();
    }

    public WallDisplay getWallDisplay() {
        return wallDisplay;
    }

    private void publishWall() {
        if (wallDisplay == WallDisplay.NO_OP) {
            return;
        }
        WallSnapshot.Act act = WallSnapshot.actFor(gameState, false);
        boolean crashed = act == WallSnapshot.Act.CRASHED;
        RoundRecord last = fairService.getLastRevealed();
        long[] history = new long[historyCents.size()];
        int i = 0;
        for (long h : historyCents) {
            history[i++] = h;
        }
        // In Act III the depicted round is the just-revealed one; its nonce
        // (not the next round's) is what /crash verify must reference.
        long snapshotNonce = crashed && last != null ? last.nonce() : fairService.currentNonce();
        WallSnapshot snapshot = new WallSnapshot(
                gameState.name(),
                act,
                snapshotNonce,
                fairService.currentCommitment(),
                crashed && last != null ? last.serverSeed() : null,
                crashed && last != null ? last.crashCents() : 0,
                currentMultiplierCents,
                gameState == GameState.PRE_GAME || (gameState == GameState.PAUSED && pausedFrom == GameState.PRE_GAME)
                        ? preGameCountdown : 0,
                config.getCountdownTime(),
                elapsedTicks,
                snapshotSamples(),
                history,
                betManager.currentBettorCount(),
                betManager.getCashedCount(),
                betManager.currentPoolCents(),
                crashAtEpochMs,
                System.currentTimeMillis()
        );
        wallDisplay.publish(snapshot);
    }

    private void pushSample(final long cents) {
        samples[sampleHead] = cents;
        sampleHead = (sampleHead + 1) % MAX_SAMPLES;
        if (sampleCount < MAX_SAMPLES) {
            sampleCount++;
        }
    }

    private void clearSamples() {
        sampleCount = 0;
        sampleHead = 0;
    }

    private long[] snapshotSamples() {
        long[] out = new long[sampleCount];
        int start = sampleCount < MAX_SAMPLES ? 0 : sampleHead;
        for (int i = 0; i < sampleCount; i++) {
            out[i] = samples[(start + i) % MAX_SAMPLES];
        }
        return out;
    }

    public long[] getHistoryCents() {
        long[] out = new long[historyCents.size()];
        int i = 0;
        for (long h : historyCents) {
            out[i++] = h;
        }
        return out;
    }

    // ---------------------------------------------------------------- accessors

    public GameState getGameState() {
        return gameState;
    }

    public GameState getPausedFrom() {
        return pausedFrom;
    }

    public double getCurrentMultiplier() {
        return currentMultiplierCents / 100.0;
    }

    public long getCurrentMultiplierCents() {
        return currentMultiplierCents;
    }

    /** Revealed crash point only (0 before the first reveal). Safe for menus post-crash. */
    public double getCrashPoint() {
        return lastCrashCents / 100.0;
    }

    public long getLastCrashCents() {
        return lastCrashCents;
    }

    public int getPreGameCountdown() {
        return preGameCountdown;
    }

    public BetManager getBetManager() {
        return betManager;
    }

    public MenuManager getMenuManager() {
        return menuManager;
    }

    public FairRoundService getFairService() {
        return fairService;
    }

    public ClientSeedStore getClientSeedStore() {
        return clientSeedStore;
    }

    public Config getConfig() {
        return config;
    }

    public Lang getLang() {
        return lang;
    }

    public long getElapsedTicks() {
        return elapsedTicks;
    }

    public long getCrashAtEpochMs() {
        return crashAtEpochMs;
    }

    public enum GameState {
        NOT_RUNNING,
        PAUSED,
        PRE_GAME,
        RUNNING,
        POST_GAME
    }
}
