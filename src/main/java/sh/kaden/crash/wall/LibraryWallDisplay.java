package sh.kaden.crash.wall;

import com.thelabcorner.svgstream.api.StreamConfig;
import com.thelabcorner.svgstream.api.StreamHandle;
import com.thelabcorner.svgstream.api.StreamStats;
import com.thelabcorner.svgstream.api.SvgStreamApi;
import com.thelabcorner.svgstream.api.UiStats;
import com.thelabcorner.svgstream.api.UiButton;
import com.thelabcorner.svgstream.api.UiEventType;
import com.thelabcorner.svgstream.api.UiPointerEvent;
import org.bukkit.Bukkit;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Player;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.config.Config;
import sh.kaden.crash.game.crash.CrashManager;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Thin Crash-side adapter over the imageframe-svg-stream library.
 *
 * <p>Crash keeps only presentation: it renders {@link WallSnapshot}s to
 * images (via {@link WallFrameRenderer}, whose SVG rasterization is
 * delegated to the library's SvgScene) and maps snapshot acts to library
 * segments/fps. All streaming, palette, segment-store, fake-map delivery,
 * and producer-thread logic lives in the library. This class is loaded
 * only when the library plugin is present (see WallBootstrap reflection
 * bridge), so Crash never links library/ImageFrame types when absent.</p>
 *
 * <p>Result non-exposure is preserved: snapshots handed to the renderer
 * contain the revealed seed/crash only in the CRASHED act (see
 * {@code CrashManager.publishWall}).</p>
 */
public final class LibraryWallDisplay implements WallDisplay {

    private final JavaPlugin plugin;
    private final CrashManager crashManager;
    private final Config config;
    private final WallFrameRenderer renderer;
    private final StreamHandle handle;
    private final AtomicReference<WallSnapshot> latest = new AtomicReference<>();
    private volatile WallSnapshot.Act segmentAct;

    public LibraryWallDisplay(final JavaPlugin plugin, final CrashManager crashManager, final Config config) {
        this.plugin = plugin;
        this.crashManager = crashManager;
        this.config = config;
        this.renderer = new WallFrameRenderer(loadTemplateString(plugin, config),
                config.getWallWidth() * 128, config.getWallHeight() * 128,
                WallFrameRenderer.Mode.valueOf(config.getWallRendererMode().name()));

        RegisteredServiceProvider<SvgStreamApi> rsp =
                plugin.getServer().getServicesManager().getRegistration(SvgStreamApi.class);
        if (rsp == null) {
            throw new IllegalStateException("SvgStreamApi service not registered (library plugin not enabled?)");
        }
        SvgStreamApi api = rsp.getProvider();
        handle = api.open(new StreamConfig("crash:wall",
                config.getWallWidth(), config.getWallHeight(),
                config.getWallFps(), 300, true, true,
                config.isWallInteractive(), false, 6.0, 500L, false));
        int[] buttonRect = WallFrameRenderer.actionButtonRect(
                config.getWallWidth() * 128, config.getWallHeight() * 128);
        handle.setUiButtons(List.of(
                new UiButton("bet10", buttonRect[0], buttonRect[1], buttonRect[2], buttonRect[3]),
                new UiButton("cashout", buttonRect[0], buttonRect[1], buttonRect[2], buttonRect[3])));
        handle.setUiClickHandler(this::onUiClick);
        adoptLegacyWall();
        handle.setSource(nowMs -> {
            WallSnapshot s = latest.get();
            if (s == null) {
                return null;
            }
            if (s.act() != segmentAct) {
                segmentAct = s.act();
                handle.beginSegment(s.act().name(), fpsFor(s.act()));
            }
            return renderer.render(s, nowMs);
        });
        handle.start();
        handle.setupWall();
    }

    private int fpsFor(final WallSnapshot.Act act) {
        return act == WallSnapshot.Act.BETTING
                ? Math.min(config.getWallFps(), config.getWallBettingFps())
                : config.getWallFps();
    }

    /** Migrate a wall created by the pre-library implementation, if present. */
    private void adoptLegacyWall() {
        Path legacy = plugin.getDataFolder().toPath().resolve("wall.properties");
        if (!Files.exists(legacy)) {
            return;
        }
        try (InputStream in = Files.newInputStream(legacy)) {
            Properties p = new Properties();
            p.load(in);
            int index = Integer.parseInt(p.getProperty("index", "-1"));
            List<Integer> ids = new ArrayList<>();
            String raw = p.getProperty("mapIds", "");
            if (!raw.isBlank()) {
                for (String part : raw.split(",")) {
                    ids.add(Integer.parseInt(part.trim()));
                }
            }
            if (index >= 0 && ids.size() == config.getWallWidth() * config.getWallHeight()) {
                handle.adoptExisting(index, ids);
                plugin.getLogger().info("Adopted existing wall map #" + index + " from legacy Crash wall.properties.");
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Failed to adopt legacy wall.properties: " + e.getMessage());
        }
    }

    private static String loadTemplateString(final JavaPlugin plugin, final Config config) {
        Path file = plugin.getDataFolder().toPath().resolve(config.getWallTemplate());
        try {
            if (!Files.exists(file)) {
                if (file.getParent() != null) {
                    Files.createDirectories(file.getParent());
                }
                try (InputStream in = LibraryWallDisplay.class.getResourceAsStream("/wall.svg")) {
                    if (in != null) {
                        Files.copy(in, file);
                    }
                }
            }
            if (Files.exists(file)) {
                return Files.readString(file, StandardCharsets.UTF_8);
            }
        } catch (Exception e) {
            plugin.getLogger().warning("Failed to load wall template file, using bundled default: " + e.getMessage());
        }
        return WallFrameRenderer.loadDefaultTemplate();
    }

    @Override
    public void publish(final WallSnapshot snapshot) {
        latest.set(snapshot);
        WallSnapshot.Act act = snapshot == null ? null : snapshot.act();
        handle.setButtonEnabled("bet10", act == WallSnapshot.Act.BETTING);
        handle.setButtonEnabled("cashout", act == WallSnapshot.Act.FLYING);
    }

    /**
     * Wall-button clicks arrive on the firing thread; hop to the global
     * region and reuse the exact command paths (never BetManager directly).
     * The library only ever sees act state (button enablement), never
     * outcomes, so result non-exposure is preserved.
     */
    private void onUiClick(final UiPointerEvent event) {
        if (event == null || event.type() != UiEventType.CLICK) {
            return;
        }
        Player player = event.player();
        if (player == null || !player.isOnline()) {
            return;
        }
        String command = switch (event.elementId() == null ? "" : event.elementId()) {
            case "bet10" -> "crash 10";
            case "cashout" -> "crash cashout";
            default -> null;
        };
        if (command == null) {
            return;
        }
        Bukkit.getGlobalRegionScheduler().execute(plugin, () -> {
            if (player.isOnline()) {
                Bukkit.dispatchCommand(player, command);
            }
        });
    }

    @Override
    public void shutdown() {
        handle.close();
        renderer.close();
    }

    @Override
    public boolean isActive() {
        return handle.isWallReady();
    }

    @Override
    public String status() {
        StreamStats st = handle.stats();
        if (st.wallReady()) {
            String base = String.format(Locale.ROOT,
                    "active (ImageFrame #%d, %dx%d, gen %d fps, delivered %.1f fps)",
                    st.imageIndex(), config.getWallWidth(), config.getWallHeight(),
                    st.requestedFps(), st.deliveredFps());
            String ui = uiStatus();
            return ui.isEmpty() ? base : base + " " + ui;
        }
        if (st.imageIndex() >= 0) {
            return "configured (ImageFrame #" + st.imageIndex() + "), waiting for ImageFrame to load it";
        }
        return "not configured; run /crash wall setup";
    }

    @Override
    public String uiStatus() {
        if (!config.isWallInteractive()) {
            return "";
        }
        UiStats ui = handle.uiStats();
        return String.format(Locale.ROOT,
                "ui[aimed=%d sends=%d restores=%d clones=%d lastStamp=%.3fms transitions=%d clicks=%d]",
                ui.aimedPlayers(), ui.forcedSends(), ui.restoredSends(), ui.stampClones(),
                ui.lastStampMs(), ui.hoverTransitions(), ui.clicksDispatched());
    }

    @Override
    public boolean setup(final Player player) {
        if (player == null) {
            handle.setupWall();
            return true;
        }
        Block target = player.getTargetBlockExact(6);
        if (target != null) {
            // Aim-at-wall setup: library places/repairs frames on the backing
            // block, facing the player, rotation 0, fixed per library config.
            handle.placeAt(target.getLocation(), facingTowardsPlayer(player));
        } else {
            handle.giveMaps(player);
        }
        return true;
    }

    private static BlockFace facingTowardsPlayer(final Player player) {
        var dir = player.getLocation().getDirection();
        if (Math.abs(dir.getX()) > Math.abs(dir.getZ())) {
            return dir.getX() > 0 ? BlockFace.WEST : BlockFace.EAST;
        }
        return dir.getZ() > 0 ? BlockFace.NORTH : BlockFace.SOUTH;
    }

    @Override
    public boolean clear() {
        return handle.deleteWall();
    }

    @Override
    public boolean setCrosshair(final Player player, final Boolean enabled) {
        handle.setCrosshairEnabled(player, enabled);
        return handle.isCrosshairEnabled(player);
    }

    @Override
    public boolean isCrosshair(final Player player) {
        return handle.isCrosshairEnabled(player);
    }

    public StreamHandle getHandle() {
        return handle;
    }
}
