package sh.kaden.crash.fair;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Pure provably-fair derivation. No Bukkit types: this class is the exact
 * specification a third party reimplements to verify a round.
 *
 * <pre>
 * commitment = SHA256(serverSeed)                       (published BEFORE bets)
 * digest     = HMAC-SHA256(key = serverSeed,
 *                          message = clientSeed + ":" + nonce)
 * u          = int(digest[0..13 hex chars], 16) / 2^52  (first 52 bits)
 * crash      = max(1.00, (1 - edge) / (1 - u))          (floored to cents)
 * </pre>
 *
 * All strings are UTF-8. The server seed is a 64-character lowercase hex
 * string (32 random bytes); it is used as the literal UTF-8 text both for
 * the commitment hash and as the HMAC key. The house edge is part of the
 * round record, so changing config between rounds never alters a locked
 * round. Floored to cents (documented rounding): a value of exactly
 * {@code x.xx} means the raw value was in {@code [x.xx, x.xx + 0.01)}.
 */
public final class FairCrash {

    private static final double TWO_POW_52 = 4503599627370496.0;

    private FairCrash() {
    }

    public record Derivation(String digestHex, double u, long crashCents) {
    }

    public static String sha256Hex(final String text) {
        return toHex(digest("SHA-256", text.getBytes(StandardCharsets.UTF_8)));
    }

    public static String hmacSha256Hex(final String keyText, final String message) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(keyText.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return toHex(mac.doFinal(message.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HmacSHA256 unavailable", e);
        }
    }

    /**
     * Derives the crash point in integer cents (e.g. 283 = 2.83x).
     *
     * @param maxCapCents optional cap in cents; values {@code <= 0} disable it.
     */
    public static Derivation derive(
            final String serverSeed,
            final String clientSeed,
            final long nonce,
            final double edge,
            final long maxCapCents
    ) {
        validateEdge(edge);
        String digest = hmacSha256Hex(serverSeed, clientSeed + ":" + nonce);
        // First 13 hex chars = first 52 bits. < 2^52 fits in a double exactly.
        long bits = Long.parseUnsignedLong(digest.substring(0, 13), 16);
        double u = bits / TWO_POW_52;
        double raw = Math.max(1.0, (1.0 - edge) / (1.0 - u));
        long cents = (long) Math.floor(raw * 100.0);
        if (cents < 100) {
            cents = 100;
        }
        if (maxCapCents > 0) {
            cents = Math.min(cents, maxCapCents);
        }
        return new Derivation(digest, u, cents);
    }

    /**
     * Recomputes a revealed round and checks both the commitment and the
     * crash point. Constant-shape comparison is unnecessary here (all inputs
     * are public after reveal), the equality is exact.
     */
    public static boolean verify(
            final String commitment,
            final String serverSeed,
            final String clientSeed,
            final long nonce,
            final double edge,
            final long maxCapCents,
            final long expectedCrashCents
    ) {
        if (!sha256Hex(serverSeed).equals(commitment)) {
            return false;
        }
        return derive(serverSeed, clientSeed, nonce, edge, maxCapCents).crashCents == expectedCrashCents;
    }

    /**
     * Combines the personal client seeds of a round's bettors into the single
     * client seed for the shared multiplayer round.
     *
     * <p>Contributors are {@code uuid-as-string -> clientSeed} pairs for
     * bettors who explicitly set a seed. They are sorted by UUID string and
     * hashed as {@code uuid=seed} lines joined by {@code \n}. With no
     * contributors the configured default seed is used verbatim.</p>
     */
    public static String combineClientSeeds(final Map<String, String> contributors, final String defaultSeed) {
        if (contributors == null || contributors.isEmpty()) {
            return defaultSeed;
        }
        TreeMap<String, String> sorted = new TreeMap<>(contributors);
        StringBuilder joined = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (joined.length() > 0) {
                joined.append('\n');
            }
            joined.append(entry.getKey()).append('=').append(entry.getValue());
        }
        return sha256Hex(joined.toString());
    }

    /** Formats contributor pairs exactly as recorded in the ledger / fed to {@link #combineClientSeeds}. */
    public static java.util.List<String> contributorLines(final Map<String, String> contributors) {
        TreeMap<String, String> sorted = new TreeMap<>();
        if (contributors != null) {
            sorted.putAll(contributors);
        }
        java.util.List<String> lines = new java.util.ArrayList<>(sorted.size());
        for (Map.Entry<String, String> e : sorted.entrySet()) {
            lines.add(e.getKey() + "=" + e.getValue());
        }
        return lines;
    }

    public static boolean isValidClientSeed(final String seed) {
        if (seed == null || seed.isEmpty() || seed.length() > 64) {
            return false;
        }
        for (int i = 0; i < seed.length(); i++) {
            char c = seed.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '_' || c == '-';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public static void validateEdge(final double edge) {
        if (Double.isNaN(edge) || edge < 0.0 || edge >= 0.5) {
            throw new IllegalArgumentException("house edge must be in [0, 0.5): " + edge);
        }
    }

    public static String randomServerSeed(final java.security.SecureRandom random) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static byte[] digest(final String algorithm, final byte[] input) {
        try {
            return MessageDigest.getInstance(algorithm).digest(input);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(algorithm + " unavailable", e);
        }
    }

    private static String toHex(final byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
