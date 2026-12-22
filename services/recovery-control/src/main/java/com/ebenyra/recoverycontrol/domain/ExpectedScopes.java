package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.identity.Digests;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The scopes (a {@code tenant.book} each) that a backup set holds, as the backup procedure derived them from the
 * restored scratch copies of the Wallet, Ledger and Transactions dumps (ADR-022, option 2). It belongs to an
 * {@code ebenyra-backup/3} manifest only: a manifest of the second format states no scopes, and that is not the same
 * as stating none.
 *
 * <p>Derivation {@value #DERIVATION}: the distinct, lowercase {@code tenant_id.book_id} pairs of the tables named in
 * {@code scripts/dr/scopes.sql}, one list per source and their union. The control plane reads no dump, so it cannot
 * recompute the sources. It checks what it can: the union is sorted and without duplicates, its digest recomputes, and
 * the counts of the sources agree with its size. The recomputation from the dumps is the work of the independent
 * verifier, whose attested report states the same lines.
 *
 * @param sources the count and digest of each source, in the fixed order of {@link #SOURCES}
 * @param scopes the union of the sources, sorted by code unit, without duplicates
 * @param digest SHA-256 of the scopes, each followed by a line feed (of nothing when there are none)
 */
public record ExpectedScopes(String derivation, List<Source> sources, List<String> scopes, String digest) {

    public static final String DERIVATION = "distinct-tenant-book/1";

    /** The databases that state scopes, in the order of a backup. */
    public static final List<String> SOURCES = List.of("ledger", "wallet", "transactions");

    /** A technical bound, the same as that of a declared list. Not an approved value. */
    public static final int MAX_SCOPES = RestoreDeclaration.MAX_SCOPES;

    private static final String UUID_PART = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";
    private static final Pattern SCOPE = Pattern.compile(UUID_PART + "\\." + UUID_PART);
    private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

    /**
     * What one database stated.
     *
     * @param digest SHA-256 of its sorted distinct scopes, each followed by a line feed
     */
    public record Source(String name, long count, String digest) {

        public Source {
            if (name == null
                    || !SOURCES.contains(name)
                    || count < 0
                    || count > MAX_SCOPES
                    || digest == null
                    || !DIGEST.matcher(digest).matches()
                    || (count == 0 && !digestOf(List.of()).equals(digest))) {
                throw BackupManifest.malformed();
            }
        }

        private String canonical() {
            return "{\"name\":\"" + name + "\",\"count\":" + count + ",\"digest\":\"" + digest + "\"}";
        }
    }

    public ExpectedScopes {
        if (!DERIVATION.equals(derivation) || sources == null || scopes == null || digest == null) {
            throw BackupManifest.malformed();
        }
        sources = List.copyOf(sources);
        scopes = List.copyOf(scopes);
        if (!sources.stream().map(Source::name).toList().equals(SOURCES)
                || scopes.size() > MAX_SCOPES
                || scopes.stream()
                        .anyMatch(
                                scope -> scope == null || !SCOPE.matcher(scope).matches())
                || new HashSet<>(scopes).size() != scopes.size()
                || !scopes.equals(scopes.stream().sorted().toList())
                || !digest.equals(digestOf(scopes))) {
            throw BackupManifest.malformed();
        }
        // Each source is a subset of the union: none is larger than it, and together they cannot be smaller.
        long largest = sources.stream().mapToLong(Source::count).max().orElse(0);
        long total = sources.stream().mapToLong(Source::count).sum();
        if (largest > scopes.size() || scopes.size() > total) {
            throw BackupManifest.malformed();
        }
    }

    public static String digestOf(List<String> sortedScopes) {
        return Digests.sha256Hex(
                sortedScopes.stream().map(scope -> scope + "\n").collect(Collectors.joining()));
    }

    /** The one encoding of this value inside a manifest. */
    String canonical() {
        return "{\"derivation\":\"" + derivation + "\",\"sources\":"
                + sources.stream().map(Source::canonical).collect(Collectors.joining(",", "[", "]"))
                + ",\"scopes\":"
                + scopes.stream().map(scope -> "\"" + scope + "\"").collect(Collectors.joining(",", "[", "]"))
                + ",\"digest\":\"" + digest + "\"}";
    }

    /** The lines that the verification report states for these scopes, which the independent verifier recomputes. */
    public List<String> reportLines() {
        java.util.ArrayList<String> lines = new java.util.ArrayList<>();
        for (Source source : sources) {
            lines.add("scope source " + source.name() + ": " + source.count() + " " + source.digest());
        }
        lines.add("expected scopes: " + scopes.size() + " " + digest);
        return lines;
    }
}
