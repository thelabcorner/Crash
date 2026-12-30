package sh.kaden.crash.config;

import org.bukkit.plugin.java.JavaPlugin;
import org.spongepowered.configurate.CommentedConfigurationNode;
import org.spongepowered.configurate.ConfigurateException;
import org.spongepowered.configurate.yaml.YamlConfigurationLoader;

import java.io.File;
import java.nio.file.Paths;

import sh.kaden.crash.fair.FairCrash;

/**
 * Crash plugin configuration (config.yml via Configurate, relocated at build).
 */
public class Config {

    public enum WallRendererMode { SVG_FULL, SVG_BACKGROUND }

    private boolean autoStart = true;
    private int countdownTime = 10;
    private int postGameTime = 5;
    private double crashAnimationSeconds = 2.5;
    private int gameTick = 5;
    private double maxBet = 50000;
    private double crashSpeedMultiplier = 0.03;

    private double houseEdge = 0.02;
    private double maxCrashPoint = -1;
    private String defaultClientSeed = "crash";

    private boolean wallEnabled = true;
    private boolean wallInteractive = false;
    private int wallWidth = 4;
    private int wallHeight = 3;
    private int wallFps = 12;
    private int wallBettingFps = 4;
    private WallRendererMode wallRendererMode = WallRendererMode.SVG_BACKGROUND;
    private String wallTemplate = "wall.svg";

    private final JavaPlugin plugin;
    private CommentedConfigurationNode root;

    public Config(final JavaPlugin plugin) {
        this.plugin = plugin;
        if (!new File(this.plugin.getDataFolder(), "config.yml").exists()) {
            plugin.saveResource("config.yml", false);
        }
        this.loadConfig();
        this.loadConfigurationValues();
    }

    private void loadConfig() {
        final YamlConfigurationLoader loader = YamlConfigurationLoader.builder()
                .path(Paths.get(plugin.getDataFolder().getAbsolutePath(), "config.yml"))
                .build();
        try {
            root = loader.load();
        } catch (ConfigurateException e) {
            throw new RuntimeException("Failed to load the configuration.", e);
        }
    }

    private void loadConfigurationValues() {
        this.autoStart = root.node("auto-start").getBoolean(true);
        this.countdownTime = Math.max(1, root.node("countdown-time").getInt(10));
        this.postGameTime = Math.max(1, root.node("post-game-time").getInt(5));
        this.crashAnimationSeconds = clamp(root.node("crash-animation-seconds").getDouble(2.5), 1.4, 3.0);
        this.gameTick = Math.max(1, root.node("game-tick").getInt(5));
        this.crashSpeedMultiplier = Math.max(0.0001, root.node("crash-speed-multiplier").getDouble(0.03));
        this.maxBet = root.node("max-bet").getDouble(50000);

        double edge = root.node("fairness", "house-edge").getDouble(0.02);
        try {
            FairCrash.validateEdge(edge);
            this.houseEdge = edge;
        } catch (IllegalArgumentException e) {
            plugin.getLogger().warning("Invalid fairness.house-edge " + edge + "; using 0.02 (98% RTP).");
            this.houseEdge = 0.02;
        }
        this.maxCrashPoint = root.node("fairness", "max-crash-point").getDouble(-1);
        String seed = root.node("fairness", "default-client-seed").getString("crash");
        this.defaultClientSeed = FairCrash.isValidClientSeed(seed) ? seed : "crash";

        this.wallEnabled = root.node("wall", "enabled").getBoolean(true);
        this.wallInteractive = root.node("wall", "interactive").getBoolean(false);
        this.wallWidth = clampInt(root.node("wall", "width").getInt(4), 1, 16);
        this.wallHeight = clampInt(root.node("wall", "height").getInt(3), 1, 16);
        this.wallFps = clampInt(root.node("wall", "fps").getInt(12), 1, 20);
        this.wallBettingFps = clampInt(root.node("wall", "betting-fps").getInt(4), 1, 20);
        String mode = root.node("wall", "renderer-mode").getString("SVG_BACKGROUND");
        try {
            this.wallRendererMode = WallRendererMode.valueOf(mode.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (Exception e) {
            plugin.getLogger().warning("Invalid wall.renderer-mode '" + mode + "'; using SVG_BACKGROUND.");
            this.wallRendererMode = WallRendererMode.SVG_BACKGROUND;
        }
        String tpl = root.node("wall", "template").getString("wall.svg");
        this.wallTemplate = tpl == null || tpl.isBlank() ? "wall.svg" : tpl;
    }

    private static double clamp(final double v, final double min, final double max) {
        return Math.max(min, Math.min(max, v));
    }

    private static int clampInt(final int v, final int min, final int max) {
        return Math.max(min, Math.min(max, v));
    }

    public boolean isAutoStart() {
        return autoStart;
    }

    public int getCountdownTime() {
        return countdownTime;
    }

    public int getPostGameTime() {
        return postGameTime;
    }

    public double getCrashAnimationSeconds() {
        return crashAnimationSeconds;
    }

    public int getGameTick() {
        return gameTick;
    }

    public double getCrashSpeedMultiplier() {
        return crashSpeedMultiplier;
    }

    /** -1 disables the cap. */
    public double getMaxBet() {
        return maxBet;
    }

    public double getHouseEdge() {
        return houseEdge;
    }

    /** -1 disables the cap; otherwise converted to cents. */
    public long getMaxCrashCapCents() {
        if (maxCrashPoint <= 0) {
            return -1;
        }
        return Math.round(maxCrashPoint * 100.0);
    }

    public String getDefaultClientSeed() {
        return defaultClientSeed;
    }

    public boolean isWallEnabled() {
        return wallEnabled;
    }

    /** Interactive wall buttons/crosshair (wall.interactive, default off). */
    public boolean isWallInteractive() {
        return wallInteractive;
    }

    public int getWallWidth() {
        return wallWidth;
    }

    public int getWallHeight() {
        return wallHeight;
    }

    public int getWallFps() {
        return wallFps;
    }

    /** Generation fps cap during the (mostly static) betting act. */
    public int getWallBettingFps() {
        return wallBettingFps;
    }

    public WallRendererMode getWallRendererMode() {
        return wallRendererMode;
    }

    public String getWallTemplate() {
        return wallTemplate;
    }
}
