package sh.kaden.crash.wall;

import sh.kaden.crash.game.crash.CrashManager;

/**
 * Immutable, cheaply-published view of the game for the wall renderer.
 *
 * <p>Security/Act-size invariant: before the crash this record contains
 * the round commitment but <b>never</b> the crash point or server seed.
 * The revealed seed/crash appear only in the CRASHED act. This mirrors
 * the client-side rule that the animation must not know the outcome
 * ahead of the crash event.</p>
 *
 * <p>A new snapshot is published on game-tick / countdown / transition
 * events only (a few per second), never per server tick.</p>
 */
public record WallSnapshot(
        String state,
        Act act,
        long nonce,
        String commitment,
        String revealedServerSeed,
        long revealedCrashCents,
        long multiplierCents,
        int countdownSecondsLeft,
        int countdownSecondsTotal,
        long elapsedTicks,
        long[] multiplierSamplesCents,
        long[] historyCents,
        int bettorCount,
        int cashedCount,
        long poolCents,
        long crashAtEpochMs,
        long publishedAtEpochMs
) {
    public enum Act { IDLE, BETTING, FLYING, CRASHED, PAUSED }

    public static Act actFor(final CrashManager.GameState state, final boolean paused) {
        if (paused || state == CrashManager.GameState.PAUSED) {
            return Act.PAUSED;
        }
        return switch (state) {
            case PRE_GAME -> Act.BETTING;
            case RUNNING -> Act.FLYING;
            case POST_GAME -> Act.CRASHED;
            default -> Act.IDLE;
        };
    }
}
