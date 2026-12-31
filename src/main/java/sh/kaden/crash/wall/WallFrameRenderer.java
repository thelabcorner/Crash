package sh.kaden.crash.wall;

import com.thelabcorner.svgstream.svg.SvgScene;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Point2D;
import java.awt.image.BufferedImage;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * Renders one wall frame from a {@link WallSnapshot}. Crash-side
 * presentation only: SVG rasterization is delegated to the
 * frame-gui library's SvgScene; no Bukkit types here, so it
 * is unit-testable headlessly and measurable.
 *
 * <p>Two modes:</p>
 * <ul>
 *   <li>{@code SVG_BACKGROUND} (default): the SVG template backdrop is
 *       rasterized once per size/template, the dynamic layer (counter,
 *       curve, pills, crash FX) is drawn with Java2D into a reused buffer.</li>
 *   <li>{@code SVG_FULL}: a dynamic SVG fragment is substituted into the
 *       template and the whole frame is rasterized with Batik per frame.</li>
 * </ul>
 *
 * <p>Threading: instances are confined to the single wall render thread.
 * The result is a reused buffer in BACKGROUND mode; callers must not
 * retain it across frames (the live map deep-copies tiles when pushing).</p>
 *
 * <p>Template safety: SVG containing a DOCTYPE, ENTITY declarations, or
 * external hrefs is rejected before rasterization.</p>
 */
public final class WallFrameRenderer {

    public enum Mode { SVG_FULL, SVG_BACKGROUND }

    private static final int VB_W = 512;
    private static final int VB_H = 384;

    /** Fill of the interactive wall action button (BETTING "BET $10" / FLYING "CASH OUT"). */
    public static final Color BUTTON_FILL = new Color(0x16A34A);
    /** Light border of the interactive wall action button. */
    public static final Color BUTTON_BORDER = new Color(0xE5E7EB);
    /** Label colour of the interactive wall action button. */
    public static final Color BUTTON_LABEL = Color.WHITE;

    private final Mode mode;
    private final int widthPx;
    private final int heightPx;
    private volatile String template;
    private SvgScene backdropScene;
    private BufferedImage background;
    private final BufferedImage reuseBuffer;

    public WallFrameRenderer(final String svgTemplate, final int widthPx, final int heightPx, final Mode mode) {
        this.template = svgTemplate;
        this.widthPx = Math.max(128, widthPx);
        this.heightPx = Math.max(128, heightPx);
        this.mode = mode;
        this.reuseBuffer = new BufferedImage(this.widthPx, this.heightPx, BufferedImage.TYPE_INT_ARGB);
    }

    public Mode getMode() {
        return mode;
    }

    public void setTemplate(final String newTemplate) {
        this.template = newTemplate;
        synchronized (this) {
            if (backdropScene != null) {
                backdropScene.close();
                backdropScene = null;
            }
            background = null;
        }
    }

    public synchronized void close() {
        if (backdropScene != null) {
            backdropScene.close();
            backdropScene = null;
            background = null;
        }
    }

    public static String loadDefaultTemplate() {
        try (InputStream in = WallFrameRenderer.class.getResourceAsStream("/wall.svg")) {
            if (in == null) {
                throw new IllegalStateException("bundled wall.svg template missing from classpath");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("failed to load bundled wall.svg", e);
        }
    }

    public synchronized BufferedImage render(final WallSnapshot snapshot, final long nowMs) {
        if (mode == Mode.SVG_FULL) {
            String svg = buildFullSvg(snapshot, nowMs);
            return SvgScene.renderStaticDocument(svg, widthPx, heightPx);
        }
        ensureBackground();
        Graphics2D g = reuseBuffer.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(new Color(0xFF070B1E, true));
            g.fillRect(0, 0, widthPx, heightPx);
            double[] shake = shakeOffsets(snapshot, nowMs);
            // Background stays put (pixel-stable tiles dedup in the producer);
            // only the dynamic layer shakes.
            g.drawImage(background, 0, 0, null);
            g.translate(shake[0], shake[1]);
            drawDynamic(g, snapshot, nowMs, widthPx, heightPx);
        } finally {
            g.dispose();
        }
        return reuseBuffer;
    }

    // ---------------------------------------------------------------- background

    private void ensureBackground() {
        if (background == null) {
            try {
                if (backdropScene == null) {
                    backdropScene = SvgScene.parse(template);
                }
                background = backdropScene.renderStatic(widthPx, heightPx);
            } catch (Exception e) {
                throw new IllegalStateException("failed to rasterize wall SVG backdrop: " + e.getMessage(), e);
            }
        }
    }

    // ---------------------------------------------------------------- shared geometry

    record Rect(double x0, double y0, double x1, double y1) {
    }

    static Rect chartRect(final double w, final double h) {
        return new Rect(w * 0.08, h * 0.52, w * 0.94, h * 0.86);
    }

