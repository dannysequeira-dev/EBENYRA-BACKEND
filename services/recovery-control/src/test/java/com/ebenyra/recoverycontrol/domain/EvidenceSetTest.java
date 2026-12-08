package com.ebenyra.recoverycontrol.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.platform.core.Digests;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.recoverycontrol.EvidenceFixtures;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** Which evidence is complete enough to be authorized, and what its digest covers. */
class EvidenceSetTest {

    private static final UUID INCIDENT = UUID.fromString("00000000-0000-4000-8000-0000000000e1");
    private static final EvidenceFixtures STATE = new EvidenceFixtures(INCIDENT, 3);

    private static EvidenceSet set(byte[]... statements) {
        List<EvidenceEntry> entries = new ArrayList<>();
        for (byte[] statement : statements) {
            entries.add(new EvidenceEntry(SubmittedEvidence.parse(statement), entries.size() + 1));
        }
        return new EvidenceSet(entries);
    }

    private static final byte[] DONE = STATE.pass(1, 0);
    private static final byte[] PASSED = STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "PASSED");

    private static void assertIncomplete(String reason, ThrowingCallable attempt) {
        assertThatThrownBy(attempt)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("EVIDENCE_INCOMPLETE"))
                .hasMessageContaining(reason);
    }

    @Test
    void aFinishedReassertionWithAPassedRunIsEligible() {
        assertThatCode(() -> set(DONE, PASSED).requireEligible()).doesNotThrowAnyException();
    }

    @Test
    void whatIsMissingIsNeverEligible() {
        assertIncomplete("no pass", () -> set(PASSED).requireEligible());
        assertIncomplete(
                "still made progress", () -> set(STATE.pass(1, 2), PASSED).requireEligible());
        // A later pass with progress reopens reassertion, whatever came before.
        assertIncomplete(
                "still made progress", () -> set(DONE, STATE.pass(2, 1), PASSED).requireEligible());
        assertIncomplete("No reconciliation run", () -> set(DONE).requireEligible());
        assertIncomplete(
                "not escalated",
                () -> set(STATE.step("wallet", "op-1", "ESCALATED"), DONE, PASSED)
                        .requireEligible());
        assertIncomplete(
                "not reviewed",
                () -> set(STATE.escalation("e-1", "wallet", "op-1"), DONE, PASSED)
                        .requireEligible());
        assertThatCode(() -> set(STATE.escalation("e-1", "wallet", "op-1"), DONE, PASSED, STATE.review("e-1"))
                        .requireEligible())
                .doesNotThrowAnyException();
    }

    @Test
    void anUnresolvedDiscrepancyOrAFailedValidationIsNeverEligible() {
        byte[] discrepant = STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-1", "finding-2");
        assertIncomplete("DISCREPANCIES", () -> set(DONE, discrepant).requireEligible());
        assertIncomplete(
                "DISCREPANCIES",
                () -> set(DONE, discrepant, STATE.quarantine("finding-1"), STATE.applied("finding-1"))
                        .requireEligible());
        assertThatCode(() -> set(
                                DONE,
                                discrepant,
                                STATE.quarantine("finding-1"),
                                STATE.quarantine("finding-2"),
                                STATE.applied("finding-1"),
                                STATE.applied("finding-2"))
                        .requireEligible())
                .doesNotThrowAnyException();
        for (String status : List.of("INCONCLUSIVE", "FAILED")) {
            byte[] bad = STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, status);
            assertIncomplete(status, () -> set(DONE, PASSED, bad).requireEligible());
            // Every scope needs its own good newest run.
            assertIncomplete(
                    status,
                    () -> set(DONE, STATE.run(EvidenceFixtures.SCOPE_B, "run-4", 1, status), PASSED)
                            .requireEligible());
        }
        // Only a later run of the same scope replaces one.
        assertThatCode(() -> set(
                                DONE,
                                STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, "FAILED"),
                                STATE.run(EvidenceFixtures.SCOPE_A, "run-4", 1, "PASSED"))
                        .requireEligible())
                .doesNotThrowAnyException();
    }

    @Test
    void theNewestRunIsTheOneWithTheHighestSequenceNeverTheOneThatArrivedLast() {
        byte[] newer = STATE.run(EvidenceFixtures.SCOPE_A, "run-4", 1, "PASSED");
        byte[] older = STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, "FAILED");
        // The older run arrives last and must not replace the newer one.
        assertThatCode(() -> set(DONE, newer, older).requireEligible()).doesNotThrowAnyException();
        // And the reverse: the newer failed run arrives first, the older passed run last.
        assertIncomplete(
                "FAILED",
                () -> set(
                                DONE,
                                STATE.run(EvidenceFixtures.SCOPE_A, "run-6", 1, "FAILED"),
                                STATE.run(EvidenceFixtures.SCOPE_A, "run-5", 1, "PASSED"))
                        .requireEligible());
        // A finding of the older run is not current, whatever the order of arrival.
        byte[] discrepant = STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-1");
        assertThatThrownBy(() -> set(DONE, STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, "PASSED"), discrepant)
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.quarantine("finding-1"))
                                .item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_CURRENT"));
    }

    private static EvidenceSet stored(byte[]... statements) {
        List<EvidenceEntry> entries = new ArrayList<>();
        for (byte[] statement : statements) {
            entries.add(new EvidenceEntry(SubmittedEvidence.parseStored(statement), entries.size() + 1));
        }
        return new EvidenceSet(entries);
    }

    @Test
    void aLegacyRunThatWasKeptEarlierIsReadAndNeverCounts() {
        byte[] legacyPassed = STATE.legacyRun(EvidenceFixtures.SCOPE_A, "run-1", 1, "PASSED");
        byte[] legacyDiscrepant = STATE.legacyRun(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-1");

        // It is read, so the incident stays readable, and it is a legacy run.
        assertThat(((EvidenceItem.Run)
                                SubmittedEvidence.parseStored(legacyPassed).item())
                        .legacy())
                .isTrue();
        // A legacy pass is no pass: the evidence is incomplete.
        assertIncomplete("legacy", () -> stored(DONE, legacyPassed).requireEligible());
        assertIncomplete("legacy", () -> stored(DONE, legacyDiscrepant).requireEligible());
        // It also never counts for a scope that a run/2 covers elsewhere.
        assertIncomplete(
                "legacy",
                () -> stored(DONE, legacyPassed, STATE.run(EvidenceFixtures.SCOPE_B, "run-3", 1, "PASSED"))
                        .requireEligible());
        // It does not hide a run/2 of its own scope, whichever arrived last: a run/2 is the newest.
        assertThatCode(() -> stored(DONE, STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, "PASSED"), legacyPassed)
                        .requireEligible())
                .doesNotThrowAnyException();
        // Nothing is quarantined for a finding that only a legacy run names.
        assertThatThrownBy(() -> stored(DONE, legacyDiscrepant)
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.quarantine("finding-1"))
                                .item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_CURRENT"));
        // The incident stays readable: its document is still computed.
        assertThat(stored(DONE, legacyPassed)
                        .document(INCIDENT, new RecoveryEpoch(3), RestoreDeclaration.nothing(), "7:" + "b".repeat(64)))
                .contains("run=" + EvidenceFixtures.SCOPE_A + ":run-1:RECOVERY:3:PASSED:");
    }

    @Test
    void aQuarantineResolvesAFindingOnlyWhenItEqualsTheProposalOfTheRun() {
        byte[] discrepant = STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-1");
        String other = Digests.sha256Hex("other");
        for (byte[] wrong : List.of(
                STATE.quarantine(
                        "finding-1", "OPERATION", "somebody-else", "operation-finding-1", digestOf("finding-1")),
                STATE.quarantine(
                        "finding-1", "OPERATION", "subject-finding-1", "a-random-operation", digestOf("finding-1")),
                STATE.quarantine("finding-1", "OPERATION", "subject-finding-1", "operation-finding-1", other),
                STATE.quarantine(
                        "finding-1",
                        "RESERVATION",
                        "subject-finding-1",
                        "operation-finding-1",
                        digestOf("finding-1")))) {
            String stated =
                    ((EvidenceItem.Quarantine) SubmittedEvidence.parse(wrong).item()).proposal();
            assertIncomplete(
                    "proposal",
                    () -> set(DONE, discrepant, wrong, STATE.applied("finding-1", stated))
                            .requireEligible());
            assertThatThrownBy(() -> set(DONE, discrepant)
                            .requireQuarantinable(SubmittedEvidence.parse(wrong).item()))
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_MISMATCH"));
        }
        assertThatCode(() -> set(DONE, discrepant)
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.quarantine("finding-1"))
                                .item()))
                .doesNotThrowAnyException();
    }

    private static String digestOf(String text) {
        return Digests.sha256Hex(text);
    }

    @Test
    void aLostEffectOfASucceededOperationCannotBecomeEligibleThroughQuarantineAlone() {
        byte[] lost = STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-1!");

        assertIncomplete(
                "finding-1",
                () -> set(DONE, lost, STATE.quarantine("finding-1"), STATE.applied("finding-1"))
                        .requireEligible());
        assertThatThrownBy(() -> set(DONE, lost)
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.quarantine("finding-1"))
                                .item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_ALLOWED"));
        // Only a later run that no longer finds it replaces the run.
        assertThatCode(() -> set(DONE, lost, PASSED, STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, "PASSED"))
                        .requireEligible())
                .doesNotThrowAnyException();
    }

    @Test
    void aQuarantineForAFindingNoRunNamesIsRefused() {
        assertThatThrownBy(() -> set(DONE, PASSED)
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.quarantine("finding-9"))
                                .item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_WITHOUT_FINDING"));
    }

    @Test
    void aKeptQuarantineThatTransactionsDidNotStateAsAppliedBlocksEligibility() {
        byte[] discrepant = STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-1");

        assertIncomplete(
                "did not state that it applied",
                () -> set(DONE, discrepant, STATE.quarantine("finding-1")).requireEligible());
        // An applied statement for another proposal does not count either.
        assertIncomplete(
                "did not state that it applied",
                () -> set(DONE, discrepant, STATE.quarantine("finding-1"), STATE.applied("finding-1", digestOf("x")))
                        .requireEligible());
        // A kept quarantine of a run that a later run superseded still has to be applied.
        assertIncomplete(
                "did not state that it applied",
                () -> set(
                                DONE,
                                discrepant,
                                STATE.quarantine("finding-1"),
                                STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, "PASSED"))
                        .requireEligible());
        assertThatCode(() -> set(DONE, discrepant, STATE.quarantine("finding-1"), STATE.applied("finding-1"))
                        .requireEligible())
                .doesNotThrowAnyException();
    }

    @Test
    void anAppliedStatementNamesAQuarantineThatIsKeptAndEqualsIt() {
        byte[] discrepant = STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-1");

        assertThatThrownBy(() -> set(DONE, discrepant)
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.applied("finding-1"))
                                .item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_KEPT"));
        assertThatThrownBy(() -> set(DONE, discrepant, STATE.quarantine("finding-1"))
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.applied("finding-1", digestOf("x")))
                                .item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_KEPT"));
        assertThatCode(() -> set(DONE, discrepant, STATE.quarantine("finding-1"))
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.applied("finding-1"))
                                .item()))
                .doesNotThrowAnyException();
    }

    @Test
    void aQuarantineIsAcceptedOnlyWhileReconcilingAndItsAppliedStatementAlsoWhileAwaiting() {
        EvidenceItem quarantine =
                SubmittedEvidence.parse(STATE.quarantine("finding-1")).item();
        EvidenceItem applied =
                SubmittedEvidence.parse(STATE.applied("finding-1")).item();
        for (RecoveryPhase phase : RecoveryPhase.values()) {
            assertThat(quarantine.acceptedIn(phase))
                    .as("quarantine in " + phase)
                    .isEqualTo(phase == RecoveryPhase.RECONCILING);
            assertThat(applied.acceptedIn(phase))
                    .as("applied in " + phase)
                    .isEqualTo(phase == RecoveryPhase.RECONCILING || phase == RecoveryPhase.AWAITING_AUTHORIZATION);
        }
    }

    @Test
    void onlyAFindingOfTheNewestRunOfItsScopeWithDiscrepanciesCanBeQuarantined() {
        EvidenceItem item =
                SubmittedEvidence.parse(STATE.quarantine("finding-1")).item();
        byte[] old = STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "DISCREPANCIES", "finding-1");

        // A later run of the scope supersedes the earlier one, passed or not.
        for (byte[] later : List.of(
                STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "PASSED"),
                STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "FAILED"),
                STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "INCONCLUSIVE"),
                STATE.run(EvidenceFixtures.SCOPE_A, "run-2", 1, "DISCREPANCIES", "finding-2"))) {
            assertThatThrownBy(() -> set(DONE, old, later).requireQuarantinable(item))
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_CURRENT"));
        }
        // Another scope does not supersede it, and the finding of a run that failed is no finding to resolve.
        assertThatCode(() -> set(DONE, old, STATE.run(EvidenceFixtures.SCOPE_B, "run-2", 1, "PASSED"))
                        .requireQuarantinable(item))
                .doesNotThrowAnyException();
        for (String status : List.of("FAILED", "INCONCLUSIVE")) {
            assertThatThrownBy(() -> set(DONE, STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, status, "finding-1"))
                            .requireQuarantinable(item))
                    .isInstanceOfSatisfying(
                            Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_CURRENT"));
        }
    }

    @Test
    void aQuarantineThatStatesAnotherScopeThanTheRunIsRefusedAndNeverResolvesTheFinding() {
        byte[] discrepant = STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "DISCREPANCIES", "finding-1");
        byte[] elsewhere = STATE.quarantine(
                "finding-1",
                "OPERATION",
                "subject-finding-1",
                "operation-finding-1",
                digestOf("finding-1"),
                EvidenceFixtures.SCOPE_B);

        assertThatThrownBy(() -> set(DONE, discrepant)
                        .requireQuarantinable(SubmittedEvidence.parse(elsewhere).item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_MISMATCH"));
        assertIncomplete(
                "proposal",
                () -> set(DONE, discrepant, elsewhere, STATE.applied("finding-1"))
                        .requireEligible());
    }

    @Test
    void aSubjectWithAKeptQuarantineIsNotQuarantinedAgainWithAnotherOperationOrIntent() {
        byte[] discrepant =
                STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "DISCREPANCIES", "finding-1", "finding-2@finding-1");
        EvidenceItem other = SubmittedEvidence.parse(STATE.quarantine(
                        "finding-2", "OPERATION", "subject-finding-1", "operation-finding-2", digestOf("finding-2")))
                .item();

        assertThatThrownBy(() ->
                        set(DONE, discrepant, STATE.quarantine("finding-1")).requireQuarantinable(other))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_CONFLICT"));
        assertThatCode(() -> set(DONE, discrepant).requireQuarantinable(other)).doesNotThrowAnyException();
    }

    /**
     * One discrepant wallet with a finding that is quarantined and applied, and one wallet that could not be
     * examined: Reconciliation states such a run INCONCLUSIVE, and it is never eligible, however completely its
     * findings are quarantined.
     */
    @Test
    void aRunThatLeftAWalletUnexaminedIsNeverEligibleEvenWhenItsFindingsAreQuarantined() {
        byte[] mixed = STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "INCONCLUSIVE", "finding-1");

        assertIncomplete(
                "INCONCLUSIVE",
                () -> set(DONE, mixed, STATE.quarantine("finding-1"), STATE.applied("finding-1"))
                        .requireEligible());
        assertThatThrownBy(() -> set(DONE, mixed)
                        .requireQuarantinable(SubmittedEvidence.parse(STATE.quarantine("finding-1"))
                                .item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("QUARANTINE_NOT_CURRENT"));
    }

    @Test
    void aPassOverOneScopeNeverEndsReassertionForTheWholeDeployment() {
        assertIncomplete(
                "covered only",
                () -> set(STATE.pass(1, "tenant.book", 0, 0), PASSED).requireEligible());
        assertIncomplete(
                "covered only",
                () -> set(STATE.pass(1, 0), STATE.pass(2, "tenant.book", 0, 0), PASSED)
                        .requireEligible());
        assertThatCode(() -> set(STATE.pass(1, "tenant.book", 0, 0), STATE.pass(2, 0), PASSED)
                        .requireEligible())
                .doesNotThrowAnyException();
    }

    @Test
    void aPassThatStillHasStepsToRetryEndsNothing() {
        assertIncomplete("retry", () -> set(STATE.pass(1, "ALL", 0, 2), PASSED).requireEligible());
        assertIncomplete(
                "retry", () -> set(DONE, STATE.pass(2, "ALL", 0, 1), PASSED).requireEligible());
        assertThatCode(() -> set(STATE.pass(1, "ALL", 0, 2), STATE.pass(2, "ALL", 1, 0), STATE.pass(3, 0), PASSED)
                        .requireEligible())
                .doesNotThrowAnyException();
    }

    @Test
    void anEscalationThatALaterPassSupersededNoLongerStandsAndNeedsNoReview() {
        byte[] escalation = STATE.escalation("e-1", "ledger", "op-1");
        byte[] resolved = STATE.resolution("e-1", 2);

        assertThatCode(() -> set(escalation, resolved, STATE.pass(2, 0), PASSED).requireEligible())
                .doesNotThrowAnyException();
        // The last pass lists the escalations that stand: none, once it is superseded.
        assertThatCode(() -> set(escalation, resolved, STATE.pass(2, 0)).requireReassertionFinished())
                .doesNotThrowAnyException();
        assertIncomplete(
                "does not list",
                () -> set(escalation, resolved, STATE.pass(2, 0, "e-1")).requireReassertionFinished());
        // Without the resolution it stands and is not reviewed.
        assertIncomplete(
                "not reviewed", () -> set(escalation, STATE.pass(2, 0), PASSED).requireEligible());
        // A resolution names an escalation that exists, and the escalation itself stays in the evidence.
        assertThatThrownBy(() -> set(DONE)
                        .requireReviewable(SubmittedEvidence.parse(resolved).item()))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INVALID_EVIDENCE"));
        assertThat(set(escalation, resolved).entries()).hasSize(2);
    }

    @Test
    void aPassListsExactlyTheEscalationsThatStand() {
        byte[] escalation = STATE.escalation("e-1", "ledger", "op-1");
        assertThatCode(() -> set(escalation, STATE.pass(1, 0, "e-1")).requireReassertionFinished())
                .doesNotThrowAnyException();
        assertIncomplete(
                "does not list", () -> set(escalation, STATE.pass(1, 0)).requireReassertionFinished());
        assertIncomplete(
                "does not list", () -> set(escalation, STATE.pass(1, 0, "e-2")).requireReassertionFinished());
        assertIncomplete("does not list", () -> set(STATE.pass(1, 0, "e-1")).requireReassertionFinished());
    }

    @Test
    void theDigestCoversTheBindingAndEveryItemInAnyOrderOfArrival() {
        RestoreDeclaration declared = new RestoreDeclaration(
                new CheckpointSequence(1), "a".repeat(64), java.util.Set.of(Participant.WALLET, Participant.LEDGER));
        EvidenceSet items = set(DONE, PASSED, STATE.quarantine("finding-1"));
        String digest = items.digest(INCIDENT, new RecoveryEpoch(3), declared, "7:" + "b".repeat(64));

        List<EvidenceEntry> reversed = new ArrayList<>(items.entries());
        Collections.reverse(reversed);
        assertThat(new EvidenceSet(reversed).digest(INCIDENT, new RecoveryEpoch(3), declared, "7:" + "b".repeat(64)))
                .isEqualTo(digest);
        assertThat(items.document(INCIDENT, new RecoveryEpoch(3), declared, "7:" + "b".repeat(64)))
                .startsWith("ebenyra-recovery-evidence/1\nincident=" + INCIDENT + "\nepoch=3\n")
                .contains("\nrestored-services=ledger+wallet\n")
                .contains("\nrun=" + EvidenceFixtures.SCOPE_A + ":run-1:RECOVERY:3:PASSED:");

        assertThat(List.of(
                        items.digest(INCIDENT, new RecoveryEpoch(4), declared, "7:" + "b".repeat(64)),
                        items.digest(INCIDENT, new RecoveryEpoch(3), declared, "8:" + "b".repeat(64)),
                        items.digest(
                                INCIDENT, new RecoveryEpoch(3), RestoreDeclaration.nothing(), "7:" + "b".repeat(64)),
                        set(DONE, PASSED).digest(INCIDENT, new RecoveryEpoch(3), declared, "7:" + "b".repeat(64)),
                        set(DONE, PASSED, STATE.quarantine("finding-1"), STATE.step("wallet", "op-1", "APPLIED"))
                                .digest(INCIDENT, new RecoveryEpoch(3), declared, "7:" + "b".repeat(64))))
                .doesNotHaveDuplicates()
                .doesNotContain(digest);
    }

    @Test
    void onlyCanonicalBoundEvidenceIsRead() {
        String good = new String(PASSED, StandardCharsets.UTF_8);
        for (String bad : List.of(
                good + "\n",
                good.replace("mode=RECOVERY", "mode=ROUTINE"),
                good.replace("status=PASSED", "status=GREEN"),
                good + "finding=finding-1\n",
                good.replace("status=PASSED", "status=DISCREPANCIES"),
                good.replace("epoch=3", "epoch=03"),
                good.replace("scope=" + EvidenceFixtures.SCOPE_A, "scope=a:b"),
                good.replace("ebenyra-recovery-run/2", "ebenyra-recovery-run/3"),
                good.replace(INCIDENT.toString(), "1-2-3-4-5"),
                "")) {
            assertThatThrownBy(() -> SubmittedEvidence.parse(bad.getBytes(StandardCharsets.UTF_8)))
                    .as(bad)
                    .isInstanceOf(Problem.class);
        }
        assertThat(SubmittedEvidence.parse(PASSED).statement().bytes()).isEqualTo(Arrays.copyOf(PASSED, PASSED.length));
    }
}
