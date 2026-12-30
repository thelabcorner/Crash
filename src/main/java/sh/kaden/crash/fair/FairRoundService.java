package sh.kaden.crash.fair;

import java.io.BufferedWriter;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Properties;

/**
 * Owns the commit/reveal lifecycle and its persistence.
 *
 * <p>Performance contract: crypto and filesystem writes happen only on
 * round transitions (begin / lock / reveal), never per bet and never per
 * tick. The ledger is append-only with one flush per settled round; the
 * small state file is rewritten atomically on transitions only.</p>
 *
 * <p>Restart semantics: a COMMITTED round (betting phase interrupted) is
 * resumed with the same seed/commitment/nonce — nothing was locked yet.
 * A LOCKED round interrupted mid-flight is settled as
 * {@link RoundRecord#STATUS_VOID_REFUNDED} on startup: the bets were
 * refunded by the game layer, the seed is revealed, and the record shows
 * exactly what the (unplayed) crash point would have been.</p>
 */
public final class FairRoundService implements AutoCloseable {

    public enum Phase { COMMITTED, LOCKED }

    private final Path stateFile;
    private final Path ledgerFile;
    private final SecureRandom random = new SecureRandom();
    private final Deque<RoundRecord> recent = new ArrayDeque<>();

    private BufferedWriter ledgerWriter;
    private long nextNonce = 1;
    private Phase phase;
    private long nonce;
    private String serverSeed;
    private String commitment;
    private double edge;
    private long maxCapCents;
    private String lockedClientSeed;
    private List<String> lockedContributors = List.of();
    private long lockedCrashCents = -1;
    private long lockedPoolCents;
    private int lockedBettorCount;
    private RoundRecord lastRevealed;

    public FairRoundService(final Path stateFile, final Path ledgerFile) {
        this.stateFile = stateFile;
        this.ledgerFile = ledgerFile;
    }