    /**
     * Pixel rect {@code [x0,y0,x1,y1)} of the shared wall action button, as
     * fractions of the frame: x [0.664, 0.969], y [0.828, 0.917]. The same
     * fractions back the drawn button in both render modes and the library
     * {@code UiButton} hit rect in the Crash adapter, so pixels and clicks agree.
     */
    public static int[] actionButtonRect(final int w, final int h) {
        int width = Math.max(1, w);
        int height = Math.max(1, h);
        int x0 = Math.max(0, Math.min(width - 1, (int) Math.round(width * 0.664)));
        int x1 = Math.max(x0 + 1, Math.min(width, (int) Math.round(width * 0.969)));
        int y0 = Math.max(0, Math.min(height - 1, (int) Math.round(height * 0.828)));
        int y1 = Math.max(y0 + 1, Math.min(height, (int) Math.round(height * 0.917)));
        return new int[]{x0, y0, x1, y1};
    }

    static double[] chartPoint(final long[] samples, final int index, final double w, final double h, final double yMaxMult) {
        Rect c = chartRect(w, h);
        int n = Math.max(1, samples.length - 1);
        double fracX = samples.length <= 1 ? 0 : (double) index / n;
        double mult = samples.length == 0 ? 1.0 : Math.max(1.0, samples[Math.min(index, samples.length - 1)] / 100.0);
        double logFrac = Math.log(mult) / Math.log(Math.max(1.01, yMaxMult));
        logFrac = Math.max(0, Math.min(1, logFrac));
        double x = c.x0() + fracX * (c.x1() - c.x0());
        double y = c.y1() - logFrac * (c.y1() - c.y0());
        return new double[]{x, y};
    }

    static double yMaxFor(final long[] samples, final long currentCents) {
        double max = Math.max(2.0, currentCents / 100.0 * 1.25);
        if (samples != null) {
            for (long s : samples) {
                max = Math.max(max, s / 100.0 * 1.05);
            }
        }
        return max;
    }

    /** Colour ramp: blue (<2x) → green (2x) → purple (4x) → yellow (10x+). */
    static Color colorForMultiplierCents(final long cents) {
        double m = Math.max(1.0, cents / 100.0);
        double t = Math.log(m) / Math.log(10.0); // 0 at 1x, 1 at 10x
        t = Math.max(0, Math.min(1, t));
        Color blue = new Color(0x3B82F6);
        Color green = new Color(0x22C55E);
        Color purple = new Color(0xA855F7);
        Color yellow = new Color(0xFACC15);
        if (t < 0.33) return lerp(blue, green, t / 0.33);
        if (t < 0.66) return lerp(green, purple, (t - 0.33) / 0.33);
        return lerp(purple, yellow, (t - 0.66) / 0.34);
    }

    static Color pillColor(final long cents) {
        if (cents < 200) return new Color(0x3B82F6);
        if (cents < 1000) return new Color(0xA855F7);
        return new Color(0xE11D63);
    }

    static Color lerp(final Color a, final Color b, final double t) {
        int r = (int) Math.round(a.getRed() + (b.getRed() - a.getRed()) * t);
        int g = (int) Math.round(a.getGreen() + (b.getGreen() - a.getGreen()) * t);
        int bl = (int) Math.round(a.getBlue() + (b.getBlue() - a.getBlue()) * t);
        return new Color(r, g, bl);
    }

    static double[] shakeOffsets(final WallSnapshot s, final long nowMs) {
        double amp = 0;
        if (s.act() == WallSnapshot.Act.FLYING) {
            double m = Math.max(1.0, s.multiplierCents() / 100.0);
            amp = Math.min(3.0, Math.log(m) * 0.8);
        } else if (s.act() == WallSnapshot.Act.CRASHED) {
            double elapsed = (nowMs - s.crashAtEpochMs()) / 1000.0;
            double p = clamp01(elapsed / 2.5);
            amp = 9.0 * (1.0 - p) * (1.0 - p);
        }
        if (amp <= 0.01) {
            return new double[]{0, 0};
        }
        double dx = amp * (Math.sin(nowMs * 0.061) + 0.6 * Math.sin(nowMs * 0.017 + 1.7));
        double dy = amp * (Math.cos(nowMs * 0.053 + 0.6) + 0.6 * Math.sin(nowMs * 0.023));
        return new double[]{dx, dy};
    }

    static double clamp01(final double v) {
        return Math.max(0, Math.min(1, v));
    }

    static double rand01(final long seed) {
        long x = seed * 0x9E3779B97F4A7C15L;
        x ^= x >>> 33;
        x *= 0xFF51AFD7ED558CCDL;
        x ^= x >>> 33;
        return (x & 0xFFFFFFL) / (double) 0x1000000L;
    }

