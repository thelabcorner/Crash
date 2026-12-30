package sh.kaden.crash.fair;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Empirical distribution + derivation perf budget.
 * Law under test: P(crash &gt;= x) = (1 - edge) / x, RTP = 1 - edge.
 * Tolerances are &gt;6 binomial standard deviations at n=1,000,000, so a
 * failure indicates a formula/implementation error, not sampling noise.
 */
class DistributionAndPerfTest {

    @Test
    @Timeout(value = 180, unit = TimeUnit.SECONDS)
    void distributionMatchesTheoryAt98Rtp() {
        String server = "0123456789abcdef".repeat(4);
        int n = 1_000_000;
        long ge2 = 0, ge10 = 0, instant = 0;
        long payoutAt2Cents = 0; // cash out at 2.00x: profit multiplier 2 on 100c stake
        long t0 = System.nanoTime();
        for (int nonce = 1; nonce <= n; nonce++) {
            long cents = FairCrash.derive(server, "crash", nonce, 0.02, -1).crashCents();
            if (cents >= 200) { ge2++; payoutAt2Cents += 200; }
            if (cents >= 1000) { ge10++; }
            if (cents == 100) { instant++; }
        }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        double p2 = ge2 / (double) n;
        double p10 = ge10 / (double) n;
        double pInstant = instant / (double) n;
        double rtpAt2 = payoutAt2Cents / (double) n / 100.0;
        System.out.printf("PERF derivation: %d HMAC derivations in %d ms (%.0f ns each)%n", n, elapsedMs, elapsedMs * 1e6 / n);
        System.out.printf("DIST edge=0.02 n=%d P(>=2)=%.4f (theory .4900) P(>=10)=%.4f (.0980) P(=1.00)=%.4f (~.0297) RTP@2=%.4f (.9800)%n",
                n, p2, p10, pInstant, rtpAt2);

        assertTrue(Math.abs(p2 - 0.49) < 0.004, "P(>=2)=" + p2);
        assertTrue(Math.abs(p10 - 0.098) < 0.003, "P(>=10)=" + p10);
        assertTrue(Math.abs(pInstant - 0.029703) < 0.002, "P(=1.00)=" + pInstant);
        assertTrue(Math.abs(rtpAt2 - 0.98) < 0.008, "RTP@2=" + rtpAt2);
    }

    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    void derivationPerfBudget() {
        // Budget: derivation is once-per-round in production, so this is a
        // generous ceiling guarding against accidental hot-loop usage.
        String server = "0123456789abcdef".repeat(4);
        int n = 200_000;
        // Warm up JIT.
        long sink = 0;
        for (int i = 0; i < 10_000; i++) {
            sink += FairCrash.derive(server, "crash", i, 0.02, -1).crashCents();
        }
        long t0 = System.nanoTime();
        for (int i = 0; i < n; i++) {
            sink += FairCrash.derive(server, "crash", i, 0.02, -1).crashCents();
        }
        long elapsedMs = (System.nanoTime() - t0) / 1_000_000;
        System.out.printf("PERF derivation budget: %d derivations in %d ms (%.0f ns each), sink=%d%n",
                n, elapsedMs, elapsedMs * 1e6 / n, sink);
        assertTrue(elapsedMs < 5000, "200k derivations took " + elapsedMs + "ms (budget 5000ms)");
    }
}
