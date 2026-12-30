package sh.kaden.crash.wall;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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

    @Test
    void extremeMultiplierTextFitsCanvas() {
        // Regression: at very large multipliers the counter text overflowed
        // the canvas edges (seen in live capture at 11691x).
        WallSnapshot extreme = new WallSnapshot(
                "RUNNING", WallSnapshot.Act.FLYING, 99, COMMITMENT, null, 0,
                987_654_321L, 0, 10, 9000,
                new long[]{100, 100_000, 10_000_000, 987_654_321L},
                HISTORY, 3, 0, 5000, 0, 1_700_000_000_000L);
        WallFrameRenderer renderer = new WallFrameRenderer(
                WallFrameRenderer.loadDefaultTemplate(), 512, 384, WallFrameRenderer.Mode.SVG_BACKGROUND);
        BufferedImage img = renderer.render(extreme, 1_700_000_000_000L);
        int violations = 0;
        for (int y = (int) (384 * 0.20); y < (int) (384 * 0.36); y++) {
            for (int x = 509; x < 512; x++) { // rightmost columns: yellow counter glyphs must not reach here
                int rgb = img.getRGB(x, y);
                int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
                if (r > 200 && g > 170 && b < 90) violations++;
            }
        }
        assertEquals(0, violations, "extreme multiplier counter text must fit inside the canvas");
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
    void svgValidationRejectsDoctype() throws Exception {
        try {
            com.thelabcorner.svgstream.svg.SvgScene.parse("<!DOCTYPE svg [<!ENTITY x \"y\">]><svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 10 10\"></svg>");
            throw new AssertionError("DOCTYPE SVG should have been rejected");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("DOCTYPE"), expected.getMessage());
        }
    }

    @Test
    void actionButtonRectMatchesFrozenFractions() {
        assertArrayEquals(new int[]{340, 318, 496, 352}, WallFrameRenderer.actionButtonRect(512, 384));
        assertArrayEquals(new int[]{680, 636, 992, 704}, WallFrameRenderer.actionButtonRect(1024, 768));
        int[] tiny = WallFrameRenderer.actionButtonRect(16, 16);
        assertTrue(tiny[2] > tiny[0] && tiny[3] > tiny[1], "tiny frame must still yield a non-empty button rect");
        assertTrue(tiny[0] >= 0 && tiny[1] >= 0 && tiny[2] <= 16 && tiny[3] <= 16);
    }

    @Test
    void bettingFramePaintsActionButtonFill() {
        WallFrameRenderer renderer = new WallFrameRenderer(
                WallFrameRenderer.loadDefaultTemplate(), 512, 384, WallFrameRenderer.Mode.SVG_BACKGROUND);
        BufferedImage img = renderer.render(snapshot(WallSnapshot.Act.BETTING), 1_700_000_000_000L);
        int[] r = WallFrameRenderer.actionButtonRect(512, 384);
        assertEquals(WallFrameRenderer.BUTTON_FILL.getRGB(), img.getRGB(r[0] + 6, r[1] + 6),
                "BETTING frame must paint the action button fill inside its rect");
        String betSvg = renderer.buildFullSvg(snapshot(WallSnapshot.Act.BETTING), 1_700_000_000_000L);
        assertTrue(betSvg.contains("BET $10"), "SVG_FULL BETTING fragment must contain the action button label");
        String flySvg = renderer.buildFullSvg(snapshot(WallSnapshot.Act.FLYING), 1_700_000_000_000L);
        assertTrue(flySvg.contains("CASH OUT"), "SVG_FULL FLYING fragment must contain the action button label");
    }
}