    // ---------------------------------------------------------------- Java2D dynamic layer

    private void drawDynamic(final Graphics2D g, final WallSnapshot s, final long nowMs, final int w, final int h) {
        drawHistoryPills(g, s, w, h);
        Rect chart = chartRect(w, h);
        switch (s.act()) {
            case IDLE -> drawIdle(g, s, w, h);
            case BETTING -> drawBetting(g, s, nowMs, w, h, chart);
            case FLYING -> drawFlying(g, s, nowMs, w, h, chart);
            case CRASHED -> drawCrashed(g, s, nowMs, w, h, chart);
            case PAUSED -> {
                drawFlying(g, s, nowMs, w, h, chart);
                fillRectAlpha(g, 0, 0, w, h, new Color(0x05070F), 0.55);
                centredText(g, "PAUSED", w / 2.0, h * 0.42, w * 0.18, new Color(0xFACC15), w * 0.8);
            }
        }
        drawBottomStrip(g, s, w, h);
    }

    private void drawIdle(final Graphics2D g, final WallSnapshot s, final int w, final int h) {
        centredText(g, "CRASH", w / 2.0, h * 0.40, w * 0.17, Color.WHITE, w * 0.8);
        centredText(g, "Not running", w / 2.0, h * 0.52, w * 0.05, new Color(0x93A4C4), w * 0.8);
    }

    private void drawBetting(final Graphics2D g, final WallSnapshot s, final long nowMs, final int w, final int h, final Rect chart) {
        // Vehicle idles at the launchpad with a gentle bob.
        double bob = Math.sin(nowMs / 600.0) * h * 0.006;
        double vx = w * 0.185; // centred on the template launchpad
        double vy = chart.y1() - h * 0.075 + bob;
        drawRocket(g, vx, vy, -Math.PI / 2 + bob * 0.05, h * 0.042, false);
        if (s.countdownSecondsLeft() <= 3 && s.countdownSecondsLeft() > 0) {
            // Ignition sparks near the pad.
            for (int i = 0; i < 10; i++) {
                double r1 = rand01(nowMs / 110 + i * 31L);
                double r2 = rand01(nowMs / 110 + i * 57L + 7);
                double px = vx + (r1 - 0.5) * w * 0.05;
                double py = vy + h * 0.045 + r2 * h * 0.03;
                g.setColor(new Color(0xF59E0B));
                g.fillOval((int) px, (int) py, Math.max(2, w / 160), Math.max(2, w / 160));
            }
        }
        double frac = s.countdownSecondsTotal() > 0
                ? 1.0 - (double) s.countdownSecondsLeft() / s.countdownSecondsTotal() : 0;
        // Countdown number pulses as the deadline approaches.
        double pulse = 1.0 + (s.countdownSecondsLeft() <= 3 ? 0.05 * Math.sin(nowMs / 160.0) : 0.015 * Math.sin(nowMs / 700.0));
        String count = Integer.toString(Math.max(0, s.countdownSecondsLeft()));
        centredText(g, count, w / 2.0, h * 0.34, w * 0.16 * pulse, Color.WHITE, w * 0.7);
        centredText(g, "PLACE YOUR BETS", w / 2.0, h * 0.44, w * 0.045, new Color(0x93A4C4), w * 0.85);
        // Countdown progress bar.
        double barW = w * 0.56;
        double barX = (w - barW) / 2;
        double barY = h * 0.475;
        g.setColor(new Color(0xFFFFFF));
        g.fillRoundRect((int) barX, (int) barY, (int) (barW * clamp01(frac)), Math.max(3, h / 90), 4, 4);
        g.setColor(new Color(0xFFFFFF));
        // (track drawn under by low-alpha outline)
        g.setColor(new Color(0x2A3854));
        // hash line is in the bottom strip
        drawActionButton(g, w, h, "BET $10");
    }

    private void drawFlying(final Graphics2D g, final WallSnapshot s, final long nowMs, final int w, final int h, final Rect chart) {
        drawCurve(g, s, w, h, chart, false);
        // Multiplier counter: pulses/scales and shifts colour with height.
        double m = Math.max(1.0, s.multiplierCents() / 100.0);
        double pulse = 1.0 + 0.03 * Math.sin(nowMs / 190.0) + Math.min(0.10, Math.log(m) * 0.02);
        String text = String.format(Locale.ROOT, "%.2fx", m);
        // soft glow pass
        centredText(g, text, w / 2.0, h * 0.35, w * 0.165 * pulse, new Color(0x3B82F6, true), w * 0.9);
        centredText(g, text, w / 2.0, h * 0.34, w * 0.165 * pulse, colorForMultiplierCents(s.multiplierCents()), w * 0.9);
        drawActionButton(g, w, h, "CASH OUT");
    }