    /** Loads persisted state. Call once at plugin enable, before any round. */
    public synchronized void init() {
        try {
            if (stateFile.getParent() != null) {
                Files.createDirectories(stateFile.getParent());
            }
            ledgerWriter = Files.newBufferedWriter(ledgerFile, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            loadRecentTail(50);
            if (Files.exists(stateFile)) {
                Properties p = new Properties();
                try (var in = Files.newInputStream(stateFile)) {
                    p.load(in);
                }
                nextNonce = Long.parseLong(p.getProperty("nextNonce", "1"));
                String storedPhase = p.getProperty("phase", "");
                if (Phase.COMMITTED.name().equals(storedPhase) || Phase.LOCKED.name().equals(storedPhase)) {
                    nonce = Long.parseLong(p.getProperty("nonce"));
                    serverSeed = p.getProperty("serverSeed");
                    commitment = p.getProperty("commitment");
                    edge = Double.parseDouble(p.getProperty("edge", "0.02"));
                    maxCapCents = Long.parseLong(p.getProperty("maxCapCents", "-1"));
                    if (Phase.LOCKED.name().equals(storedPhase)) {
                        lockedClientSeed = p.getProperty("clientSeed", "");
                        lockedContributors = splitContributors(p.getProperty("contributors", ""));
                        lockedCrashCents = Long.parseLong(p.getProperty("crashCents", "-1"));
                        lockedPoolCents = Long.parseLong(p.getProperty("poolCents", "0"));
                        lockedBettorCount = Integer.parseInt(p.getProperty("bettorCount", "0"));
                        // Interrupted locked round: settle as voided/refunded.
                        RoundRecord voided = settleLocked(RoundRecord.STATUS_VOID_REFUNDED, 0, 0);
                        clearCurrent();
                        prepareNextInternal(voided.edge(), voided.maxCapCents());
                        persistState();
                        // settleLocked already appended + set lastRevealed before prepareNext.
                        lastRevealed = voided;
                        return;
                    }
                    phase = Phase.COMMITTED;
                    lastRevealed = recent.peekLast();
                    return;
                }
            }
            prepareNextInternal(0.02, -1);
            persistState();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to initialise fairness persistence", e);
        }
    }

    /**
     * Ensures a COMMITTED round exists for the next betting phase and
     * returns its commitment. If a committed round already exists (resume
     * after restart, or right after a reveal prepared one) it is reused.
     */
    public synchronized String beginRound(final double edge, final long maxCapCents) {
        if (phase == Phase.COMMITTED) {
            // The commitment depends only on the seed, so refreshing the
            // economic parameters for a not-yet-locked round is safe and
            // makes config changes take effect from the next betting phase.
            this.edge = edge;
            this.maxCapCents = maxCapCents;
            persistStateUnchecked();
            return commitment;
        }
        if (phase == Phase.LOCKED) {
            throw new IllegalStateException("cannot begin a round while one is locked");
        }
        prepareNextInternal(edge, maxCapCents);
        persistStateUnchecked();
        return commitment;
    }

    public synchronized long currentNonce() {
        return nonce;
    }

    public synchronized String currentCommitment() {
        return commitment;
    }

    public synchronized boolean hasCurrentRound() {
        return phase != null;
    }

    public synchronized boolean isLocked() {
        return phase == Phase.LOCKED;
    }

    public synchronized RoundRecord getLastRevealed() {
        return lastRevealed;
    }

    public synchronized long getLastRevealedNonce() {
        return lastRevealed != null ? lastRevealed.nonce() : Math.max(0, nonce - 1);
    }

    public synchronized List<RoundRecord> recentRecords(final int limit) {
        List<RoundRecord> all = new ArrayList<>(recent);
        if (all.size() <= limit) {
            return all;
        }
        return new ArrayList<>(all.subList(all.size() - limit, all.size()));
    }

    /** Finds a settled round by nonce via a fresh ledger scan (command path only, never per tick). */
    public synchronized RoundRecord findRecord(final long targetNonce) {
        for (RoundRecord r : recent) {
            if (r.nonce() == targetNonce) return r;
        }
        try {
            if (Files.exists(ledgerFile)) {
                for (String line : Files.readAllLines(ledgerFile, StandardCharsets.UTF_8)) {
                    if (line.isBlank()) continue;
                    // Cheap pre-filter before parsing.
                    if (!line.contains("\"nonce\":" + targetNonce + ",")) continue;
                    RoundRecord r = RoundRecord.fromJsonLine(line);
                    if (r.nonce() == targetNonce) return r;
                }
            }
        } catch (IOException e) {
            throw new IllegalStateException("Failed to read round ledger", e);
        }
        return null;
    }

    public synchronized RoundRecord lastRecord() {
        return recent.peekLast();
    }

    /**
     * Locks the round: combines contributor seeds, derives the crash point
     * (fixed from this moment, server-internal), persists LOCKED state.
     * Called exactly once per round, at the end of betting.
     */
    public synchronized long lockRound(final String clientSeed, final List<String> contributors, final long poolCents, final int bettorCount) {
        if (phase != Phase.COMMITTED) {
            throw new IllegalStateException("lockRound requires a COMMITTED round");
        }
        FairCrash.Derivation d = FairCrash.derive(serverSeed, clientSeed, nonce, edge, maxCapCents);
        lockedClientSeed = clientSeed;
        lockedContributors = List.copyOf(contributors);
        lockedCrashCents = d.crashCents();
        lockedPoolCents = poolCents;
        lockedBettorCount = bettorCount;
        phase = Phase.LOCKED;
        persistStateUnchecked();
        return d.crashCents();
    }

    /** True once the climbing multiplier (cents) has reached the locked crash point. */
    public synchronized boolean hasCrashed(final long currentCents) {
        return phase == Phase.LOCKED && lockedCrashCents >= 0 && currentCents >= lockedCrashCents;
    }

    /** The locked crash point. Server-internal: only read at/after the crash moment. */
    public synchronized long lockedCrashCents() {
        return lockedCrashCents;
    }

    /**
     * Reveals the seed, appends the ledger record, prepares the next
     * round's commitment, and persists. Returns the settled record.
     */
    public synchronized RoundRecord revealAndPrepareNext(final String status, final long paidCents, final int cashedCount) {
        if (phase != Phase.LOCKED) {
            throw new IllegalStateException("reveal requires a LOCKED round");
        }
        double usedEdge = edge;
        long usedCap = maxCapCents;
        RoundRecord record = settleLocked(status, paidCents, cashedCount);
        clearCurrent();
        prepareNextInternal(usedEdge, usedCap);
        persistStateUnchecked();
        lastRevealed = record;
        return record;
    }

    private RoundRecord settleLocked(final String status, final long paidCents, final int cashedCount) {
        int bettors = lockedBettorCount;
        RoundRecord record = new RoundRecord(
                nonce, commitment, serverSeed, lockedClientSeed, lockedContributors,
                edge, maxCapCents, lockedCrashCents, status,
                lockedPoolCents, paidCents, bettors, cashedCount,
                System.currentTimeMillis());
        appendLedger(record);
        recent.addLast(record);
        while (recent.size() > 100) {
            recent.pollFirst();
        }
        lastRevealed = record;
        return record;
    }

    private void clearCurrent() {
        phase = null;
        serverSeed = null;
        commitment = null;
        lockedClientSeed = null;
        lockedContributors = List.of();
        lockedCrashCents = -1;
        lockedPoolCents = 0;
        lockedBettorCount = 0;
    }

    private void prepareNextInternal(final double newEdge, final long newMaxCapCents) {
        FairCrash.validateEdge(newEdge);
        nonce = nextNonce++;
        serverSeed = FairCrash.randomServerSeed(random);
        commitment = FairCrash.sha256Hex(serverSeed);
        edge = newEdge;
        maxCapCents = newMaxCapCents;
        phase = Phase.COMMITTED;
    }

    private void appendLedger(final RoundRecord record) {
        try {
            ledgerWriter.write(record.toJsonLine());
            ledgerWriter.newLine();
            ledgerWriter.flush();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to append to round ledger", e);
        }
    }

    private void persistStateUnchecked() {
        try {
            persistState();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to persist fairness state", e);
        }
    }

    private void persistState() throws IOException {
        Properties p = new Properties();
        p.setProperty("nextNonce", Long.toString(nextNonce));
        if (phase != null) {
            p.setProperty("phase", phase.name());
            p.setProperty("nonce", Long.toString(nonce));
            p.setProperty("serverSeed", serverSeed);
            p.setProperty("commitment", commitment);
            p.setProperty("edge", Double.toString(edge));
            p.setProperty("maxCapCents", Long.toString(maxCapCents));
            if (phase == Phase.LOCKED) {
                p.setProperty("clientSeed", lockedClientSeed);
                p.setProperty("contributors", String.join(";", lockedContributors));
                p.setProperty("crashCents", Long.toString(lockedCrashCents));
                p.setProperty("poolCents", Long.toString(lockedPoolCents));
                p.setProperty("bettorCount", Integer.toString(lockedBettorCount));
            }
        }
        Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
        try (var out = Files.newOutputStream(tmp, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            p.store(out, "crash fairness state - contains the unrevealed server seed, keep private");
        }
        try {
            Files.move(tmp, stateFile, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
        }
        restrictPermissions(stateFile);
    }

    private static void restrictPermissions(final Path file) {
        try {
            java.util.Set<java.nio.file.attribute.PosixFilePermission> perms =
                    java.nio.file.attribute.PosixFilePermissions.fromString("rw-------");
            Files.setPosixFilePermissions(file, perms);
        } catch (Exception ignored) {
            // Non-POSIX filesystems (e.g. Windows dev): rely on folder ACLs.
        }
    }

    private void loadRecentTail(final int limit) throws IOException {
        recent.clear();
        if (!Files.exists(ledgerFile) || Files.size(ledgerFile) == 0) {
            return;
        }
        // Read backwards in blocks so startup cost stays bounded as the ledger grows.
        Deque<String> lines = new ArrayDeque<>();
        try (RandomAccessFile raf = new RandomAccessFile(ledgerFile.toFile(), "r")) {
            long pos = raf.length();
            StringBuilder current = new StringBuilder();
            boolean lastCharWasNewline = true;
            while (pos > 0 && lines.size() <= limit) {
                int block = (int) Math.min(8192, pos);
                pos -= block;
                raf.seek(pos);
                byte[] buf = new byte[block];
                raf.readFully(buf);
                for (int i = block - 1; i >= 0; i--) {
                    char c = (char) (buf[i] & 0xFF);
                    if (c == '\n') {
                        if (!lastCharWasNewline) {
                            String line = current.reverse().toString().trim();
                            if (!line.isEmpty()) lines.addFirst(line);
                            current.setLength(0);
                        }
                        lastCharWasNewline = true;
                    } else if (c != '\r') {
                        current.append(c);
                        lastCharWasNewline = false;
                    }
                }
            }
            if (current.length() > 0 && lines.size() <= limit) {
                String line = current.reverse().toString().trim();
                if (!line.isEmpty()) lines.addFirst(line);
            }
        }
        for (String line : lines) {
            try {
                RoundRecord r = RoundRecord.fromJsonLine(line);
                recent.addLast(r);
                if (r.nonce() >= nextNonce) {
                    nextNonce = r.nonce() + 1;
                }
            } catch (Exception ignored) {
                // Skip corrupt tail lines rather than failing enable.
            }
        }
        while (recent.size() > 100) {
            recent.pollFirst();
        }
    }

    private static List<String> splitContributors(final String joined) {
        if (joined == null || joined.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : joined.split(";")) {
            if (!part.isBlank()) out.add(part.trim());
        }
        return out;
    }

    @Override
    public synchronized void close() {
        if (ledgerWriter != null) {
            try {
                ledgerWriter.flush();
                ledgerWriter.close();
            } catch (IOException ignored) {
            }
            ledgerWriter = null;
        }
    }

}
