package com.ebenyra.recoverycontrol.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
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
    void aRunOfVersionThreeIsReadAndRendersTheSameBytes() {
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
        assertThat(read.statement().bytes()).startsWith("ebenyra-recovery-run/3\n".getBytes(StandardCharsets.UTF_8));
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

    // ---- ADR-024 slice H1-C ----

    private static final String OPERATION = "00000000-0000-4000-8000-00000000000a";

    private static String text(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    void aRunOfVersionThreeStatesThePendingOperationsItReadAndARunOfVersionTwoStatesNone() {
        byte[] bytes = STATE.runReadingPending(A, "run-7", 1, "PASSED", List.of(OPERATION + "1", OPERATION));
        EvidenceItem.Run run = (EvidenceItem.Run) SubmittedEvidence.parse(bytes).item();
        assertThat(run.pending())
                .isEqualTo(
                        new EvidenceItem.Run.Pending(2, EvidenceFixtures.inventoryDigest(OPERATION, OPERATION + "1")));
        assertThat(SubmittedEvidence.parse(bytes).statement().bytes()).isEqualTo(bytes);
        assertThat(text(bytes)).contains("pending-operations=2\n").contains("pending-operations-digest=");
        // A run/2 is read as it was and states no pending operations: never as a run that read none.
        EvidenceItem.Run two = (EvidenceItem.Run)
                SubmittedEvidence.parse(STATE.run2(A, "run-7", 1, "PASSED")).item();
        assertThat(two.pending()).isNull();
        assertThat(two.legacy()).isFalse();
        // Neither is a run/3 under the type line of a run/2, nor a run/2 under the type line of a run/3.
        refused(bytes(text(bytes).replace("ebenyra-recovery-run/3", "ebenyra-recovery-run/2")));
        refused(bytes(
                text(STATE.run2(A, "run-7", 1, "PASSED")).replace("ebenyra-recovery-run/2", "ebenyra-recovery-run/3")));
    }

    @Test
    void aRunOfVersionThreeRefusesWhatItCannotStandBehind() {
        byte[] none = STATE.run(7, A, "run-7", 1, "PASSED");
        // No pending operation and the digest of something.
        refused(bytes(text(none)
                .replaceFirst(
                        "pending-operations-digest=[0-9a-f]{64}", "pending-operations-digest=" + "a".repeat(64))));
        // A count that is not a number, is signed or has a leading zero, or is beyond the bound.
        for (String count : List.of("-1", "01", "x", "1000000000", "100001", "")) {
            refused(bytes(text(none).replace("pending-operations=0", "pending-operations=" + count)));
        }
        // A digest that is not a digest.
        refused(bytes(
                text(none).replaceFirst("pending-operations-digest=[0-9a-f]{64}", "pending-operations-digest=XYZ")));
        // A field missing, repeated or out of order.
        refused(bytes(text(none).replaceFirst("pending-operations=0\n", "")));
        refused(bytes(text(none).replaceFirst("(pending-operations=0\n)", "$1$1")));
        refused(bytes(
                text(none).replaceFirst("(pending-operations=0\n)(pending-operations-digest=[0-9a-f]{64}\n)", "$2$1")));
    }

    @Test
    void aPassOfVersionTwoStatesItsInventoryAndAPassOfVersionOneStatesNone() {
        String[] lines = {EvidenceFixtures.line(OPERATION, "LEDGER_POST", "UNDISPATCHED", "LEDGER_POST")};
        byte[] bytes = STATE.pass(3, "ALL", 0, 0, 1, EvidenceFixtures.inventoryDigest(lines), 1, 1);
        EvidenceItem.ReassertionPass pass =
                (EvidenceItem.ReassertionPass) SubmittedEvidence.parse(bytes).item();
        assertThat(pass.examination())
                .isEqualTo(
                        new EvidenceItem.ReassertionPass.Examination(1, EvidenceFixtures.inventoryDigest(lines), 1, 1));
        assertThat(pass.key()).isEqualTo("pass/3");
        assertThat(SubmittedEvidence.parse(bytes).statement().bytes()).isEqualTo(bytes);
        assertThat(SubmittedEvidence.parseStored(bytes).digest())
                .isEqualTo(SubmittedEvidence.parse(bytes).digest());
        // A pass/1 is read as it always was, with no inventory.
        EvidenceItem.ReassertionPass one = (EvidenceItem.ReassertionPass)
                SubmittedEvidence.parse(STATE.legacyPass(3, 0)).item();
        assertThat(one.examination()).isNull();
        assertThat(one.key()).isEqualTo("pass/3");
        // Never reinterpreted: the fields of one under the type line of the other.
        refused(bytes(text(bytes).replace("reassertion-pass/2", "reassertion-pass/1")));
        refused(bytes(text(STATE.legacyPass(3, 0)).replace("reassertion-pass/1", "reassertion-pass/2")));
    }

    @Test
    void aPassOfVersionTwoRefusesWhatItCannotStandBehind() {
        String digest = EvidenceFixtures.inventoryDigest("x");
        // Examined more than it began with, and a count or digest that does not say nothing for nothing.
        refused(STATE.pass(3, "ALL", 0, 0, 1, digest, 1, 2));
        // A finished pass (nothing applied, nothing to retry) examined every operation that it began with.
        refused(STATE.pass(3, "ALL", 0, 0, 2, digest, 2, 1));
        refused(STATE.pass(3, "ALL", 0, 0, 2, digest, 2, 0));
        assertThatCode(() -> SubmittedEvidence.parse(STATE.pass(3, "ALL", 1, 0, 2, digest, 2, 1)))
                .doesNotThrowAnyException();
        assertThatCode(() -> SubmittedEvidence.parse(STATE.pass(3, "ALL", 0, 1, 2, digest, 2, 1)))
                .doesNotThrowAnyException();
        refused(STATE.pass(3, "ALL", 0, 0, 0, digest, 0, 0));
        refused(STATE.pass(3, "ALL", 0, 0, 100_001, digest, 0, 0));
        refused(STATE.pass(3, "ALL", 0, 0, 1, digest, 100_001, 1));
        refused(STATE.pass(3, "ALL", 0, 0, 1, "XYZ", 1, 1));
        byte[] good = STATE.pass(3, "ALL", 0, 0, 1, digest, 1, 1);
        for (String count : List.of("-1", "01", "x", "")) {
            refused(bytes(text(good).replace("inventory-count=1", "inventory-count=" + count)));
        }
        // A field missing or out of order.
        refused(bytes(text(good).replaceFirst("examined=1\n", "")));
        refused(bytes(text(good).replaceFirst("(unfinished-after=1\n)(examined=1\n)", "$2$1")));
        // The pass is a number and the scope ALL or one scope.
        refused(bytes(text(good).replace("scope=ALL", "scope=a:b")));
    }

    @Test
    void anOperationIsReadAndRendersTheSameBytes() {
        byte[] bytes = STATE.operation(2, OPERATION, A, "DEPOSIT", "LEDGER_POST", "DONE", "CONFIRMED");
        EvidenceItem.ReassertionOperation operation = (EvidenceItem.ReassertionOperation)
                SubmittedEvidence.parse(bytes).item();
        assertThat(operation.pass()).isEqualTo(2);
        assertThat(operation.operation()).isEqualTo(OPERATION);
        assertThat(operation.scope()).isEqualTo(A);
        assertThat(operation.type()).isEqualTo("DEPOSIT");
        assertThat(operation.operationClass()).isEqualTo(EvidenceItem.ReassertionOperation.OperationClass.CONFIRMED);
        assertThat(operation.terminal()).isTrue();
        assertThat(operation.line()).isEqualTo(OPERATION + ":LEDGER_POST:CONFIRMED:DONE");
        assertThat(operation.key()).isEqualTo("operation/2/" + OPERATION);
        assertThat(operation.submitter()).isEqualTo(EvidenceItem.Submitter.TRANSACTIONS);
        assertThat(SubmittedEvidence.parse(bytes).statement().bytes()).isEqualTo(bytes);
        assertThat(SubmittedEvidence.parseStored(bytes).digest())
                .isEqualTo(SubmittedEvidence.parse(bytes).digest());
        // Only while the incident reasserts.
        for (RecoveryPhase phase : RecoveryPhase.values()) {
            assertThat(operation.acceptedIn(phase)).isEqualTo(phase == RecoveryPhase.REASSERTING);
        }
    }

    @Test
    void anOperationRefusesWhatItCannotStandBehind() {
        byte[] good = STATE.operation(2, OPERATION, A, "DEPOSIT", "LEDGER_POST", "LEDGER_POST", "UNDISPATCHED");
        assertThatCode(() -> SubmittedEvidence.parse(good)).doesNotThrowAnyException();
        // An unknown class or step, and a type or scope in no form.
        refused(bytes(text(good).replace("class=UNDISPATCHED", "class=SOMETHING")));
        refused(bytes(text(good).replace("step-after=LEDGER_POST", "step-after=NOWHERE")));
        refused(bytes(text(good).replace("step-before=LEDGER_POST", "step-before=NOWHERE")));
        refused(bytes(text(good).replace("type=DEPOSIT", "type=deposit")));
        refused(bytes(text(good).replace("scope=" + A, "scope=a:b")));
        refused(bytes(text(good).replace("receipts-digest=", "receipts-digest=X")));
        // At DONE exactly when CONFIRMED: neither alone.
        refused(STATE.operation(2, OPERATION, A, "DEPOSIT", "LEDGER_POST", "DONE", "UNDISPATCHED"));
        refused(STATE.operation(2, OPERATION, A, "DEPOSIT", "LEDGER_POST", "LEDGER_POST", "CONFIRMED"));
        // A field missing, repeated or out of order, and a name that holds a separator.
        refused(bytes(text(good).replaceFirst("receipts-digest=[0-9a-f]{64}\n", "")));
        refused(bytes(text(good).replaceFirst("(type=DEPOSIT\n)(step-before=LEDGER_POST\n)", "$2$1")));
        refused(STATE.operation(2, "a:b", A, "DEPOSIT", "LEDGER_POST", "LEDGER_POST", "UNDISPATCHED"));
        refused(bytes(text(good).replace("pass=2", "pass=-2")));
    }

    @Test
    void anOperationIsTerminalOnlyWhenFinishedOrRejected() {
        for (EvidenceItem.ReassertionOperation.OperationClass operationClass :
                EvidenceItem.ReassertionOperation.OperationClass.values()) {
            String after = operationClass == EvidenceItem.ReassertionOperation.OperationClass.CONFIRMED
                    ? "DONE"
                    : "LEDGER_POST";
            EvidenceItem.ReassertionOperation operation = (EvidenceItem.ReassertionOperation) SubmittedEvidence.parse(
                            STATE.operation(1, OPERATION, A, "DEPOSIT", "LEDGER_POST", after, operationClass.name()))
                    .item();
            assertThat(operation.terminal())
                    .as(operationClass.name())
                    .isEqualTo(operationClass == EvidenceItem.ReassertionOperation.OperationClass.CONFIRMED
                            || operationClass == EvidenceItem.ReassertionOperation.OperationClass.DEFINITIVE_REFUSAL);
        }
    }
}
