package sh.kaden.crash.wall;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Headless renderer tests: correctness per act + measured perf budgets.
 * Sample frames are written to build/wall-samples for visual inspection.
 */
class WallFrameRendererTest {

    private static final String COMMITMENT = "a".repeat(64);
    private static final long[] HISTORY = {150, 320, 95, 1240, 210, 87, 460};
    private static final long[] SAMPLES = {100, 103, 107, 112, 118, 125, 133, 142, 152, 164, 177, 192, 208, 226, 246, 268, 292, 318, 347, 379, 414, 452, 494, 540, 590, 645, 705};

    private WallSnapshot snapshot(WallSnapshot.Act act) {
        return new WallSnapshot(
                switch (act) {
                    case BETTING -> "PRE_GAME";
                    case FLYING -> "RUNNING";
                    case CRASHED -> "POST_GAME";
                    default -> "NOT_RUNNING";
                },
                act,
                act == WallSnapshot.Act.CRASHED || act == WallSnapshot.Act.FLYING ? 42 : 43,
                COMMITMENT,
                act == WallSnapshot.Act.CRASHED ? "0123456789abcdef".repeat(4) : null,
                act == WallSnapshot.Act.CRASHED ? 723 : 0,
                act == WallSnapshot.Act.BETTING ? 100 : 705,
                act == WallSnapshot.Act.BETTING ? 4 : 0,
                10,
                act == WallSnapshot.Act.BETTING ? 0 : 2600,
                act == WallSnapshot.Act.BETTING ? new long[]{100} : SAMPLES,
                HISTORY,
                7,
                act == WallSnapshot.Act.CRASHED ? 2 : 1,
                85000,
                act == WallSnapshot.Act.CRASHED ? 1_700_000_000_000L : 0,
                1_700_000_000_000L
        );
    }

    private static int distinctSampledColours(final BufferedImage image) {
        Set<Integer> colours = new HashSet<>();
        for (int y = 0; y < image.getHeight(); y += 7) {
            for (int x = 0; x < image.getWidth(); x += 7) {
                colours.add(image.getRGB(x, y));
            }
        }
        return colours.size();
    }

    private static boolean hasRedNearCentre(final BufferedImage image) {
        int cx = image.getWidth() / 2;
        int cy = (int) (image.getHeight() * 0.34);
        for (int y = cy - 60; y < cy + 60; y++) {
            for (int x = cx - 220; x < cx + 220; x++) {
                if (x < 0 || y < 0 || x >= image.getWidth() || y >= image.getHeight()) continue;
                int rgb = image.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                if (r > 160 && g < 110 && b < 110) return true;
            }
        }
        return false;
    }

    @Test
    void rendersAllActsInBothModes() throws Exception {
        String template = WallFrameRenderer.loadDefaultTemplate();
        File outDir = new File("build/wall-samples");
        outDir.mkdirs();
        for (WallFrameRenderer.Mode mode : WallFrameRenderer.Mode.values()) {
            WallFrameRenderer renderer = new WallFrameRenderer(template, 512, 384, mode);
            for (WallSnapshot.Act act : WallSnapshot.Act.values()) {
                long now = act == WallSnapshot.Act.CRASHED ? 1_700_000_000_600L : 1_700_000_000_000L;
                BufferedImage frame = renderer.render(snapshot(act), now);
                assertEquals(512, frame.getWidth());
                assertEquals(384, frame.getHeight());
                int colours = distinctSampledColours(frame);
                assertTrue(colours > 25, mode + "/" + act + " too flat: " + colours + " colours");
                if (act == WallSnapshot.Act.CRASHED) {
                    assertTrue(hasRedNearCentre(frame), mode + " CRASHED frame lacks red crash text near centre");
                }
                ImageIO.write(frame, "png", new File(outDir, mode + "-" + act + ".png"));
            }
        }
    }

    @Test
    void perfBudgetsAtDefaultWallSize() {
        String template = WallFrameRenderer.loadDefaultTemplate();
        // Warm up (Batik class loading, font init).
        WallFrameRenderer warmBg = new WallFrameRenderer(template, 512, 384, WallFrameRenderer.Mode.SVG_BACKGROUND);
        warmBg.render(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L);
        WallFrameRenderer warmFull = new WallFrameRenderer(template, 512, 384, WallFrameRenderer.Mode.SVG_FULL);
        warmFull.render(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L);

        WallFrameRenderer bg = new WallFrameRenderer(template, 512, 384, WallFrameRenderer.Mode.SVG_BACKGROUND);
        bg.render(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L); // build cached background
        long t0 = System.nanoTime();
        int frames = 30;
        for (int i = 0; i < frames; i++) {
            bg.render(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L + i * 250L);
        }
        long bgMs = (System.nanoTime() - t0) / 1_000_000;
        double bgAvg = bgMs / (double) frames;
        System.out.printf("PERF wall SVG_BACKGROUND 512x384: %.1f ms/frame (n=%d, total %d ms)%n", bgAvg, frames, bgMs);

        WallFrameRenderer full = new WallFrameRenderer(template, 512, 384, WallFrameRenderer.Mode.SVG_FULL);
        t0 = System.nanoTime();
        int fullFrames = 10;
        for (int i = 0; i < fullFrames; i++) {
            full.render(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L + i * 250L);
        }
        long fullMs = (System.nanoTime() - t0) / 1_000_000;
        double fullAvg = fullMs / (double) fullFrames;
        System.out.printf("PERF wall SVG_FULL 512x384: %.1f ms/frame (n=%d, total %d ms)%n", fullAvg, fullFrames, fullMs);

        // Budgets at the default 4fps (250ms interval): background mode must
        // be comfortably inside one frame slot; full mode must fit too on
        // this machine, otherwise admins should use SVG_BACKGROUND.
        assertTrue(bgAvg < 120, "SVG_BACKGROUND avg frame " + bgAvg + "ms exceeds 120ms budget");
        assertTrue(fullAvg < 250, "SVG_FULL avg frame " + fullAvg + "ms exceeds 250ms budget");
    }

