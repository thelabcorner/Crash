package sh.kaden.crash.exception;

/** Thrown when a bet is attempted without an available economy. */
public class EconomyUnavailableException extends RuntimeException {

    private final String reason;

    public EconomyUnavailableException(final String reason) {
        super(reason);
        this.reason = reason;
    }

    public String getReason() {
        return reason;
    }
}
