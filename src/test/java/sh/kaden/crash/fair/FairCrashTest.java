package sh.kaden.crash.fair;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Vectors computed independently in Python (hashlib/hmac) so the Java
 * implementation cross-checks a second implementation, not itself.
 */
class FairCrashTest {

    @Test
    void sha256KnownVector() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
                FairCrash.sha256Hex("abc"));
    }

    @Test
    void derivationVectors() {
        // serverSeed, clientSeed, nonce, edge, capCents -> digest prefix, cents, commitment
        check("a".repeat(64), "crash", 1, 0.02, -1,
                "a78697830c67ee6bd86b89b2f84623e93fe6b62bf8ebb05862b52fc04b00c417", 283,
                "ffe054fe7ae0cb6dc65c3af9b61d5209f439851db43d0ba5997337df154668eb");
        check("0123456789abcdef".repeat(4), "myseed123", 42, 0.02, -1,
                "c8398fd259b31a1fd340b3caa54485bd5648dc058aa95b3295a9c99e8a964722", 449,
                "a8ae6e6ee929abea3afcfc5258c8ccd6f85273e0d4626d26c7279f3250f77c8e");
        check("ff".repeat(32), "crash", 7, 0.01, -1,
                "8d648540a7762bb8eb9a4987e8d63714ad09779e115de60190f0cf1dc5e759fc", 221,
                "df0790f236013511e91fa4532fb7761f62320a51a3868dabf4a13fe5f53e3263");
        check("deadbeef".repeat(8), "lucky-7", 123456, 0.02, 100000,
                "a10abc8c7d7b312b908dd32c9f58b95af0447c77429bf7e787d3ec07118b1ca9", 264,
                "247d08f3e13938b244f5ecd8966f1778e5e72b175820f46ba86c9c039272affa");
    }

    @Test
    void instantBustClampVector() {
        // Python: u = 0.00563... < edge 0.02, raw < 1.0, clamped/floored to exactly 1.00x.
        FairCrash.Derivation d = FairCrash.derive("a".repeat(64), "crash", 2, 0.02, -1);
        assertEquals(100, d.crashCents());
        assertTrue(d.u() < 0.02, "u=" + d.u());
    }

    @Test
    void capAppliesAfterFloor() {
        FairCrash.Derivation capped = FairCrash.derive("a".repeat(64), "crash", 1, 0.02, 200);
        assertEquals(200, capped.crashCents());
        FairCrash.Derivation uncapped = FairCrash.derive("a".repeat(64), "crash", 1, 0.02, -1);
        assertEquals(283, uncapped.crashCents());
    }

    @Test
    void verifyRoundTripAndTamperDetection() {
        String seed = "0123456789abcdef".repeat(4);
        String commitment = FairCrash.sha256Hex(seed);
        FairCrash.Derivation d = FairCrash.derive(seed, "myseed123", 42, 0.02, -1);
        assertTrue(FairCrash.verify(commitment, seed, "myseed123", 42, 0.02, -1, d.crashCents()));
        assertFalse(FairCrash.verify(commitment, seed, "myseed123", 42, 0.02, -1, d.crashCents() + 1));
        assertFalse(FairCrash.verify(commitment, seed, "other-seed", 42, 0.02, -1, d.crashCents()));
        assertFalse(FairCrash.verify(commitment, seed, "myseed123", 43, 0.02, -1, d.crashCents()));
        assertFalse(FairCrash.verify("00".repeat(32), seed, "myseed123", 42, 0.02, -1, d.crashCents()));
    }

    @Test
    void combineClientSeedsOrderIndependentAndDefault() {
        Map<String, String> a = new LinkedHashMap<>();
        a.put("uuid-b", "seed2");
        a.put("uuid-a", "seed1");
        Map<String, String> b = new LinkedHashMap<>();
        b.put("uuid-a", "seed1");
        b.put("uuid-b", "seed2");
        assertEquals(FairCrash.combineClientSeeds(a, "crash"), FairCrash.combineClientSeeds(b, "crash"));
        assertEquals("crash", FairCrash.combineClientSeeds(Map.of(), "crash"));
        assertEquals(FairCrash.sha256Hex("uuid-a=seed1\nuuid-b=seed2"),
                FairCrash.combineClientSeeds(a, "crash"),
                "combined seed must be sha256 of sorted uuid=seed lines");
        Map<String, String> changed = new LinkedHashMap<>(a);
        changed.put("uuid-a", "seedX");
        assertFalse(FairCrash.combineClientSeeds(a, "crash").equals(FairCrash.combineClientSeeds(changed, "crash")));
    }

    @Test
    void clientSeedValidation() {
        assertTrue(FairCrash.isValidClientSeed("abc-123_X.y"));
        assertFalse(FairCrash.isValidClientSeed(""));
        assertFalse(FairCrash.isValidClientSeed("has space"));
        assertFalse(FairCrash.isValidClientSeed("quote\"x"));
        assertFalse(FairCrash.isValidClientSeed("x".repeat(65)));
    }

    private static void check(String server, String client, long nonce, double edge, long cap,
                              String digest, long cents, String commitment) {
        FairCrash.Derivation d = FairCrash.derive(server, client, nonce, edge, cap);
        assertEquals(digest, d.digestHex(), "digest for nonce " + nonce);
        assertEquals(cents, d.crashCents(), "crash cents for nonce " + nonce);
        assertEquals(commitment, FairCrash.sha256Hex(server), "commitment");
        assertTrue(FairCrash.verify(commitment, server, client, nonce, edge, cap, cents));
    }
}
