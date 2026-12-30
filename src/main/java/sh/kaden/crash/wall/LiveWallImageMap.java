package sh.kaden.crash.wall;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.loohp.imageframe.api.events.ImageMapUpdatedEvent;
import com.loohp.imageframe.objectholders.DitheringType;
import com.loohp.imageframe.objectholders.ImageMap;
import com.loohp.imageframe.objectholders.ImageMapAccessPermissionType;
import com.loohp.imageframe.objectholders.ImageMapLoader;
import com.loohp.imageframe.objectholders.ImageMapManager;
import com.loohp.imageframe.objectholders.LazyMappedBufferedImage;
import com.loohp.imageframe.objectholders.MutablePair;
import com.loohp.imageframe.objectholders.StandardLazyMappedBufferedImage;
import com.loohp.imageframe.storage.ImageFrameStorage;
import com.loohp.imageframe.utils.MapUtils;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.map.MapCursor;
import org.bukkit.map.MapView;

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A live, frame-pushable ImageFrame map.
 *
 * <p>Modeled on ImageFrame's {@code NonUpdatableStaticImageMap} (same
 * storage/rendering contract), except the tile images can be replaced at
 * runtime: {@link #pushFrame} re-dithers the combined wall image once,
 * splits it into map-palette tiles, and sends packets only for tiles whose
 * palette bytes actually changed, only to tracked viewers, through
 * ImageFrame's rate-limited packet queue.</p>
 */
public final class LiveWallImageMap extends ImageMap {

    private final Object frameLock = new Object();
    private BufferedImage[] currentTiles;
    private volatile byte[][] cachedColors;

    public LiveWallImageMap(
            final ImageMapManager manager,
            final ImageMapLoader<?, ?> loader,
            final int imageIndex,
            final String name,
            final BufferedImage[] initialTiles,
            final List<MapView> mapViews,
            final List<Integer> mapIds,
            final List<Map<String, MapCursor>> mapMarkers,
            final int width,
            final int height,
            final DitheringType ditheringType,
            final UUID creator,
            final Map<UUID, ImageMapAccessPermissionType> hasAccess,
            final long creationTime
    ) {
        super(manager, loader, imageIndex, name, mapViews, mapIds, mapMarkers,
                width, height, ditheringType, creator, hasAccess, creationTime);
        this.currentTiles = initialTiles;
        this.cacheControlTask.loadCacheIfManual();
    }

    /**
     * Pushes a new combined wall frame. Sends packets only for changed
     * tiles. Safe to call from the single wall render thread.
     *
     * @return number of tiles whose palette bytes changed.
     */
    public int pushFrame(final BufferedImage combined, final Collection<? extends Player> viewersHint) {
        byte[][] newColors;
        BufferedImage[] newTiles;
        boolean[] changed;
        synchronized (frameLock) {
            int expectedW = width * MapUtils.MAP_WIDTH;
            int expectedH = height * MapUtils.MAP_WIDTH;
            BufferedImage source = combined;
            if (source.getWidth() != expectedW || source.getHeight() != expectedH) {
                source = MapUtils.resize(combined, width, height);
            }
            byte[] combinedData = MapUtils.toMapPaletteBytes(source, ditheringType);
            int tiles = width * height;
            newColors = new byte[tiles][];
            newTiles = new BufferedImage[tiles];
            changed = new boolean[tiles];
            for (int i = 0; i < tiles; i++) {
                byte[] tileBytes = new byte[MapUtils.MAP_WIDTH * MapUtils.MAP_WIDTH];
                for (int y = 0; y < MapUtils.MAP_WIDTH; y++) {
                    int offset = ((i / width) * MapUtils.MAP_WIDTH + y) * (width * MapUtils.MAP_WIDTH)
                            + ((i % width) * MapUtils.MAP_WIDTH);
                    System.arraycopy(combinedData, offset, tileBytes, y * MapUtils.MAP_WIDTH, MapUtils.MAP_WIDTH);
                }
                newColors[i] = tileBytes;
                // Deep-copy the tile so renderer buffer reuse cannot corrupt retained tiles.
                BufferedImage sub = MapUtils.getSubImage(source, i % width, i / width);
                BufferedImage copy = new BufferedImage(MapUtils.MAP_WIDTH, MapUtils.MAP_WIDTH, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = copy.createGraphics();
                g.drawImage(sub, 0, 0, null);
                g.dispose();
                newTiles[i] = copy;
                changed[i] = cachedColors == null || cachedColors[i] == null || !Arrays.equals(cachedColors[i], tileBytes);
            }
            this.currentTiles = newTiles;
            this.cachedColors = newColors;
        }
        int changedCount = 0;
        for (boolean c : changed) if (c) changedCount++;
        if (changedCount == 0) {
            return 0;
        }
        Collection<? extends Player> viewers = viewersHint != null && !viewersHint.isEmpty() ? viewersHint : getViewers();
        if (viewers.isEmpty()) {
            return changedCount;
        }
        for (int i = 0; i < changed.length; i++) {
            if (changed[i]) {
                MapUtils.sendImageMap(mapViews.get(i), viewers);
            }
        }
        return changedCount;
    }

    @Override
    public void loadColorCache() {
        synchronized (frameLock) {
            if (currentTiles == null || currentTiles.length == 0 || currentTiles[0] == null) {
                return;
            }
            BufferedImage combined = new BufferedImage(width * MapUtils.MAP_WIDTH, height * MapUtils.MAP_WIDTH, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = combined.createGraphics();
            for (int i = 0; i < currentTiles.length; i++) {
                if (currentTiles[i] != null) {
                    g.drawImage(currentTiles[i], (i % width) * MapUtils.MAP_WIDTH, (i / width) * MapUtils.MAP_WIDTH, null);
                }
            }
            g.dispose();
            byte[] combinedData = MapUtils.toMapPaletteBytes(combined, ditheringType);
            byte[][] colors = new byte[currentTiles.length][];
            for (int i = 0; i < currentTiles.length; i++) {
                byte[] data = new byte[MapUtils.MAP_WIDTH * MapUtils.MAP_WIDTH];
                for (int y = 0; y < MapUtils.MAP_WIDTH; y++) {
                    int offset = ((i / width) * MapUtils.MAP_WIDTH + y) * (width * MapUtils.MAP_WIDTH)
                            + ((i % width) * MapUtils.MAP_WIDTH);
                    System.arraycopy(combinedData, offset, data, y * MapUtils.MAP_WIDTH, MapUtils.MAP_WIDTH);
                }
                colors[i] = data;
            }
            this.cachedColors = colors;
        }
    }

    @Override
    public boolean hasColorCached() {
        return cachedColors != null;
    }

    @Override
    public void unloadColorCache() {
        cachedColors = null;
    }

    @Override
    public BufferedImage getOriginalImage(final int mapId) {
        int index = mapIds.indexOf(mapId);
        if (index < 0 || currentTiles == null || index >= currentTiles.length) {
            return null;
        }
        return currentTiles[index];
    }

    @Override
    public ImageMap deepClone(final String name, final UUID creator) throws Exception {
        BufferedImage[] images;
        synchronized (frameLock) {
            images = new BufferedImage[currentTiles.length];
            for (int i = 0; i < images.length; i++) {
                images[i] = currentTiles[i];
            }
        }
        LiveWallImageMap copy = ((LiveWallImageMapLoader) loader).create(
                new LiveWallImageMapCreateInfo(manager, name, images, null, width, height, ditheringType, creator)).get();
        int i = 0;
        for (Map<String, MapCursor> map : getMapMarkers()) {
            Map<String, MapCursor> newMap = copy.getMapMarkers().get(i++);
            for (Map.Entry<String, MapCursor> entry : map.entrySet()) {
                MapCursor cursor = entry.getValue();
                newMap.put(entry.getKey(), new MapCursor(cursor.getX(), cursor.getY(), cursor.getDirection(),
                        cursor.getType(), cursor.isVisible(), cursor.getCaption()));
            }
        }
        return copy;
    }

    @Override
    public void update(final boolean save) throws Exception {
        reloadColorCache();
        Bukkit.getPluginManager().callEvent(new ImageMapUpdatedEvent(this));
        send(getViewers());
        if (save) {
            save();
        }
    }

    @Override
    public void save(final ImageFrameStorage storage, final boolean saveAsCopy) throws Exception {
        if (imageIndex < 0) {
            throw new IllegalStateException("ImageMap with index < 0 cannot be saved");
        }
        BufferedImage[] tilesCopy;
        synchronized (frameLock) {
            tilesCopy = currentTiles == null ? new BufferedImage[0] : Arrays.copyOf(currentTiles, currentTiles.length);
        }
        JsonObject json = new JsonObject();
        json.addProperty("type", loader.getIdentifier().asString());
        json.addProperty("index", imageIndex);
        json.addProperty("name", name);
        json.addProperty("width", width);
        json.addProperty("height", height);
        if (ditheringType != null) {
            json.addProperty("ditheringType", ditheringType.getName());
        }
        json.addProperty("creator", creator.toString());
        JsonObject accessJson = new JsonObject();
        for (Map.Entry<UUID, ImageMapAccessPermissionType> entry : accessControl.getPermissions().entrySet()) {
            accessJson.addProperty(entry.getKey().toString(), entry.getValue().name());
        }
        json.add("hasAccess", accessJson);
        json.addProperty("creationTime", creationTime);
        JsonArray mapDataJson = new JsonArray();
        List<String> writtenFiles = new ArrayList<>();
        for (int i = 0; i < mapViews.size(); i++) {
            JsonObject dataJson = new JsonObject();
            dataJson.addProperty("mapid", mapIds.get(i));
            dataJson.addProperty("image", i + ".png");
            JsonArray markerArray = new JsonArray();
            for (Map.Entry<String, MapCursor> entry : mapMarkers.get(i).entrySet()) {
                MapCursor marker = entry.getValue();
                JsonObject markerData = new JsonObject();
                markerData.addProperty("name", entry.getKey());
                markerData.addProperty("x", marker.getX());
                markerData.addProperty("y", marker.getY());
                markerData.addProperty("type", marker.getType().name());
                markerData.addProperty("direction", marker.getDirection());
                markerData.addProperty("visible", marker.isVisible());
                markerData.addProperty("caption", marker.getCaption());
                markerArray.add(markerData);
            }
            dataJson.add("markers", markerArray);
            mapDataJson.add(dataJson);
            writtenFiles.add(i + ".png");
        }
        json.add("mapdata", mapDataJson);
        for (int i = 0; i < tilesCopy.length; i++) {
            if (tilesCopy[i] == null) continue;
            LazyMappedBufferedImage img = StandardLazyMappedBufferedImage.fromImage(tilesCopy[i]);
            var source = storage.getSource(imageIndex, i + ".png");
            if (saveAsCopy) {
                img.saveCopy(source);
            } else if (img.canSetSource(source)) {
                img.setSource(source);
            }
        }
        storage.saveImageMapData(imageIndex, json);
    }

    public static final class LiveWallRenderer extends ImageMapRenderer {

        private final LiveWallImageMap parent;

        public LiveWallRenderer(final LiveWallImageMap parent, final int index) {
            super(parent.getManager(), parent, index);
            this.parent = parent;
        }

        @Override
        public MutablePair<byte[], Collection<MapCursor>> renderMap(final MapView mapView, final Player player) {
            byte[] colors;
            byte[][] cached = parent.cachedColors;
            if (cached != null && index < cached.length && cached[index] != null) {
                colors = cached[index];
            } else {
                BufferedImage[] tiles;
                synchronized (parent.frameLock) {
                    tiles = parent.currentTiles;
                }
                if (tiles != null && index < tiles.length && tiles[index] != null) {
                    colors = MapUtils.toMapPaletteBytes(tiles[index], parent.ditheringType);
                } else {
                    colors = null;
                }
            }
            Collection<MapCursor> cursors = parent.getMapMarkers().get(index).values();
            return new MutablePair<>(colors, cursors);
        }
    }
}
