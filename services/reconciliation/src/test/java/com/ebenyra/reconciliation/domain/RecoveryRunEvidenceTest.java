package com.ebenyra.reconciliation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.recoverytrust.CanonicalStatement;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The evidence that the authorities sign over must change whenever any part of the run changes. */
class RecoveryRunEvidenceTest {

    private static final UUID INCIDENT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID RUN = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID FINDING = UUID.fromString("00000000-0000-4000-8000-000000000003");

    private static RecoveryRunEvidence evidence(RunStatus status, RunTotals totals, List<String> findings) {
        return new RecoveryRunEvidence(INCIDENT, 4, 7, "tenant.book", RUN, 5, status, totals, findings);
    }

    private static final RunTotals CLEAN = new RunTotals(2, 0, 0, 0, 0);

    @Test
    void theStatementIsTheCanonicalRunOfTheControlPlane() {
        String text = new String(evidence(RunStatus.PASSED, CLEAN, List.of()).statement(), StandardCharsets.UTF_8);

        assertThat(text.lines().toList())
                .startsWith(
                        "ebenyra-recovery-run/3",
                        "incident=" + INCIDENT,
                        "epoch=4",
                        "scope=tenant.book",
                        "run-id=" + RUN,
                        "mode=RECOVERY",
                        "checkpoint-sequence=7",
                        "status=PASSED");
        assertThat(text).contains("run-digest=").doesNotContain("finding=");
        // Then the ticket, the counters in the order that the control plane reads them, and the number of findings.
        assertThat(text.lines().toList())
                .containsSequence(
                        "run-sequence=5",
                        "consistent=2",
                        "in-flight=0",
                        "uncertain=0",
                        "inconclusive=0",
                        "discrepant=0",
                        "orphans=0",
                        "finding-count=0",
                        "pending-operations=0",
                        "pending-operations-digest=" + com.ebenyra.common.domain.identity.Digests.sha256Hex(""));
    }

    @Test
    void aFindingIsNamedByItsIdentifierInTheStatementAndByItsKindInTheDigest() {
        RecoveryRunEvidence found = evidence(
                RunStatus.DISCREPANCIES, new RunTotals(0, 0, 0, 1, 0), List.of("INTENT_MISMATCH:" + FINDING + ":-"));

        assertThat(new String(found.statement(), StandardCharsets.UTF_8)).contains("finding=" + FINDING + "\n");
        assertThat(found.digest())
                .isNotEqualTo(evidence(
                                RunStatus.DISCREPANCIES,
                                new RunTotals(0, 0, 0, 1, 0),
                                List.of("UNKNOWN_OPERATION:" + FINDING + ":-"))
                        .digest());
    }

    private static final String PROPOSAL =
            QuarantineProposal.ofOrNull("OPERATION", RUN, RUN, "a".repeat(64)).digest();

    @Test
    void aFindingStatesItsKindAndItsProposalNextToItsIdentifier() {
        RecoveryRunEvidence found = evidence(
                RunStatus.DISCREPANCIES,
                new RunTotals(0, 0, 0, 1, 0),
                List.of("UNKNOWN_OPERATION:" + FINDING + ":" + PROPOSAL));

        assertThat(new String(found.statement(), StandardCharsets.UTF_8))
                .contains(
                        "finding=" + FINDING + "\nfinding-kind=UNKNOWN_OPERATION\nfinding-proposal=" + PROPOSAL + "\n");
    }

    @Test
    void theProposalOfAFindingChangesTheDigest() {
        RunTotals totals = new RunTotals(0, 0, 0, 1, 0);

        assertThat(evidence(RunStatus.DISCREPANCIES, totals, List.of("UNKNOWN_OPERATION:" + FINDING + ":" + PROPOSAL))
                        .digest())
                .isNotEqualTo(evidence(RunStatus.DISCREPANCIES, totals, List.of("UNKNOWN_OPERATION:" + FINDING + ":-"))
                        .digest());
    }

