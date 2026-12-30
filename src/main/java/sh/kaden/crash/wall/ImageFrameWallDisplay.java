package sh.kaden.crash.wall;

import com.loohp.imageframe.ImageFrame;
import com.loohp.imageframe.objectholders.ImageMap;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;
import sh.kaden.crash.config.Config;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * ImageFrame-backed wall driver.
 *
 * <p>Threading/performance: exactly one daemon render thread. Game
 * snapshots arrive via {@link #publish} into an {@link AtomicReference}
 * (latest-frame-wins, no queue). The loop renders at the configured fps
 * cap with fixed-delay scheduling, so a slow frame drops the next slot
 * instead of backlog-building. Palette conversion, SVG/Java2D rendering,
 * map-view lookups, and packet sends all happen here — never on the main
 * thread. Packet sends are additionally rate-limited by ImageFrame and
 * suppressed per-tile when palette bytes are unchanged.</p>
 */
public final class ImageFrameWallDisplay implements WallDisplay {

    private final JavaPlugin plugin;
    private final Config config;
    private final WallFrameRenderer renderer;
    private final Path wallFile;
    private final ScheduledExecutorService executor;
    private final AtomicReference<WallSnapshot> latest = new AtomicReference<>();
    private final AtomicLong renderedFrames = new AtomicLong();
    private final AtomicLong unchangedFramesTotal = new AtomicLong();
    private volatile WallSnapshot.Act segmentAct;
    private volatile long lastGenMs;

    private volatile LiveWallImageMap liveMap;
    private volatile String lastError;
    private volatile long lastErrorLogMs;
    private volatile long lastResolveAttemptMs;
    private volatile long lastRenderMs = -1;
    private final Object setupLock = new Object();

    private int storedIndex = -1;
    private List<Integer> storedMapIds = List.of();
    private int storedWidth;
    private int storedHeight;

    public ImageFrameWallDisplay(final JavaPlugin plugin, final Config config) {
        this.plugin = plugin;
        this.config = config;
        this.wallFile = plugin.getDataFolder().toPath().resolve("wall.properties");
        Path templateFile = plugin.getDataFolder().toPath().resolve(config.getWallTemplate());
        String template = loadTemplate(templateFile);
        this.renderer = new WallFrameRenderer(template,
                config.getWallWidth() * 128, config.getWallHeight() * 128,
                config.getWallRendererMode() == Config.WallRendererMode.SVG_FULL
                        ? WallFrameRenderer.Mode.SVG_FULL : WallFrameRenderer.Mode.SVG_BACKGROUND);
        loadStoredWall();
        // Producer wakeups at tick rate (50ms); act-adaptive generation pacing
        // happens inside renderTick. Playback swapping is ImageFrame's job.
        long periodMs = 50;
        this.executor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "CrashWallRender");
            t.setDaemon(true);
            return t;
        });
        this.executor.scheduleWithFixedDelay(this::renderTickSafe, 0, periodMs, TimeUnit.MILLISECONDS);
        plugin.getLogger().info("Crash wall render thread started at " + config.getWallFps() + " fps (mode "
                + config.getWallRendererMode() + ").");
    }

    private String loadTemplate(final Path templateFile) {
        try {
            if (Files.exists(templateFile)) {
                // Refresh if the admin edited the file while the server was off.
                String content = Files.readString(templateFile, StandardCharsets.UTF_8);
                // Cheap staleness refresh is handled by renderer.setTemplate in renderTick via mtime check.
                templateMtime = Files.getLastModifiedTime(templateFile).toMillis();
                templateFilePath = templateFile;
                return content;
            }
            if (templateFile.getParent() != null) {
                Files.createDirectories(templateFile.getParent());
            }
            try (InputStream in = getClass().getResourceAsStream("/wall.svg")) {
                if (in != null) {
                    Files.copy(in, templateFile);
                }
            }
            if (Files.exists(templateFile)) {
                templateFilePath = templateFile;
                templateMtime = Files.getLastModifiedTime(templateFile).toMillis();
                return Files.readString(templateFile, StandardCharsets.UTF_8);
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to load wall template file, using bundled default: " + e.getMessage());
        }
        templateFilePath = templateFile;
        return WallFrameRenderer.loadDefaultTemplate();
    }

    private volatile Path templateFilePath;
    private volatile long templateMtime;

    private void refreshTemplateIfChanged() {
        Path f = templateFilePath;
        if (f == null) return;
        try {
            if (Files.exists(f)) {
                long mtime = Files.getLastModifiedTime(f).toMillis();
                if (mtime != templateMtime) {
                    templateMtime = mtime;
                    renderer.setTemplate(Files.readString(f, StandardCharsets.UTF_8));
                    plugin.getLogger().info("Crash wall template reloaded from " + f.getFileName() + ".");
                }
            }
        } catch (Exception ignored) {
        }
    }

    // ---------------------------------------------------------------- WallDisplay

    @Override
    public void publish(final WallSnapshot snapshot) {
        latest.set(snapshot);
    }

    @Override
    public boolean isActive() {
        LiveWallImageMap m = liveMap;
        return m != null && m.isValid();
    }

    @Override
    public String status() {
        if (isActive()) {
            return "active (ImageFrame #" + liveMap.getImageIndex() + ", "
                    + config.getWallWidth() + "x" + config.getWallHeight() + ")";
        }
        if (lastError != null) {
            return lastError;
        }
        if (storedIndex >= 0) {
            return "configured (ImageFrame #" + storedIndex + "), waiting for ImageFrame to load it";
        }
        return "not configured; run /crash wall setup";
    }

    private volatile boolean setupInProgress;

    /**
     * Initiates wall creation/resolution. Creation runs on the render
     * thread (ImageFrame loaders block on sync futures, so this must never
     * run on the main thread). {@code player} may be null (console setup);
     * maps are delivered to the player on the main thread when ready.
     */
    @Override
    public boolean setup(final Player player) {
        if (!WallRegistrar.ensureRegistered(plugin)) {
            lastError = "ImageFrame live-wall loader is not registered";
            return false;
        }
        if (isActive()) {
            if (player != null) {
                plugin.getServer().getGlobalRegionScheduler().execute(plugin, () -> giveWallMaps(player));
            }
            return true;
        }
        if (setupInProgress) {
            return true;
        }
        setupInProgress = true;
        executor.submit(() -> {
            try {
                createOrResolveWall(player);
            } catch (Exception e) {
                lastError = "wall setup failed: " + rootMessage(e);
                plugin.getLogger().warning("Crash wall setup failed: " + e);
            } finally {
                setupInProgress = false;
            }
        });
        return true;
    }

    private void createOrResolveWall(final Player player) throws Exception {
        synchronized (setupLock) {
            if (tryResolveStored()) {
                deliverMaps(player);
                return;
            }
            LiveWallImageMapLoader loader = WallRegistrar.getLoader();
            if (loader == null) {
                lastError = "ImageFrame live-wall loader unavailable";
                return;
            }
            List<Integer> reuseIds = storedMapIds.size() == config.getWallWidth() * config.getWallHeight()
                    ? storedMapIds : null;
            LiveWallImageMapCreateInfo info = new LiveWallImageMapCreateInfo(
                    ImageFrame.imageMapManager, "CrashWall", null, reuseIds,
                    config.getWallWidth(), config.getWallHeight(),
                    com.loohp.imageframe.objectholders.DitheringType.NEAREST_COLOR,
                    ImageMap.CONSOLE_CREATOR);
            LiveWallImageMap created = loader.create(info).get(60, TimeUnit.SECONDS);
            if (ImageFrame.imageMapManager.getFromImageId(created.getImageIndex()) == null) {
                ImageFrame.imageMapManager.addMap(created);
            }
            storedIndex = created.getImageIndex();
            storedMapIds = new ArrayList<>(created.getMapIds());
            storedWidth = config.getWallWidth();
            storedHeight = config.getWallHeight();
            persistStoredWall();
            liveMap = created;
            lastError = null;
            plugin.getLogger().info("Crash wall created as ImageFrame map #" + storedIndex
                    + " (" + storedWidth + "x" + storedHeight + ").");
            deliverMaps(player);
        }
    }

    private void deliverMaps(final Player player) {
        if (player == null) {
            return;
        }
        plugin.getServer().getGlobalRegionScheduler().execute(plugin, () -> {
            if (player.isOnline()) {
                giveWallMaps(player);
            }
        });
    }

    @Override
    public boolean clear() {
        synchronized (setupLock) {
            boolean cleared = false;
            try {
                if (liveMap != null && liveMap.isValid()) {
                    ImageFrame.imageMapManager.deleteMap(liveMap.getImageIndex());
                    cleared = true;
                } else if (storedIndex >= 0 && ImageFrame.imageMapManager != null
                        && ImageFrame.imageMapManager.getFromImageId(storedIndex) != null) {
                    ImageFrame.imageMapManager.deleteMap(storedIndex);
                    cleared = true;
                }
            } catch (Exception e) {
                plugin.getLogger().warning("Crash wall clear failed: " + e.getMessage());
            }
            liveMap = null;
            storedIndex = -1;
            storedMapIds = List.of();
            storedWidth = 0;
            storedHeight = 0;
            try {
                Files.deleteIfExists(wallFile);
            } catch (IOException ignored) {
            }
            return cleared;
        }
    }

    @Override
    public void shutdown() {
        executor.shutdownNow();
    }

    // ---------------------------------------------------------------- resolution/persistence

    private boolean tryResolveStored() {
        LiveWallImageMap current = liveMap;
        if (current != null && current.isValid()
                && current.getWidth() == config.getWallWidth() && current.getHeight() == config.getWallHeight()) {
            return true;
        }
        if (ImageFrame.imageMapManager == null) {
            return false;
        }
        ImageMap found = null;
        if (storedIndex >= 0) {
            found = ImageFrame.imageMapManager.getFromImageId(storedIndex);
        }
        if (found == null && !storedMapIds.isEmpty()) {
            org.bukkit.map.MapView view = org.bukkit.Bukkit.getMap(storedMapIds.get(0));
            if (view != null) {
                found = ImageFrame.imageMapManager.getFromMapView(view);
            }
        }
        if (found instanceof LiveWallImageMap live
                && live.getWidth() == config.getWallWidth() && live.getHeight() == config.getWallHeight()) {
            liveMap = live;
            storedIndex = live.getImageIndex();
            storedMapIds = new ArrayList<>(live.getMapIds());
            storedWidth = live.getWidth();
            storedHeight = live.getHeight();
            lastError = null;
            plugin.getLogger().info("Crash wall attached to ImageFrame map #" + storedIndex + ".");
            return true;
        }
        return false;
    }

    private void loadStoredWall() {
        if (!Files.exists(wallFile)) {
            return;
        }
        Properties p = new Properties();
        try (InputStream in = Files.newInputStream(wallFile)) {
            p.load(in);
            storedIndex = Integer.parseInt(p.getProperty("index", "-1"));
            storedWidth = Integer.parseInt(p.getProperty("width", "0"));
            storedHeight = Integer.parseInt(p.getProperty("height", "0"));
            String ids = p.getProperty("mapIds", "");
            List<Integer> parsed = new ArrayList<>();
            if (!ids.isBlank()) {
                for (String part : ids.split(",")) {
                    parsed.add(Integer.parseInt(part.trim()));
                }
            }
            storedMapIds = parsed;
        } catch (Exception e) {
            plugin.getLogger().warning("Failed to read wall.properties: " + e.getMessage());
        }
    }

    private void persistStoredWall() {
        try {
            Properties p = new Properties();
            p.setProperty("index", Integer.toString(storedIndex));
            p.setProperty("width", Integer.toString(storedWidth));
            p.setProperty("height", Integer.toString(storedHeight));
            StringBuilder ids = new StringBuilder();
            for (int i = 0; i < storedMapIds.size(); i++) {
                if (i > 0) ids.append(',');
                ids.append(storedMapIds.get(i));
            }
            p.setProperty("mapIds", ids.toString());
            try (var out = Files.newOutputStream(wallFile)) {
                p.store(out, "crash wall (ImageFrame live map)");
            }
        } catch (IOException e) {
            plugin.getLogger().warning("Failed to persist wall.properties: " + e.getMessage());
        }
    }

    private void giveWallMaps(final Player player) {
        String format = ImageFrame.mapItemFormat != null ? ImageFrame.mapItemFormat : "{ImageID}";
        for (ItemStack mapItem : liveMap.getMaps(format)) {
            var leftover = player.getInventory().addItem(mapItem);
            for (ItemStack left : leftover.values()) {
                player.getWorld().dropItemNaturally(player.getLocation(), left);
            }
        }
    }

    // ---------------------------------------------------------------- render loop

    private void renderTickSafe() {
        try {
            renderTick();
        } catch (Throwable t) {
            long now = System.currentTimeMillis();
            if (now - lastErrorLogMs > 60_000) {
                lastErrorLogMs = now;
                lastError = "wall render error: " + t.getMessage();
                plugin.getLogger().warning("Crash wall render failed: " + t);
            }
        }
    }

    private void renderTick() {
        LiveWallImageMap map = liveMap;
        if (map == null || !map.isValid()) {
            long now = System.currentTimeMillis();
            if (now - lastResolveAttemptMs >= 2000) {
                lastResolveAttemptMs = now;
                refreshTemplateIfChanged();
                tryResolveStored();
            }
            return;
        }
        refreshTemplateIfChanged();
        WallSnapshot snapshot = latest.get();
        if (snapshot == null) {
            return;
        }
        // Segment transitions: begin a fresh animated segment per act. The
        // manager resyncs viewers via ImageMapUpdatedEvent; frames appended
        // after this point play back at tick rate by fake-id swapping.
        WallSnapshot.Act act = snapshot.act();
        int generationFps = act == WallSnapshot.Act.BETTING
                ? Math.min(config.getWallFps(), config.getWallBettingFps())
                : config.getWallFps();
        if (act != segmentAct) {
            segmentAct = act;
            map.beginSegment(generationFps);
            map.fireUpdatedEvent();
            lastGenMs = 0;
        }
        long nowGen = System.currentTimeMillis();
        if (nowGen - lastGenMs < 1000L / Math.max(1, generationFps)) {
            return; // producer pacing: playback repeats/clamps the last frame
        }
        lastGenMs = nowGen;
        long t0 = System.nanoTime();
        BufferedImage frame = renderer.render(snapshot, nowGen);
        int changed = map.appendFrame(frame);
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        lastRenderMs = elapsedMs;
        renderedFrames.incrementAndGet();
        if (changed == 0) {
            unchangedFramesTotal.incrementAndGet();
        }
    }

    /** Visible for tests/metrics. */
    public long getRenderedFrames() {
        return renderedFrames.get();
    }

    public long getLastRenderMs() {
        return lastRenderMs;
    }

    public LiveWallImageMap getLiveMap() {
        return liveMap;
    }

    private static String rootMessage(final Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) c = c.getCause();
        return String.valueOf(c.getMessage());
    }
}