    private void drawActionButton(final Graphics2D g, final int w, final int h, final String label) {
        int[] r = actionButtonRect(w, h);
        int bw = r[2] - r[0];
        int bh = r[3] - r[1];
        int arc = Math.min(18, Math.max(4, bh / 3));
        g.setColor(BUTTON_FILL);
        g.fillRoundRect(r[0], r[1], bw, bh, arc, arc);
        java.awt.Stroke oldStroke = g.getStroke();
        g.setStroke(new BasicStroke(Math.max(1.5f, w / 256f)));
        g.setColor(BUTTON_BORDER);
        g.drawRoundRect(r[0], r[1], bw, bh, arc, arc);
        g.setStroke(oldStroke);
        centredText(g, label, (r[0] + r[2]) / 2.0, (r[1] + r[3]) / 2.0 + bh * 0.14,
                bh * 0.44, BUTTON_LABEL, bw * 0.9);
    }

    private void drawCrashed(final Graphics2D g, final WallSnapshot s, final long nowMs, final int w, final int h, final Rect chart) {
        double elapsedSec = Math.max(0, (nowMs - s.crashAtEpochMs()) / 1000.0);
        double p = clamp01(elapsedSec / 2.5); // Act III window 2.5s (config-clamped 1.4..3.0 in-game)
        drawCurve(g, s, w, h, chart, true);

        double[] tip = s.multiplierSamplesCents().length > 0
                ? chartPoint(s.multiplierSamplesCents(), s.multiplierSamplesCents().length - 1, w, h, yMaxFor(s.multiplierSamplesCents(), s.revealedCrashCents()))
                : new double[]{chart.x0(), chart.y1()};
        tip[0] = Math.min(tip[0], w * 0.90);

        // Red flash (first ~30% of Act III).
        if (p < 0.35) {
            double alpha = 0.38 * (1.0 - p / 0.35);
            // Oversized: drawn in shake-translated coordinates.
            fillRectAlpha(g, -24, -24, w + 48, h + 48, new Color(0xDC2626), alpha);
        }
        // Impact burst at the tip.
        if (p < 0.8) {
            double burst = p / 0.8;
            g.setColor(withAlpha(new Color(0xF97316), (1 - burst) * 0.9));
            int ringR = (int) (burst * w * 0.20);
            g.setStroke(new BasicStroke(Math.max(2f, w / 170f)));
            g.drawOval((int) tip[0] - ringR / 2, (int) tip[1] - ringR / 2, ringR, ringR);
            g.setColor(withAlpha(new Color(0xFACC15), (1 - burst) * 0.9));
            for (int i = 0; i < 12; i++) {
                double a = i * 2.399963; // golden-angle spread, deterministic
                double len = w * 0.05 * (1 - burst * 0.5) * (0.6 + rand01(i * 17L + 3) * 0.7);
                int x2 = (int) (tip[0] + Math.cos(a) * len);
                int y2 = (int) (tip[1] + Math.sin(a) * len);
                g.drawLine((int) tip[0], (int) tip[1], x2, y2);
            }
        }
        // Frozen counter in red with a punch-in overshoot.
        double overshoot = 1.0 + 0.18 * Math.exp(-elapsedSec * 4.0) * Math.cos(elapsedSec * 9.0);
        String text = "CRASHED @ " + String.format(Locale.ROOT, "%.2fx", s.revealedCrashCents() / 100.0);
        centredText(g, text, w / 2.0, h * 0.34, Math.min(w * 0.115 * overshoot, w * 0.115 * 1.12), new Color(0xEF4444), w * 0.92);
        // Hold-state dimension + reveal info.
        if (p > 0.3) {
            fillRectAlpha(g, 0, 0, w, h, new Color(0x05070F), 0.28 * Math.min(1, (p - 0.3) / 0.4));
        }
        if (s.revealedServerSeed() != null) {
            String seedShort = shortOf(s.revealedServerSeed());
            centredText(g, "seed " + seedShort + "  ·  /crash verify " + s.nonce(), w / 2.0, h * 0.465,
                    w * 0.036, new Color(0xC7D2FE), w * 0.9);
        }
    }

