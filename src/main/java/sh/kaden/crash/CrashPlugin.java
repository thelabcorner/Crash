package sh.kaden.crash;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.command.CrashCommand;
import sh.kaden.crash.config.Config;
import sh.kaden.crash.config.Lang;
import sh.kaden.crash.config.MenuConfig;
import sh.kaden.crash.fair.ClientSeedStore;
import sh.kaden.crash.fair.FairRoundService;
import sh.kaden.crash.game.crash.CrashManager;
import sh.kaden.crash.utils.NameCache;
import sh.kaden.crash.wall.WallBootstrap;

import java.nio.file.Path;

/**
 * Crash plugin entry point. Wires config, fairness persistence, the round
 * manager, menus, commands, and (optionally) the ImageFrame wall.
 */
public final class CrashPlugin extends JavaPlugin {

    private CrashManager crashManager;

    @Override
    public void onLoad() {
        // Register the ImageFrame live-wall loader as early as possible:
        // ImageFrame loads persisted maps on enable, which may run before
        // this plugin's onEnable. Registration is a no-op without ImageFrame.
        WallBootstrap.registerImageFrameLoaderIfPresent(this);
    }

    @Override
    public void onEnable() {
        try {
            Config config = new Config(this);
            Lang lang = new Lang(this);
            MenuConfig menuConfig = new MenuConfig(this, lang);

            Path data = getDataFolder().toPath();
            FairRoundService fairService = new FairRoundService(
                    data.resolve("fair-state.properties"), data.resolve("rounds.jsonl"));
            fairService.init();
            ClientSeedStore clientSeedStore = new ClientSeedStore(data.resolve("client-seeds.properties"));
            NameCache nameCache = new NameCache();
            getServer().getPluginManager().registerEvents(nameCache, this);

            sh.kaden.crash.economy.EconomyGateway economyGateway =
                    sh.kaden.crash.economy.EconomyBootstrap.createGateway(this);
            if (!economyGateway.isAvailable()) {
                getLogger().warning("Economy unavailable: " + economyGateway.unavailableReason()
                        + ". Betting is disabled; fairness, history, menus and the wall remain available.");
            }
            crashManager = new CrashManager(this, config, lang, menuConfig, fairService, clientSeedStore, nameCache, economyGateway);
            getServer().getPluginManager().registerEvents(crashManager.getMenuManager(), this);

            BasicCommand command = new CrashCommand(crashManager, lang, config);
            getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS,
                    event -> event.registrar().register("crash", command));

            WallBootstrap.initWallIfPresent(this, crashManager, config);

            if (config.isAutoStart()) {
                crashManager.startGame();
            }
            getLogger().info("Crash enabled: provably-fair rounds, "
                    + (config.getHouseEdge() * 100) + "% house edge, wall "
                    + (crashManager.getWallDisplay().isActive() ? "active." : "inactive (" + crashManager.getWallDisplay().status() + ")."));
        } catch (Throwable e) {
            getLogger().severe("Failed to enable Crash: " + e.getMessage());
            e.printStackTrace();
            getServer().getPluginManager().disablePlugin(this);
        }
    }

    @Override
    public void onDisable() {
        if (crashManager != null) {
            crashManager.shutdown();
            crashManager = null;
        }
    }

    public CrashManager getCrashManager() {
        return crashManager;
    }
}
