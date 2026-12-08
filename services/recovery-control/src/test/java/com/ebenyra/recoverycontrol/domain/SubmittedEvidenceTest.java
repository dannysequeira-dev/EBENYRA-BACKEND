package com.ebenyra.recoverycontrol.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.platform.core.Problem;
import com.ebenyra.recoverycontrol.EvidenceFixtures;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The run statement: what version 2 states, what it refuses, and how a kept version 1 is read. */
class SubmittedEvidenceTest {

    private static final UUID INCIDENT = UUID.fromString("00000000-0000-4000-8000-0000000000e2");
    private static final EvidenceFixtures STATE = new EvidenceFixtures(INCIDENT, 4);
    private static final String A = EvidenceFixtures.SCOPE_A;

    private static void refused(byte[] statement) {
        assertThatThrownBy(() -> SubmittedEvidence.parse(statement))
                .as(new String(statement, StandardCharsets.UTF_8))
                .isInstanceOf(Problem.class);
    }

    private static byte[] withCounters(String status, long[] counters, long findingCount, String... findings) {
        return STATE.runWithCounters(7, A, "run-7", 1, status, counters, findingCount, findings);
    }

    @Test
    void aRunOfVersionTwoIsReadAndRendersTheSameBytes() {
        byte[] bytes = STATE.run(7, A, "run-7", 1, "DISCREPANCIES", "finding-1", "finding-2!");
        SubmittedEvidence read = SubmittedEvidence.parse(bytes);

        EvidenceItem.Run run = (EvidenceItem.Run) read.item();
        assertThat(run.runSequence()).isEqualTo(7);
        assertThat(run.legacy()).isFalse();
        assertThat(run.scope()).isEqualTo(A);
        assertThat(run.status()).isEqualTo(EvidenceItem.RunStatus.DISCREPANCIES);
        assertThat(run.counters()).isEqualTo(new EvidenceItem.Run.Counters(3, 0, 0, 0, 2, 0));
        assertThat(run.findings()).extracting(EvidenceItem.Run.Finding::id).containsExactly("finding-1", "finding-2");
        assertThat(read.statement().bytes()).isEqualTo(bytes);
        assertThat(read.statement().bytes()).startsWith("ebenyra-recovery-run/2\n".getBytes(StandardCharsets.UTF_8));
        // Stored evidence is read by the same rules.
        assertThat(SubmittedEvidence.parseStored(bytes).digest()).isEqualTo(read.digest());
    }

