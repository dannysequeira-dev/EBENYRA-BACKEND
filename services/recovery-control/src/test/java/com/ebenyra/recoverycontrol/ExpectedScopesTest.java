package com.ebenyra.recoverycontrol;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.adapter.out.json.CanonicalManifestReader;
import com.ebenyra.recoverycontrol.domain.BackupManifest;
import com.ebenyra.recoverycontrol.domain.ExpectedScopes;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * The third manifest format (ADR-022, option 2): what it states, how it is read, and that a second manifest is never
 * read as one that states scopes, nor as one that states none.
 */
class ExpectedScopesTest {

    private static final String A = EvidenceFixtures.SCOPE_A;
    private static final String B = EvidenceFixtures.SCOPE_B;

    private final CanonicalManifestReader reader =
            new CanonicalManifestReader(JsonMapper.builder().build());

    private BackupManifest read(String text) {
        return reader.read(text.getBytes(StandardCharsets.UTF_8));
    }

    private static void malformed(Runnable attempt) {
        assertThatThrownBy(attempt::run)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("MALFORMED_MANIFEST"));
    }

    @Test
    void aThirdManifestRoundTripsThroughTheCanonicalReaderAndStatesItsScopesInOrder() {
        BackupManifest third = ManifestFixtures.manifest(1, 10, B, A);
        assertThat(third.format()).isEqualTo("ebenyra-backup/3");
        assertThat(third.canonical()).startsWith("{\"format\":\"ebenyra-backup/3\"");
        BackupManifest read = read(third.canonical());
        assertThat(read).isEqualTo(third);
        assertThat(read.expected().orElseThrow().scopes()).containsExactly(A, B);
        assertThat(read.digest()).isEqualTo(third.digest());
        // The scopes come after the consistency and before the verification report, in the one encoding.
        assertThat(third.canonical()).contains("\"consistency\":{").contains("},\"expectedScopes\":{\"derivation\":");
        assertThat(third.canonical())
                .contains("],\"digest\":\"" + third.expected().orElseThrow().digest()
                        + "\"},\"verificationReportDigest\"");
    }

    @Test
    void aSecondManifestStatesNoScopesAndIsNeverReadAsOneThatStatesNone() {
        BackupManifest second = ManifestFixtures.manifest(1, 10);
        assertThat(second.format()).isEqualTo("ebenyra-backup/2");
        assertThat(second.expected()).isEmpty();
        assertThat(second.canonical()).doesNotContain("expectedScopes");
        assertThat(read(second.canonical())).isEqualTo(second);
        // A third manifest of a set that holds no scope states an empty list: that is a statement, and it is another
        // manifest with another digest.
        BackupManifest none = ManifestFixtures.manifest(1, 10, new String[0]);
        assertThat(none.expected().orElseThrow().scopes()).isEmpty();
        assertThat(none.digest()).isNotEqualTo(second.digest());
        assertThat(read(none.canonical())).isEqualTo(none);
    }

    @Test
    void theFormatNeverReinterpretsTheEncodingOfAnotherFormat() {
        BackupManifest third = ManifestFixtures.manifest(1, 10, A);
        BackupManifest second = ManifestFixtures.manifest(1, 10);
        // A third manifest relabelled as a second one still carries the scopes, and a second one cannot carry them.
        malformed(() -> read(third.canonical().replace("ebenyra-backup/3", "ebenyra-backup/2")));
        // A second manifest relabelled as a third one lacks them.
        malformed(() -> read(second.canonical().replace("ebenyra-backup/2", "ebenyra-backup/3")));
        // Scopes inserted into a second manifest under its own label.
        String thirdText = third.canonical();
        String stated = thirdText.substring(
                thirdText.indexOf("\"expectedScopes\":") + "\"expectedScopes\":".length(),
                thirdText.indexOf(",\"verificationReportDigest\""));
        String inserted = second.canonical()
                .replace(
                        ",\"verificationReportDigest\"",
                        ",\"expectedScopes\":" + stated + ",\"verificationReportDigest\"");
        malformed(() -> read(inserted));
        malformed(() -> read(third.canonical().replace("ebenyra-backup/3", "ebenyra-backup/4")));
    }

    @Test
    void aTamperedScopeListOrDigestIsRefusedByTheControlPlane() {
        BackupManifest third = ManifestFixtures.manifest(1, 10, A, B);
        String text = third.canonical();
        // A scope changed, a scope removed, one added: the union digest no longer recomputes.
        malformed(() -> read(text.replace(A, A.replace('1', '2'))));
        malformed(() -> read(text.replace("\"" + A + "\",", "")));
        malformed(() -> read(text.replace("\"scopes\":[", "\"scopes\":[\"" + A.replace('1', '3') + "\",")));
        // The digest changed, or a source count that cannot belong to the union.
        malformed(() -> read(text.replace(third.expected().orElseThrow().digest(), "0".repeat(64))));
        malformed(() -> read(text.replaceFirst("\"count\":2", "\"count\":3")));
        // Every field of the object is needed, and the derivation is the one version that this reader knows.
        malformed(() -> read(text.replace("distinct-tenant-book/1", "distinct-tenant-book/2")));
        malformed(() -> read(text.replace("\"name\":\"ledger\"", "\"name\":\"reconciliation\"")));
    }

    @Test
    void theScopesAreSortedDistinctLowercaseAndBounded() {
        List<ExpectedScopes.Source> sources = ManifestFixtures.expected(A, B).sources();
        String digest = ExpectedScopes.digestOf(List.of(A, B));
        new ExpectedScopes(ExpectedScopes.DERIVATION, sources, List.of(A, B), digest);
        // Unsorted, repeated, upper case and not a tenant.book at all.
        for (List<String> bad : List.of(
                List.of(B, A), List.of(A, A), List.of(A.toUpperCase()), List.of("not-a-scope"), List.of(A + "x"))) {
            assertThatThrownBy(() ->
                            new ExpectedScopes(ExpectedScopes.DERIVATION, sources, bad, ExpectedScopes.digestOf(bad)))
                    .as(bad.toString())
                    .isInstanceOf(Problem.class);
        }
        // More scopes than the provisional limit cannot be a manifest.
        List<String> many = new ArrayList<>();
        for (int n = 0; n <= ExpectedScopes.MAX_SCOPES; n++) {
            many.add(String.format("%08d-0000-4000-8000-000000000000.%08d-0000-4000-8000-000000000000", n, n));
        }
        assertThatThrownBy(() ->
                        new ExpectedScopes(ExpectedScopes.DERIVATION, sources, many, ExpectedScopes.digestOf(many)))
                .isInstanceOf(Problem.class);
    }

    @Test
    void theDigestOfNoScopeIsTheDigestOfNothingAndTheReportLinesNameEverySource() {
        assertThat(ExpectedScopes.digestOf(List.of())).isEqualTo(Digests.sha256Hex(""));
        ExpectedScopes expected = ManifestFixtures.expected(A);
        assertThat(expected.reportLines())
                .containsExactly(
                        "scope source ledger: 1 " + expected.digest(),
                        "scope source wallet: 1 " + expected.digest(),
                        "scope source transactions: 1 " + expected.digest(),
                        "expected scopes: 1 " + expected.digest());
        // The digest is over each scope followed by a line feed, as the scripts compute it with sha256sum.
        assertThat(ExpectedScopes.digestOf(List.of(A, B))).isEqualTo(Digests.sha256Hex(A + "\n" + B + "\n"));
    }
}