    private void drawCurve(final Graphics2D g, final WallSnapshot s, final int w, final int h, final Rect chart, final boolean crashed) {
        long[] samples = s.multiplierSamplesCents();
        if (samples == null || samples.length == 0) {
            return;
        }
        double yMax = yMaxFor(samples, crashed ? s.revealedCrashCents() : s.multiplierCents());
        int n = samples.length;
        double[][] pts = new double[n][];
        for (int i = 0; i < n; i++) {
            pts[i] = chartPoint(samples, i, w, h, yMax);
        }
        // Area fill.
        java.awt.Polygon area = new java.awt.Polygon();
        for (double[] p : pts) {
            area.addPoint((int) p[0], (int) p[1]);
        }
        area.addPoint((int) pts[n - 1][0], (int) chart.y1());
        area.addPoint((int) pts[0][0], (int) chart.y1());
        g.setColor(new Color(0xFFFFFF));
        // (alpha applied via composite below)
        java.awt.Composite old = g.getComposite();
        g.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, 0.07f));
        g.fillPolygon(area);
        g.setComposite(old);

        float width = Math.max(2.5f, w / 150f);
        g.setStroke(new BasicStroke(width, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
        for (int i = 1; i < n; i++) {
            long cents = samples[i];
            g.setColor(crashed ? new Color(0xEF4444) : colorForMultiplierCents(cents));
            g.drawLine((int) pts[i - 1][0], (int) pts[i - 1][1], (int) pts[i][0], (int) pts[i][1]);
        }
        double[] tip = pts[n - 1];
        if (!crashed) {
            // Contrail particles behind the tip (deterministic positions).
            for (int i = 0; i < 14; i++) {
                int idx = Math.max(0, n - 1 - i * 2);
                double[] p = pts[idx];
                double jitter = (rand01(i * 91L + idx) - 0.5) * h * 0.02;
                g.setColor(withAlpha(Color.WHITE, Math.max(0.08, 0.55 - i * 0.035)));
                int sz = Math.max(2, w / 140 - i / 4);
                g.fillOval((int) (p[0] + jitter), (int) (p[1] + jitter * 0.5), sz, sz);
            }
            double angle = -Math.PI / 2;
            if (n > 1) {
                double dx = pts[n - 1][0] - pts[n - 2][0];
                double dy = pts[n - 1][1] - pts[n - 2][1];
                if (dx != 0 || dy != 0) {
                    angle = Math.atan2(dy, dx);
                }
            }
            drawRocket(g, tip[0], tip[1], angle, Math.max(9, h * 0.034), false);
        }
    }

    private void drawRocket(final Graphics2D g, final double x, final double y, final double angleRad, final double size, final boolean crashed) {
        java.awt.geom.AffineTransform old = g.getTransform();
        g.translate(x, y);
        g.rotate(angleRad + Math.PI / 2); // rocket drawn pointing up at angle 0
        double s = size;
        java.awt.Polygon body = new java.awt.Polygon();
        body.addPoint(0, (int) (-s * 1.5));
        body.addPoint((int) (s * 0.55), (int) (-s * 0.4));
        body.addPoint((int) (s * 0.55), (int) (s * 0.9));
        body.addPoint((int) (-s * 0.55), (int) (s * 0.9));
        body.addPoint((int) (-s * 0.55), (int) (-s * 0.4));
        g.setColor(crashed ? new Color(0x7F1D1D) : Color.WHITE);
        g.fillPolygon(body);
        // Nose + window.
        g.setColor(new Color(0xEF4444));
        java.awt.Polygon nose = new java.awt.Polygon();
        nose.addPoint(0, (int) (-s * 1.5));
        nose.addPoint((int) (s * 0.55), (int) (-s * 0.4));
        nose.addPoint((int) (-s * 0.55), (int) (-s * 0.4));
        g.fillPolygon(nose);
        g.setColor(new Color(0x38BDF8));
        g.fillOval((int) (-s * 0.28), (int) (-s * 0.55), (int) (s * 0.56), (int) (s * 0.56));
        // Fins.
        g.setColor(new Color(0xEF4444));
        java.awt.Polygon finL = new java.awt.Polygon();
        finL.addPoint((int) (-s * 0.55), (int) (s * 0.35));
        finL.addPoint((int) (-s * 1.15), (int) (s * 1.15));
        finL.addPoint((int) (-s * 0.55), (int) (s * 0.95));
        g.fillPolygon(finL);
        java.awt.Polygon finR = new java.awt.Polygon();
        finR.addPoint((int) (s * 0.55), (int) (s * 0.35));
        finR.addPoint((int) (s * 1.15), (int) (s * 1.15));
        finR.addPoint((int) (s * 0.55), (int) (s * 0.95));
        g.fillPolygon(finR);
        g.setTransform(old);
    }

    private void drawHistoryPills(final Graphics2D g, final WallSnapshot s, final int w, final int h) {
        long[] history = s.historyCents() == null ? new long[0] : s.historyCents();
        if (history.length == 0) {
            return;
        }
        int count = Math.min(10, history.length);
        long[] tail = new long[count];
        System.arraycopy(history, history.length - count, tail, 0, count);
        double gap = w * 0.012;
        double totalW = w * 0.92;
        double pillW = (totalW - gap * (count - 1)) / count;
        double pillH = h * 0.062;
        double x = (w - totalW) / 2;
        double y = h * 0.028;
        int fontPx = Math.max(9, (int) (pillH * 0.52));
        for (int i = 0; i < count; i++) {
            g.setColor(pillColor(tail[i]));
            g.fillRoundRect((int) x, (int) y, (int) pillW, (int) pillH, (int) pillH / 2, (int) pillH / 2);
            String text = String.format(Locale.ROOT, "%.2fx", tail[i] / 100.0);
            drawTextFit(g, text, x + pillW / 2, y + pillH / 2, fontPx, Color.WHITE, pillW * 0.92, true);
            x += pillW + gap;
        }
    }

    private void drawBottomStrip(final Graphics2D g, final WallSnapshot s, final int w, final int h) {
        double y = h * 0.945;
        int fontPx = Math.max(10, (int) (h * 0.038));
        String left = s.bettorCount() + " bettors · pool $" + String.format(Locale.ROOT, "%.0f", s.poolCents() / 100.0)
                + (s.cashedCount() > 0 ? " · " + s.cashedCount() + " cashed" : "");
        drawTextLeft(g, left, w * 0.05, y, fontPx, new Color(0xC7D2FE));
        String right;
        if (s.act() == WallSnapshot.Act.CRASHED) {
            right = "verify #" + s.nonce();
        } else {
            right = "#" + s.nonce() + (s.commitment() != null ? " · " + shortOf(s.commitment()) : "");
        }
        drawTextRight(g, right, w * 0.95, y, fontPx, new Color(0x93A4C4));
    }

    // ---------------------------------------------------------------- SVG_FULL

    String buildFullSvg(final WallSnapshot s, final long nowMs) {
        String dynamic = buildDynamicSvg(s, nowMs);
        String svg = template;
        if (svg.contains("<!--DYNAMIC_SVG-->")) {
            svg = svg.replace("<!--DYNAMIC_SVG-->", dynamic);
        } else if (svg.contains("</svg>")) {
            int idx = svg.lastIndexOf("</svg>");
            svg = svg.substring(0, idx) + dynamic + svg.substring(idx);
        }
        return svg;
    }

    private String buildDynamicSvg(final WallSnapshot s, final long nowMs) {
        double w = VB_W, h = VB_H;
        StringBuilder b = new StringBuilder(2048);
        // History pills.
        long[] history = s.historyCents() == null ? new long[0] : s.historyCents();
        int count = Math.min(10, history.length);
        if (count > 0) {
            double gap = w * 0.012;
            double totalW = w * 0.92;
            double pillW = (totalW - gap * (count - 1)) / count;
            double pillH = h * 0.062;
            double x = (w - totalW) / 2;
            double y = h * 0.028;
            for (int i = history.length - count; i < history.length; i++) {
                String col = hex(pillColor(history[i]));
                String text = String.format(Locale.ROOT, "%.2fx", history[i] / 100.0);
                b.append("<rect x=\"").append(fmt(x)).append("\" y=\"").append(fmt(y))
                        .append("\" width=\"").append(fmt(pillW)).append("\" height=\"").append(fmt(pillH))
                        .append("\" rx=\"").append(fmt(pillH / 2)).append("\" fill=\"").append(col).append("\"/>");
                b.append("<text x=\"").append(fmt(x + pillW / 2)).append("\" y=\"").append(fmt(y + pillH * 0.68))
                        .append("\" font-family=\"SansSerif\" font-size=\"").append(fmt(pillH * 0.5))
                        .append("\" font-weight=\"bold\" fill=\"#FFFFFF\" text-anchor=\"middle\">").append(text).append("</text>");
                x += pillW + gap;
            }
        }
        Rect chart = chartRect(w, h);
        switch (s.act()) {
            case IDLE -> {
                b.append(bigText(w / 2, h * 0.40, w * 0.17, "#FFFFFF", "CRASH"));
                b.append(bigText(w / 2, h * 0.52, w * 0.05, "#93A4C4", "Not running"));
            }
            case BETTING -> {
                double frac = s.countdownSecondsTotal() > 0 ? 1.0 - (double) s.countdownSecondsLeft() / s.countdownSecondsTotal() : 0;
                b.append(bigText(w / 2, h * 0.34, w * 0.16, "#FFFFFF", Integer.toString(Math.max(0, s.countdownSecondsLeft()))));
                b.append(bigText(w / 2, h * 0.44, w * 0.045, "#93A4C4", "PLACE YOUR BETS"));
                double barW = w * 0.56;
                b.append("<rect x=\"").append(fmt((w - barW) / 2)).append("\" y=\"").append(fmt(h * 0.475))
                        .append("\" width=\"").append(fmt(barW * clamp01(frac))).append("\" height=\"").append(fmt(Math.max(3, h / 90)))
                        .append("\" rx=\"2\" fill=\"#FFFFFF\"/>");
            }
            case FLYING -> {
                b.append(curveSvg(s, chart, false));
                String text = String.format(Locale.ROOT, "%.2fx", s.multiplierCents() / 100.0);
                b.append(bigText(w / 2, h * 0.34, w * 0.165, hex(colorForMultiplierCents(s.multiplierCents())), text));
            }
            case CRASHED -> {
                b.append(curveSvg(s, chart, true));
                String text = "CRASHED @ " + String.format(Locale.ROOT, "%.2fx", s.revealedCrashCents() / 100.0);
                b.append(bigText(w / 2, h * 0.34, w * 0.11, "#EF4444", text));
                if (s.revealedServerSeed() != null) {
                    b.append(bigText(w / 2, h * 0.465, w * 0.036, "#C7D2FE",
                            "seed " + shortOf(s.revealedServerSeed()) + " · /crash verify " + s.nonce()));
                }
            }
            case PAUSED -> {
                b.append(curveSvg(s, chart, false));
                b.append("<rect x=\"0\" y=\"0\" width=\"512\" height=\"384\" fill=\"#05070F\" opacity=\"0.55\"/>");
                b.append(bigText(w / 2, h * 0.42, w * 0.18, "#FACC15", "PAUSED"));
            }
        }
        if (s.act() == WallSnapshot.Act.BETTING) {
            b.append(actionButtonSvg("BET $10"));
        } else if (s.act() == WallSnapshot.Act.FLYING) {
            b.append(actionButtonSvg("CASH OUT"));
        }
        String left = s.bettorCount() + " bettors · pool $" + String.format(Locale.ROOT, "%.0f", s.poolCents() / 100.0);
        b.append("<text x=\"").append(fmt(w * 0.05)).append("\" y=\"").append(fmt(h * 0.945))
                .append("\" font-family=\"SansSerif\" font-size=\"").append(fmt(h * 0.038))
                .append("\" fill=\"#C7D2FE\">").append(left).append("</text>");
        String right = s.act() == WallSnapshot.Act.CRASHED ? "verify #" + s.nonce()
                : "#" + s.nonce() + (s.commitment() != null ? " · " + shortOf(s.commitment()) : "");
        b.append("<text x=\"").append(fmt(w * 0.95)).append("\" y=\"").append(fmt(h * 0.945))
                .append("\" font-family=\"SansSerif\" font-size=\"").append(fmt(h * 0.038))
                .append("\" fill=\"#93A4C4\" text-anchor=\"end\">").append(right).append("</text>");
        return b.toString();
    }

    private String curveSvg(final WallSnapshot s, final Rect chart, final boolean crashed) {
        long[] samples = s.multiplierSamplesCents();
        if (samples == null || samples.length == 0) {
            return "";
        }
        double yMax = yMaxFor(samples, crashed ? s.revealedCrashCents() : s.multiplierCents());
        StringBuilder pts = new StringBuilder();
        for (int i = 0; i < samples.length; i++) {
            double[] p = chartPoint(samples, i, VB_W, VB_H, yMax);
            if (i > 0) pts.append(' ');
            pts.append(fmt(p[0])).append(',').append(fmt(p[1]));
        }
        String stroke = crashed ? "#EF4444" : "url(#curveGrad)";
        StringBuilder out = new StringBuilder("<polyline points=\"").append(pts)
                .append("\" fill=\"none\" stroke=\"").append(stroke)
                .append("\" stroke-width=\"4\" stroke-linecap=\"round\" stroke-linejoin=\"round\"/>");
        if (!crashed && samples.length > 0) {
            double[] tip = chartPoint(samples, samples.length - 1, VB_W, VB_H, yMax);
            double angleDeg = -90;
            if (samples.length > 1) {
                double[] prev = chartPoint(samples, samples.length - 2, VB_W, VB_H, yMax);
                angleDeg = Math.toDegrees(Math.atan2(tip[1] - prev[1], tip[0] - prev[0])) + 90;
            }
            out.append("<g transform=\"translate(").append(fmt(tip[0])).append(',').append(fmt(tip[1]))
                    .append(") rotate(").append(fmt(angleDeg)).append(")\">")
                    .append("<polygon points=\"0,-21 8,-6 8,13 -8,13 -8,-6\" fill=\"#FFFFFF\"/>")
                    .append("<polygon points=\"0,-21 8,-6 -8,-6\" fill=\"#EF4444\"/>")
                    .append("<circle cx=\"0\" cy=\"-2\" r=\"3.5\" fill=\"#38BDF8\"/>")
                    .append("<polygon points=\"-8,5 -16,16 -8,13\" fill=\"#EF4444\"/>")
                    .append("<polygon points=\"8,5 16,16 8,13\" fill=\"#EF4444\"/>")
                    .append("</g>");
        }
        return out.toString();
    }

    private static String actionButtonSvg(final String label) {
        int[] r = actionButtonRect(VB_W, VB_H);
        int bw = r[2] - r[0];
        int bh = r[3] - r[1];
        int arc = Math.min(18, Math.max(4, bh / 3));
        double cx = (r[0] + r[2]) / 2.0;
        double cy = (r[1] + r[3]) / 2.0;
        return "<rect x=\"" + fmt(r[0]) + "\" y=\"" + fmt(r[1])
                + "\" width=\"" + fmt(bw) + "\" height=\"" + fmt(bh)
                + "\" rx=\"" + fmt(arc) + "\" fill=\"" + hex(BUTTON_FILL)
                + "\" stroke=\"" + hex(BUTTON_BORDER) + "\" stroke-width=\"2\"/>"
                + bigText(cx, cy + bh * 0.14, bh * 0.44, hex(BUTTON_LABEL), label);
    }

    private static String bigText(final double x, final double y, final double size, final String fill, final String text) {
        return "<text x=\"" + fmt(x) + "\" y=\"" + fmt(y) + "\" font-family=\"SansSerif\" font-size=\"" + fmt(size)
                + "\" font-weight=\"bold\" fill=\"" + fill + "\" text-anchor=\"middle\">" + escapeXml(text) + "</text>";
    }

    // ---------------------------------------------------------------- text helpers

    private final java.util.HashMap<Integer, Font> fontCache = new java.util.HashMap<>();
    private final java.util.HashMap<String, Integer> textWidthCache = new java.util.HashMap<>();

    private Font boldFont(final int px) {
        return fontCache.computeIfAbsent(px, p -> new Font("SansSerif", Font.BOLD, p));
    }

    private int textWidth(final Graphics2D g, final Font font, final String text) {
        String key = font.getSize2D() + "|" + text;
        Integer cached = textWidthCache.get(key);
        if (cached != null) return cached;
        int w = g.getFontMetrics(font).stringWidth(text);
        if (textWidthCache.size() > 1024) textWidthCache.clear();
        textWidthCache.put(key, w);
        return w;
    }

    private void centredText(final Graphics2D g, final String text, final double cx, final double baselineY,
                             final double targetPx, final Color color, final double maxWidth) {
        drawTextFit(g, text, cx, baselineY, Math.max(9, (int) targetPx), color, maxWidth, true);
    }

    private void drawTextFit(final Graphics2D g, final String text, final double cx, final double baselineY,
                             final int fontPx, final Color color, final double maxWidth, final boolean centred) {
        Font font = boldFont(fontPx);
        int px = fontPx;
        while (px > 9 && textWidth(g, font, text) > maxWidth) {
            px -= 2;
            font = font.deriveFont((float) px);
        }
        // Float-scale finish for very long strings (extreme multipliers):
        // int steps can still leave the text wider than maxWidth.
        int twNow = textWidth(g, font, text);
        if (twNow > maxWidth && twNow > 0) {
            font = font.deriveFont((float) px * (float) (maxWidth / twNow) * 0.98f);
        }
        g.setFont(font);
        g.setColor(color);
        int tw = textWidth(g, font, text);
        int x = centred ? (int) Math.round(cx - tw / 2.0) : (int) Math.round(cx);
        g.drawString(text, x, (int) Math.round(baselineY));
    }

    private void drawTextLeft(final Graphics2D g, final String text, final double x, final double baselineY, final int fontPx, final Color color) {
        Font font = boldFont(fontPx);
        g.setFont(font);
        g.setColor(color);
        g.drawString(text, (int) x, (int) baselineY);
    }

    private void drawTextRight(final Graphics2D g, final String text, final double x, final double baselineY, final int fontPx, final Color color) {
        Font font = boldFont(fontPx);
        g.setFont(font);
        g.setColor(color);
        g.drawString(text, (int) Math.round(x - textWidth(g, font, text)), (int) baselineY);
    }

    private static void fillRectAlpha(final Graphics2D g, final int x, final int y, final int w, final int h, final Color color, final double alpha) {
        java.awt.Composite old = g.getComposite();
        g.setComposite(java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, (float) clamp01(alpha)));
        g.setColor(color);
        g.fillRect(x, y, w, h);
        g.setComposite(old);
    }

    static Color withAlpha(final Color c, final double alpha) {
        return new Color(c.getRed(), c.getGreen(), c.getBlue(), (int) Math.round(255 * clamp01(alpha)));
    }

    static String shortOf(final String s) {
        if (s == null) return "";
        return s.length() <= 18 ? s : s.substring(0, 18) + "…";
    }

    static String hex(final Color c) {
        return String.format(Locale.ROOT, "#%02X%02X%02X", c.getRed(), c.getGreen(), c.getBlue());
    }

    static String fmt(final double v) {
        return String.format(Locale.ROOT, "%.1f", v);
    }

    static String escapeXml(final String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