    @Test
    void aSubmittedRunOfVersionOneIsRefusedAndAKeptOneIsReadAsALegacyRun() {
        byte[] legacy = STATE.legacyRun(A, "run-1", 1, "PASSED");

        assertThatThrownBy(() -> SubmittedEvidence.parse(legacy))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INVALID_EVIDENCE"));

        EvidenceItem.Run run =
                (EvidenceItem.Run) SubmittedEvidence.parseStored(legacy).item();
        assertThat(run.legacy()).isTrue();
        assertThat(run.runSequence()).isZero();
        assertThat(run.counters()).isNull();
        // It is never reinterpreted: a run/1 under the type of a run/2 is not a run/2.
        refused(new String(legacy, StandardCharsets.UTF_8)
                .replace("ebenyra-recovery-run/1", "ebenyra-recovery-run/2")
                .getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void aPassedRunCountsNothingButWhatAgrees() {
        assertThatCode(() -> SubmittedEvidence.parse(withCounters("PASSED", new long[] {9, 0, 0, 0, 0, 0}, 0)))
                .doesNotThrowAnyException();
        String[] names = {"consistent", "in-flight", "uncertain", "inconclusive", "discrepant", "orphans"};
        for (int i = 1; i < names.length; i++) {
            long[] counters = new long[6];
            counters[0] = 9;
            counters[i] = 1;
            byte[] bad = withCounters("PASSED", counters, 0);
            assertThatThrownBy(() -> SubmittedEvidence.parse(bad))
                    .as("a passed run with " + names[i])
                    .isInstanceOf(Problem.class);
        }
        // A passed run names no finding.
        refused(withCounters("PASSED", new long[] {9, 0, 0, 0, 0, 0}, 1, "finding-1"));
    }

    @Test
    void aRunWithDiscrepanciesLeftNothingUnexaminedAndFoundSomething() {
        assertThatCode(() -> SubmittedEvidence.parse(
                        withCounters("DISCREPANCIES", new long[] {3, 0, 0, 0, 1, 0}, 1, "finding-1")))
                .doesNotThrowAnyException();
        assertThatCode(() -> SubmittedEvidence.parse(
                        withCounters("DISCREPANCIES", new long[] {3, 0, 0, 0, 0, 2}, 2, "finding-1", "finding-2")))
                .doesNotThrowAnyException();
        // A wallet that was neither shown to agree nor to disagree: in flight, uncertain or inconclusive.
        refused(withCounters("DISCREPANCIES", new long[] {3, 1, 0, 0, 1, 0}, 1, "finding-1"));
        refused(withCounters("DISCREPANCIES", new long[] {3, 0, 1, 0, 1, 0}, 1, "finding-1"));
        refused(withCounters("DISCREPANCIES", new long[] {3, 0, 0, 1, 1, 0}, 1, "finding-1"));
        // Nothing discrepant and no orphan is no discrepancy.
        refused(withCounters("DISCREPANCIES", new long[] {3, 0, 0, 0, 0, 0}, 1, "finding-1"));
    }

    @Test
    void theFindingCountIsTheNumberOfFindings() {
        refused(withCounters("DISCREPANCIES", new long[] {3, 0, 0, 0, 1, 0}, 2, "finding-1"));
        refused(withCounters("DISCREPANCIES", new long[] {3, 0, 0, 0, 1, 0}, 0, "finding-1"));
        refused(withCounters("INCONCLUSIVE", new long[] {3, 0, 0, 1, 0, 0}, 1));
        assertThatCode(() -> SubmittedEvidence.parse(withCounters("INCONCLUSIVE", new long[] {3, 0, 0, 1, 0, 0}, 0)))
                .doesNotThrowAnyException();
        assertThatCode(() -> SubmittedEvidence.parse(withCounters("FAILED", new long[] {0, 0, 0, 0, 0, 0}, 0)))
                .doesNotThrowAnyException();
    }

    @Test
    void theSequenceAndTheCountersAreNumbersInTheCanonicalForm() {
        refused(STATE.runWithCounters(0, A, "run-0", 1, "PASSED", new long[] {1, 0, 0, 0, 0, 0}, 0));
        String good = new String(STATE.run(3, A, "run-3", 1, "PASSED"), StandardCharsets.UTF_8);
        for (String bad : List.of(
                good.replace("run-sequence=3", "run-sequence=03"),
                good.replace("run-sequence=3", "run-sequence=-3"),
                good.replace("run-sequence=3", "run-sequence=three"),
                good.replace("consistent=3", "consistent=-1"),
                good.replace("orphans=0", "orphans=01"),
                good.replace("finding-count=0\n", ""),
                good.replace("run-sequence=3\n", ""),
                good.replace("run-sequence=3\nconsistent=3\n", "consistent=3\nrun-sequence=3\n"))) {
            refused(bad.getBytes(StandardCharsets.UTF_8));
        }
    }

    @Test
    void aStatementOfMoreThanAMebibyteIsRefusedBeforeItIsRead() {
        byte[] exactly = new byte[EvidenceLimits.MAX_STATEMENT_BYTES];
        byte[] oversized = new byte[EvidenceLimits.MAX_STATEMENT_BYTES + 1];
        java.util.Arrays.fill(exactly, (byte) 'a');
        java.util.Arrays.fill(oversized, (byte) 'a');
        // The limit is on the size, and both are refused as what they are: not a statement. Only the larger one is
        // refused for its size, before any line of it is read.
        assertThatThrownBy(() -> SubmittedEvidence.parse(oversized)).isInstanceOfSatisfying(Problem.class, problem -> {
            assertThat(problem.code()).isEqualTo("INVALID_EVIDENCE");
            assertThat(problem.getMessage()).contains("too large");
        });
        assertThatThrownBy(() -> SubmittedEvidence.parse(exactly))
                .isInstanceOfSatisfying(
                        Problem.class,
                        problem -> assertThat(problem.getMessage()).doesNotContain("too large"));
        assertThatThrownBy(() -> SubmittedEvidence.parse(new byte[0]))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INVALID_EVIDENCE"));
        assertThatThrownBy(() -> SubmittedEvidence.parseStored(oversized)).isInstanceOf(Problem.class);
    }

    @Test
    void theLargestRunThatReconciliationStatesStaysBelowTheLimit() {
        String[] findings = new String[5000];
        for (int n = 0; n < findings.length; n++) {
            findings[n] = "finding-" + (n + 1);
        }
        byte[] largest = STATE.run(1, A, "run-1", 1, "DISCREPANCIES", findings);
        assertThat(largest.length).isLessThan(EvidenceLimits.MAX_STATEMENT_BYTES);
        EvidenceItem.Run run =
                (EvidenceItem.Run) SubmittedEvidence.parse(largest).item();
        assertThat(run.findingCount()).isEqualTo(5000);
        assertThat(run.findings()).hasSize(5000);
    }
}
