package sh.kaden.crash.fair;

import java.util.ArrayList;
import java.util.List;

/**
 * One settled (or voided) round. This is the unit of independent audit:
 * everything needed to re-verify the round is here except the client-seed
 * combination rule, which is fixed by {@link FairCrash#combineClientSeeds}.
 *
 * <p>Serialized as one JSON object per line in {@code rounds.jsonl}. All
 * string fields are restricted to JSON-safe alphabets by construction
 * (hex seeds, sanitized client seeds, UUIDs), so the hand-rolled writer
 * needs no general escaping beyond quotes/backslashes.</p>
 */
public record RoundRecord(
        long nonce,
        String commitment,
        String serverSeed,
        String clientSeed,
        List<String> contributors,
        double edge,
        long maxCapCents,
        long crashCents,
        String status,
        long poolCents,
        long paidCents,
        int bettorCount,
        int cashedCount,
        long endedAtEpochMs
) {
    public static final String STATUS_COMPLETED = "COMPLETED";
    public static final String STATUS_VOID_REFUNDED = "VOID_REFUNDED";

    public RoundRecord {
        contributors = contributors == null ? List.of() : List.copyOf(contributors);
    }

    public String toJsonLine() {
        StringBuilder b = new StringBuilder(320);
        b.append('{');
        appendNum(b, "nonce", nonce).append(',');
        appendStr(b, "commitment", commitment).append(',');
        appendStr(b, "serverSeed", serverSeed).append(',');
        appendStr(b, "clientSeed", clientSeed).append(',');
        b.append("\"contributors\":[");
        for (int i = 0; i < contributors.size(); i++) {
            if (i > 0) b.append(',');
            b.append('"').append(escape(contributors.get(i))).append('"');
        }
        b.append("],");
        appendNum(b, "edge", edge).append(',');
        appendNum(b, "maxCapCents", maxCapCents).append(',');
        appendNum(b, "crashCents", crashCents).append(',');
        appendStr(b, "status", status).append(',');
        appendNum(b, "poolCents", poolCents).append(',');
        appendNum(b, "paidCents", paidCents).append(',');
        appendNum(b, "bettorCount", bettorCount).append(',');
        appendNum(b, "cashedCount", cashedCount).append(',');
        appendNum(b, "endedAt", endedAtEpochMs);
        b.append('}');
        return b.toString();
    }

    public static RoundRecord fromJsonLine(final String line) {
        if (line == null || !line.startsWith("{")) {
            throw new IllegalArgumentException("not a round record line");
        }
        List<String> contributors = new ArrayList<>();
        int cIdx = line.indexOf("\"contributors\":[");
        if (cIdx >= 0) {
            int start = line.indexOf('[', cIdx);
            int end = line.indexOf(']', start);
            String inside = line.substring(start + 1, end).trim();
            if (!inside.isEmpty()) {
                for (String part : inside.split(",")) {
                    String t = part.trim();
                    if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) {
                        contributors.add(unescape(t.substring(1, t.length() - 1)));
                    }
                }
            }
        }
        return new RoundRecord(
                getLong(line, "nonce"),
                getStr(line, "commitment"),
                getStr(line, "serverSeed"),
                getStr(line, "clientSeed"),
                contributors,
                getDouble(line, "edge"),
                getLong(line, "maxCapCents"),
                getLong(line, "crashCents"),
                getStr(line, "status"),
                getLong(line, "poolCents"),
                getLong(line, "paidCents"),
                (int) getLong(line, "bettorCount"),
                (int) getLong(line, "cashedCount"),
                getLong(line, "endedAt")
        );
    }

    public boolean verify() {
        return FairCrash.verify(commitment, serverSeed, clientSeed, nonce, edge, maxCapCents, crashCents);
    }

    public double crashMultiplier() {
        return crashCents / 100.0;
    }

    private static StringBuilder appendNum(final StringBuilder b, final String key, final long value) {
        return b.append('"').append(key).append("\":").append(value);
    }

    private static StringBuilder appendNum(final StringBuilder b, final String key, final double value) {
        return b.append('"').append(key).append("\":").append(value);
    }

    private static StringBuilder appendStr(final StringBuilder b, final String key, final String value) {
        return b.append('"').append(key).append("\":\"").append(escape(value)).append('"');
    }

    private static String escape(final String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String unescape(final String s) {
        return s.replace("\\\"", "\"").replace("\\\\", "\\");
    }

    private static String rawValue(final String line, final String key) {
        String needle = "\"" + key + "\":";
        int i = line.indexOf(needle);
        if (i < 0) throw new IllegalArgumentException("missing key " + key);
        int start = i + needle.length();
        int end = start;
        while (end < line.length() && line.charAt(end) != ',' && line.charAt(end) != '}') {
            end++;
        }
        return line.substring(start, end);
    }

    private static long getLong(final String line, final String key) {
        return Long.parseLong(rawValue(line, key).trim());
    }

    private static double getDouble(final String line, final String key) {
        return Double.parseDouble(rawValue(line, key).trim());
    }

    private static String getStr(final String line, final String key) {
        String v = rawValue(line, key).trim();
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            return unescape(v.substring(1, v.length() - 1));
        }
        return v;
    }
}