    @Test
    void appendPipelinePerfBudget() {
        // Production producer path per frame: Java2D render -> bulk pixel read ->
        // per-tile source-pixel compare (unchanged tiles skip palette conversion
        // entirely) -> PaletteMapper for changed tiles -> SegmentFrameStore
        // append (palette-level dedup). Also checks PaletteMapper agreement with
        // Bukkit's MapPalette.imageToBytes (via ImageFrame NEAREST_COLOR).
        // Measured at the default wall size and one step up; budgets guard the
        // generation fps defaults.
        String template = WallFrameRenderer.loadDefaultTemplate();
        for (int[] size : new int[][]{{512, 384}, {768, 576}}) {
            int w = size[0], h = size[1];
            int tilesX = w / 128, tiles = tilesX * (h / 128);
            WallFrameRenderer renderer = new WallFrameRenderer(template, w, h, WallFrameRenderer.Mode.SVG_BACKGROUND);
            PaletteMapper mapper = new PaletteMapper();
            java.util.concurrent.atomic.AtomicInteger ids = new java.util.concurrent.atomic.AtomicInteger(1_000_000);
            SegmentFrameStore store = new SegmentFrameStore(tiles, ids::getAndIncrement, 300);
            int[][] prevTilePixels = new int[tiles][];
            int[] tileScratch = new int[128 * 128];
            byte[][] lastTileColors = null;

            // Warm + palette agreement check on the first frame.
            BufferedImage first = renderer.render(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L);
            byte[] viaBukkit = com.loohp.imageframe.utils.MapUtils.toMapPaletteBytes(
                    first, com.loohp.imageframe.objectholders.DitheringType.NEAREST_COLOR);
            int[] px0 = mapper.scratch(w * h);
            first.getRGB(0, 0, w, h, px0, 0, w);
            byte[] viaMapper = mapper.mapRegion(px0, 0, w, w, h);
            int agree = 0;
            for (int i = 0; i < viaBukkit.length; i++) if (viaBukkit[i] == viaMapper[i]) agree++;
            double agreement = agree / (double) viaBukkit.length;
            System.out.printf("PERF palette agreement %dx%d: %.3f identical indices%n", w, h, agreement);
            assertTrue(agreement > 0.98, "PaletteMapper agreement " + agreement + " below 0.98");

            int frames = 20;
            long t0 = System.nanoTime();
            long changedTotal = 0;
            for (int i = 0; i < frames; i++) {
                BufferedImage frame = renderer.render(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L + i * 83L);
                int[] px = mapper.scratch(w * h);
                frame.getRGB(0, 0, w, h, px, 0, w);
                byte[][] tileColors = new byte[tiles][];
                for (int t = 0; t < tiles; t++) {
                    int ox = (t % tilesX) * 128, oy = (t / tilesX) * 128;
                    for (int y = 0; y < 128; y++) {
                        System.arraycopy(px, (oy + y) * w + ox, tileScratch, y * 128, 128);
                    }
                    if (prevTilePixels[t] != null && java.util.Arrays.equals(prevTilePixels[t], tileScratch)) {
                        tileColors[t] = lastTileColors[t];
                    } else {
                        tileColors[t] = mapper.mapRegion(tileScratch, 0, 128, 128, 128);
                        if (prevTilePixels[t] == null) prevTilePixels[t] = new int[128 * 128];
                        System.arraycopy(tileScratch, 0, prevTilePixels[t], 0, tileScratch.length);
                    }
                }
                SegmentFrameStore.Frame f = store.append(tileColors);
                lastTileColors = f.colors;
                for (boolean c : f.changedTiles) if (c) changedTotal++;
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            double avg = ms / (double) frames;
            System.out.printf("PERF append pipeline %dx%d: %.1f ms/frame (render+bulk+tile-compare+palette+store, n=%d, avg changed tiles %.1f)%n",
                    w, h, avg, frames, changedTotal / (double) frames);
            assertTrue(avg < 40, "append pipeline " + avg + "ms/frame at " + w + "x" + h + " exceeds 40ms budget");
        }
    }

    @Test
    void svgValidationRejectsDoctype() {
        try {
            WallFrameRenderer.rasterizeSvg("<!DOCTYPE svg [<!ENTITY x \"y\">]><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"></svg>", 128, 128);
            throw new AssertionError("DOCTYPE SVG should have been rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("DOCTYPE"), expected.getMessage());
        }
    }
}