    @Test
    void aFindingWithoutItsProposalIsRefused() {
        assertThatThrownBy(() -> evidence(
                        RunStatus.DISCREPANCIES, new RunTotals(0, 0, 0, 1, 0), List.of("UNKNOWN_OPERATION:" + FINDING)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void everyPartOfTheRunChangesTheDigest() {
        String base = evidence(RunStatus.PASSED, CLEAN, List.of()).digest();

        assertThat(base).matches("[0-9a-f]{64}");
        assertThat(new RecoveryRunEvidence(INCIDENT, 5, 7, "tenant.book", RUN, 5, RunStatus.PASSED, CLEAN, List.of())
                        .digest())
                .isNotEqualTo(base);
        assertThat(new RecoveryRunEvidence(INCIDENT, 4, 8, "tenant.book", RUN, 5, RunStatus.PASSED, CLEAN, List.of())
                        .digest())
                .isNotEqualTo(base);
        assertThat(new RecoveryRunEvidence(INCIDENT, 4, 7, "tenant.other", RUN, 5, RunStatus.PASSED, CLEAN, List.of())
                        .digest())
                .isNotEqualTo(base);
        assertThat(evidence(RunStatus.PASSED, new RunTotals(3, 0, 0, 0, 0), List.of())
                        .digest())
                .isNotEqualTo(base);
        assertThat(evidence(RunStatus.INCONCLUSIVE, new RunTotals(2, 0, 0, 0, 0, 1), List.of())
                        .digest())
                .isNotEqualTo(base);
        assertThat(new RecoveryRunEvidence(INCIDENT, 4, 7, "tenant.book", RUN, 6, RunStatus.PASSED, CLEAN, List.of())
                        .digest())
                .isNotEqualTo(base);
        assertThat(evidence(RunStatus.PASSED, CLEAN, List.of()).digest()).isEqualTo(base);
    }

    @Test
    void theOrderOfTheFindingsDoesNotChangeTheDigest() {
        RunTotals totals = new RunTotals(0, 0, 0, 2, 0);
        List<String> forward = List.of("A_KIND:" + FINDING + ":-", "B_KIND:" + RUN + ":-");

        assertThat(evidence(RunStatus.DISCREPANCIES, totals, forward).digest())
                .isEqualTo(evidence(RunStatus.DISCREPANCIES, totals, List.of(forward.get(1), forward.get(0)))
                        .digest());
    }

    @Test
    void aRunThatHasNotFinishedIsNoEvidence() {
        assertThatThrownBy(() -> evidence(RunStatus.RUNNING, CLEAN, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void theStatementIsOneThatTheCanonicalParserReadsBack() {
        byte[] bytes = evidence(RunStatus.PASSED, CLEAN, List.of()).statement();

        assertThat(CanonicalStatement.lines(bytes)).first().isEqualTo("ebenyra-recovery-run/3");
    }

    @Test
    void aStatementOfTheMostFindingsStaysBelowTheLimitOfTheControlPlane() {
        // The control plane refuses a statement of more than 1,048,576 bytes (SubmittedEvidence.MAX_LENGTH).
        List<String> findings = new java.util.ArrayList<>();
        for (int i = 0; i < RecoveryRunEvidence.MAX_FINDINGS; i++) {
            findings.add("UNKNOWN_OPERATION:" + UUID.randomUUID() + ":" + PROPOSAL);
        }

        RecoveryRunEvidence full = evidence(
                RunStatus.DISCREPANCIES, new RunTotals(0, 0, 0, RecoveryRunEvidence.MAX_FINDINGS, 0), findings);

        assertThat(full.statement().length).isLessThan(1_048_576);
        assertThat(RecoveryRunEvidence.tooMany(RecoveryRunEvidence.MAX_FINDINGS))
                .isFalse();
        assertThat(RecoveryRunEvidence.tooMany(RecoveryRunEvidence.MAX_FINDINGS + 1))
                .isTrue();
    }

    @Test
    void aStatusThatItsCountersContradictIsNeverStated() {
        // Every one of these would be refused by the control plane, and the evidence would be lost.
        for (RunTotals unexamined : List.of(
                new RunTotals(2, 1, 0, 0, 0, 0), new RunTotals(2, 0, 1, 0, 0, 0), new RunTotals(2, 0, 0, 0, 0, 1))) {
            assertThatThrownBy(() -> evidence(RunStatus.PASSED, unexamined, List.of()))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> evidence(
                            RunStatus.DISCREPANCIES,
                            new RunTotals(
                                    2, unexamined.inFlight(), unexamined.inconclusive(), 1, 0, unexamined.uncertain()),
                            List.of("UNKNOWN_OPERATION:" + FINDING + ":-")))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> evidence(RunStatus.PASSED, new RunTotals(2, 0, 0, 1, 0), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evidence(RunStatus.PASSED, new RunTotals(2, 0, 0, 0, 1), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evidence(RunStatus.PASSED, CLEAN, List.of("UNKNOWN_OPERATION:" + FINDING + ":-")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> evidence(RunStatus.DISCREPANCIES, CLEAN, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        // A run that left a wallet unexamined may be inconclusive with findings, and one that failed says nothing else.
        assertThat(evidence(
                                RunStatus.INCONCLUSIVE,
                                new RunTotals(0, 1, 0, 1, 0, 0),
                                List.of("UNKNOWN_OPERATION:" + FINDING + ":-"))
                        .statement())
                .isNotEmpty();
        assertThat(evidence(RunStatus.FAILED, new RunTotals(0, 0, 0, 0, 0), List.of())
                        .statement())
                .isNotEmpty();
    }

    @Test
    void aRunStatesTheTicketThatItHolds() {
        assertThatThrownBy(() -> new RecoveryRunEvidence(
                        INCIDENT, 4, 7, "tenant.book", RUN, 0, RunStatus.PASSED, CLEAN, List.of()))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- ADR-024 slice H1-C: the pending operations that the run read ----

    private static final UUID PENDING_B = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
    private static final UUID PENDING_A = UUID.fromString("00000000-0000-4000-8000-0000000000b1");

    private static RecoveryRunEvidence reading(List<UUID> pending) {
        return new RecoveryRunEvidence(
                INCIDENT, 4, 7, "tenant.book", RUN, 5, RunStatus.PASSED, CLEAN, List.of(), pending);
    }

    @Test
    void theStatementStatesTheCountAndTheDigestOfTheSortedPendingOperationsItRead() {
        RecoveryRunEvidence read = reading(List.of(PENDING_B, PENDING_A, PENDING_B));
        String text = new String(read.statement(), StandardCharsets.UTF_8);

        // Each identifier once, in the one order that the control plane compares: the sorted identifiers, a line each.
        assertThat(read.pendingOperations()).containsExactly(PENDING_A, PENDING_B);
        assertThat(text.lines().toList())
                .containsSequence(
                        "finding-count=0",
                        "pending-operations=2",
                        "pending-operations-digest="
                                + com.ebenyra.common.domain.identity.Digests.sha256Hex(PENDING_A + "\n" + PENDING_B));
        // None read: the digest of nothing.
        assertThat(new String(reading(List.of()).statement(), StandardCharsets.UTF_8))
                .contains("pending-operations=0\npending-operations-digest="
                        + com.ebenyra.common.domain.identity.Digests.sha256Hex("") + "\n");
    }

    @Test
    void thePendingOperationsChangeTheDigestSoNoneCanAppearOrDisappearUnnoticed() {
        String none = reading(List.of()).digest();
        assertThat(reading(List.of(PENDING_A)).digest()).isNotEqualTo(none);
        assertThat(reading(List.of(PENDING_A)).digest())
                .isNotEqualTo(reading(List.of(PENDING_B)).digest());
        assertThat(reading(List.of(PENDING_A, PENDING_B)).digest())
                .isEqualTo(reading(List.of(PENDING_B, PENDING_A)).digest());
        // A run of nothing read is the run that the nine-argument form states.
        assertThat(evidence(RunStatus.PASSED, CLEAN, List.of()).digest()).isEqualTo(none);
    }

    @Test
    void aRunStatesAtMostAsManyPendingOperationsAsTheControlPlaneKeeps() {
        assertThat(RecoveryRunEvidence.tooManyPending(RecoveryRunEvidence.MAX_PENDING_OPERATIONS))
                .isFalse();
        assertThat(RecoveryRunEvidence.tooManyPending(RecoveryRunEvidence.MAX_PENDING_OPERATIONS + 1))
                .isTrue();
        List<UUID> many = new java.util.ArrayList<>();
        for (int n = 0; n <= RecoveryRunEvidence.MAX_PENDING_OPERATIONS; n++) {
            many.add(new UUID(0, n));
        }
        assertThatThrownBy(() -> reading(many)).isInstanceOf(IllegalArgumentException.class);
    }
}
