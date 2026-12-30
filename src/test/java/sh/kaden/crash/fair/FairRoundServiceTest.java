package sh.kaden.crash.fair;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FairRoundServiceTest {

    @TempDir
    Path dir;

    private FairRoundService newService() {
        FairRoundService s = new FairRoundService(dir.resolve("fair-state.properties"), dir.resolve("rounds.jsonl"));
        s.init();
        return s;
    }

    @Test
    void committedRoundResumesAcrossRestart() {
        FairRoundService first = newService();
        String commitment = first.beginRound(0.02, -1);
        long nonce = first.currentNonce();
        first.close();

        FairRoundService second = newService();
        assertEquals(commitment, second.beginRound(0.02, -1));
        assertEquals(nonce, second.currentNonce());
        second.close();
    }

    @Test
    void lockedRoundVoidsHonestlyAcrossRestart() {
        FairRoundService first = newService();
        first.beginRound(0.02, -1);
        long locked = first.lockRound("combinedseed", List.of("uuid-a=seed1"), 10000, 2);
        assertTrue(first.hasCrashed(locked));
        if (locked > 100) {
            assertFalse(first.hasCrashed(locked - 1));
        }
        first.close();

        FairRoundService second = newService();
        RoundRecord voided = second.getLastRevealed();
        assertNotNull(voided);
        assertEquals(RoundRecord.STATUS_VOID_REFUNDED, voided.status());
        assertEquals(locked, voided.crashCents());
        assertTrue(voided.verify(), "voided record must still verify");
        assertEquals(voided.nonce() + 1, second.currentNonce());
        second.close();
    }

    @Test
    void fullRoundLifecycleAndLedgerLookup() {
        FairRoundService s = newService();
        s.beginRound(0.02, -1);
        long nonce = s.currentNonce();
        String commitment = s.currentCommitment();
        long crash = s.lockRound("myseed", List.of("uuid-a=myseed"), 25000, 3);
        RoundRecord record = s.revealAndPrepareNext(RoundRecord.STATUS_COMPLETED, 12000, 1);
        assertEquals(nonce, record.nonce());
        assertEquals(commitment, record.commitment());
        assertEquals(crash, record.crashCents());
        assertEquals(25000, record.poolCents());
        assertEquals(12000, record.paidCents());
        assertEquals(3, record.bettorCount());
        assertTrue(record.verify());
        assertEquals(nonce + 1, s.currentNonce());
        assertFalse(commitment.equals(s.currentCommitment()), "next round needs a fresh seed");

        RoundRecord found = s.findRecord(nonce);
        assertNotNull(found);
        assertEquals(record, found);
        s.close();

        // Ledger survives on disk and re-parses identically after restart.
        FairRoundService reopened = newService();
        RoundRecord foundAfterRestart = reopened.findRecord(nonce);
        assertNotNull(foundAfterRestart);
        assertTrue(foundAfterRestart.verify());
        assertEquals(1, reopened.recentRecords(10).size());
        reopened.close();
    }

    @Test
    void roundRecordJsonRoundTrip() {
        RoundRecord r = new RoundRecord(
                77, "ab".repeat(32), "cd".repeat(32), "combined",
                List.of("uuid-a=seed1", "uuid-b=seed2"),
                0.02, -1, 250, RoundRecord.STATUS_COMPLETED,
                10000, 5000, 4, 1, 123456789L);
        RoundRecord parsed = RoundRecord.fromJsonLine(r.toJsonLine());
        assertEquals(r, parsed);
    }
}
