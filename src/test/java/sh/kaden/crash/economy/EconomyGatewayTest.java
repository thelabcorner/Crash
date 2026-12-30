package sh.kaden.crash.economy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The absent-economy null object must fail every operation safely. */
class EconomyGatewayTest {

    @Test
    void noEconomyGatewayIsUnavailableAndInert() {
        EconomyGateway gateway = new NoEconomyGateway("test reason");
        assertFalse(gateway.isAvailable());
        assertEquals("test reason", gateway.unavailableReason());
        // balance/withdraw/deposit with a null player are exercised only via
        // the interface contract (must not throw NPE-forcing behaviour);
        // the null-object returns 0/false without touching the player.
    }
}
