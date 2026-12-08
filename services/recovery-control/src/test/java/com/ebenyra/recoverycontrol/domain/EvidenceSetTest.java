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
            entries.add(EvidenceEntry.of(SubmittedEvidence.parse(statement), entries.size() + 1));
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
            entries.add(EvidenceEntry.of(SubmittedEvidence.parseStored(statement), entries.size() + 1));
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

    private static final RecoveryEpoch EPOCH = new RecoveryEpoch(3);

    private static RestoreDeclaration declaring(String... scopes) {
        return new RestoreDeclaration(
                new CheckpointSequence(1),
                "a".repeat(64),
                java.util.Set.of(Participant.WALLET),
                RestoreDeclaration.scopesOf(scopes.length == 0 ? null : List.of(scopes)));
    }

    private static void assertCode(String code, ThrowingCallable attempt) {
        assertThatThrownBy(attempt)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    private static byte[] run(String scope, String runId, long checkpoint) {
        return STATE.run(scope, runId, checkpoint, "PASSED");
    }

    @Test
    void withoutADeclaredListTheScopesThatHaveARunAreTheScopesThatCountAndN3StaysOpen() {
        // One of two scopes was run and nothing says that the other exists: eligible, as it always was.
        assertThatCode(() -> set(DONE, PASSED).requireEligible(declaring(), EPOCH))
                .doesNotThrowAnyException();
        assertThatCode(() -> set(DONE, PASSED).requireEligible()).doesNotThrowAnyException();
        assertThat(declaring().coverage()).isEqualTo("UNDECLARED");
        assertThat(declaring(EvidenceFixtures.SCOPE_A).coverage()).isEqualTo("DECLARED");
    }

    @Test
    void everyDeclaredScopeNeedsANewestRunThatCountsForTheCheckpointAndTheEpoch() {
        RestoreDeclaration both = declaring(EvidenceFixtures.SCOPE_B, EvidenceFixtures.SCOPE_A);
        byte[] a = run(EvidenceFixtures.SCOPE_A, "run-1", 1);
        byte[] b = run(EvidenceFixtures.SCOPE_B, "run-2", 1);
        assertThatCode(() -> set(DONE, a, b).requireEligible(both, EPOCH)).doesNotThrowAnyException();

        // Partial recovery, and a scope that was never run.
        assertCode("SCOPE_NOT_EXAMINED", () -> set(DONE, a).requireEligible(both, EPOCH));
        assertCode("SCOPE_NOT_EXAMINED", () -> set(DONE, b).requireEligible(both, EPOCH));
        // No run at all is not examined either, and says which scope is meant.
        assertThatThrownBy(() -> set(DONE).requireEligible(both, EPOCH))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("SCOPE_NOT_EXAMINED"))
                .hasMessageContaining(EvidenceFixtures.SCOPE_A);
        // The newest run decides, not the oldest: an older run that counts is no cover for a newer one that does not.
        byte[] newerFor = STATE.run(3, EvidenceFixtures.SCOPE_B, "run-9", 2, "PASSED");
        assertCode("SCOPE_NOT_EXAMINED", () -> set(DONE, a, b, newerFor).requireEligible(both, EPOCH));
        // A legacy run never counts as examining a scope.
        assertCode(
                "SCOPE_NOT_EXAMINED",
                () -> stored(DONE, a, STATE.legacyRun(EvidenceFixtures.SCOPE_B, "run-2", 1, "PASSED"))
                        .requireEligible(both, EPOCH));
        // Whatever a newest run of a declared scope leaves unresolved still blocks.
        assertIncomplete(
                "DISCREPANCIES",
                () -> set(DONE, a, STATE.run(EvidenceFixtures.SCOPE_B, "run-2", 1, "DISCREPANCIES", "finding-1"))
                        .requireEligible(both, EPOCH));
    }

    @Test
    void aNewestRunOfAnotherCheckpointOrEpochIsStaleAndDoesNotCount() {
        RestoreDeclaration declared = declaring(EvidenceFixtures.SCOPE_A);
        // Stated for another checkpoint than the declared one.
        assertThatThrownBy(() -> set(DONE, STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 2, "PASSED"))
                        .requireEligible(declared, EPOCH))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("SCOPE_NOT_EXAMINED"))
                .hasMessageContaining("stale");
        // Stated under another epoch than the incident's.
        byte[] earlier = new EvidenceFixtures(INCIDENT, 2).run(EvidenceFixtures.SCOPE_A, "run-1", 1, "PASSED");
        assertThatThrownBy(() -> set(DONE, earlier).requireEligible(declared, EPOCH))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("SCOPE_NOT_EXAMINED"))
                .hasMessageContaining("stale");
        // The same run under the right checkpoint and epoch counts.
        assertThatCode(() -> set(DONE, PASSED).requireEligible(declared, EPOCH)).doesNotThrowAnyException();
    }

    @Test
    void aRunOfAScopeThatTheRestoreDidNotDeclareIsNeverEligibleEvenIfItReachedTheSet() {
        RestoreDeclaration declared = declaring(EvidenceFixtures.SCOPE_A);
        assertCode(
                "SCOPE_UNEXPECTED",
                () -> set(DONE, PASSED, run(EvidenceFixtures.SCOPE_B, "run-2", 1))
                        .requireEligible(declared, EPOCH));
    }

    @Test
    void aBreachOfALimitMakesTheIncidentIneligibleWhateverElseIsKept() {
        // The refused evidence is not in the set, so a set that looks complete is still not eligible.
        EvidenceSet complete = set(DONE, PASSED);
        EvidenceSet breached = new EvidenceSet(complete.entries(), null, 1);
        assertCode("EVIDENCE_LIMIT", breached::requireEligible);
        assertCode("EVIDENCE_LIMIT", () -> breached.requireEligible(declaring(), EPOCH));
    }

    @Test
    void aTicketAboveTheNewestKeptRunOfItsScopeIsARunStillOutstandingAndNeverEligible() {
        EvidenceSet kept = set(DONE, PASSED);
        String scopeA = EvidenceFixtures.SCOPE_A;
        // The newest kept run holds the highest ticket: eligible.
        assertThatCode(() -> new EvidenceSet(kept.entries(), null, 0, java.util.Map.of(scopeA, 1L)).requireEligible())
                .doesNotThrowAnyException();
        // A later ticket was issued and its run is not kept.
        assertIncomplete(
                "still outstanding for scope " + scopeA,
                () -> new EvidenceSet(kept.entries(), null, 0, java.util.Map.of(scopeA, 2L)).requireEligible());
        // A ticket of a scope that has no run at all.
        assertIncomplete(
                "still outstanding for scope " + EvidenceFixtures.SCOPE_B,
                () -> new EvidenceSet(
                                kept.entries(), null, 0, java.util.Map.of(scopeA, 1L, EvidenceFixtures.SCOPE_B, 1L))
                        .requireEligible());
        // A run that no ticket accounts for does not pass either, when the tickets are consulted.
        assertIncomplete(
                "still outstanding for scope " + scopeA,
                () -> new EvidenceSet(kept.entries(), null, 0, java.util.Map.of()).requireEligible());
        // The same with a declared list.
        assertIncomplete(
                "still outstanding for scope " + scopeA,
                () -> new EvidenceSet(kept.entries(), null, 0, java.util.Map.of(scopeA, 2L))
                        .requireEligible(declaring(scopeA), EPOCH));
    }

    @Test
    void theDocumentOfADeclaredListHasOneMoreLineAndNothingElseChanges() {
        EvidenceSet items = set(DONE, PASSED, run(EvidenceFixtures.SCOPE_B, "run-2", 1));
        String head = "7:" + "b".repeat(64);
        String without = items.document(INCIDENT, EPOCH, declaring(), head);
        String with =
                items.document(INCIDENT, EPOCH, declaring(EvidenceFixtures.SCOPE_B, EvidenceFixtures.SCOPE_A), head);
        assertThat(without).doesNotContain("scopes=");
        assertThat(with)
                .contains("\nrestored-services=wallet\nscopes=" + EvidenceFixtures.SCOPE_A + ","
                        + EvidenceFixtures.SCOPE_B + "\ncontrol-head-at-freeze=");
        assertThat(with.replace("scopes=" + EvidenceFixtures.SCOPE_A + "," + EvidenceFixtures.SCOPE_B + "\n", ""))
                .isEqualTo(without);
        assertThat(items.digest(INCIDENT, EPOCH, declaring(), head))
                .isNotEqualTo(items.digest(INCIDENT, EPOCH, declaring(EvidenceFixtures.SCOPE_A), head))
                .isNotEqualTo(items.digest(
                        INCIDENT, EPOCH, declaring(EvidenceFixtures.SCOPE_A, EvidenceFixtures.SCOPE_B), head));
        assertThat(with).startsWith("ebenyra-recovery-evidence/1\n");
    }

    /**
     * What an authority does: it reads only the statements, line by line, and builds the document of the format
     * itself. The set that the control plane decides with holds no statement, and both must give the same bytes.
     */
    private static String recomputed(List<byte[]> statements, RestoreDeclaration declared, String head) {
        List<String> runs = new ArrayList<>();
        List<String> quarantines = new ArrayList<>();
        List<String> steps = new ArrayList<>();
        List<String> escalations = new ArrayList<>();
        List<String> resolved = new ArrayList<>();
        List<String> items = new ArrayList<>();
        for (byte[] statement : statements) {
            List<String> lines =
                    new String(statement, StandardCharsets.UTF_8).lines().toList();
            java.util.Map<String, String> field = new java.util.HashMap<>();
            lines.stream()
                    .skip(1)
                    .forEach(line -> field.putIfAbsent(
                            line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1)));
            String type = lines.getFirst().substring("ebenyra-recovery-".length());
            String digest = Digests.sha256Hex(statement);
            switch (type.substring(0, type.indexOf('/'))) {
                case "run" -> {
                    runs.add(String.join(
                            ":",
                            field.get("scope"),
                            field.get("run-id"),
                            "RECOVERY",
                            field.get("epoch"),
                            field.get("status"),
                            field.get("run-digest")));
                    items.add("RUN:" + field.get("scope") + "/" + field.get("run-id") + ":" + digest);
                }
                case "quarantine" -> {
                    quarantines.add(String.join(
                            ":",
                            field.get("category"),
                            field.get("subject"),
                            field.get("expected-operation"),
                            field.get("intent-hash"),
                            field.get("finding-id")));
                    items.add("QUARANTINE:" + field.get("finding-id") + ":" + digest);
                }
                case "quarantine-applied" -> items.add("QUARANTINE:" + field.get("finding-id") + "/applied:" + digest);
                case "reassertion" -> {
                    steps.add(field.get("owner") + ":" + field.get("operation") + ":" + field.get("step") + ":"
                            + field.get("outcome"));
                    items.add("REASSERTION:" + field.get("owner") + "/" + field.get("operation") + "/"
                            + field.get("step") + "/" + field.get("outcome") + ":" + digest);
                }
                case "reassertion-pass" -> items.add("REASSERTION:pass/" + field.get("pass") + ":" + digest);
                case "escalation" -> {
                    escalations.add(field.get("escalation-id") + ":" + field.get("owner") + ":" + field.get("operation")
                            + ":" + field.get("step") + ":" + field.get("reason"));
                    items.add("ESCALATION:" + field.get("escalation-id") + ":" + digest);
                }
                case "escalation-resolution" -> {
                    resolved.add(field.get("escalation-id"));
                    items.add("ESCALATION:" + field.get("escalation-id") + "/resolved:" + digest);
                }
                default -> items.add("ESCALATION:" + field.get("escalation-id") + "/review:" + digest);
            }
        }
        // The steps list their commands in "owner:operation:step", then the outcome.
        StringBuilder text = new StringBuilder("ebenyra-recovery-evidence/1\n")
                .append("incident=")
                .append(INCIDENT)
                .append('\n')
                .append("epoch=3\n")
                .append("checkpoint-sequence=")
                .append(declared.checkpoint().value())
                .append('\n')
                .append("checkpoint-digest=")
                .append(declared.checkpointDigest())
                .append('\n')
                .append("restored-services=")
                .append(declared.restoredText())
                .append('\n');
        if (declared.scopesDeclared()) {
            text.append("scopes=").append(String.join(",", declared.scopes())).append('\n');
        }
        text.append("control-head-at-freeze=").append(head).append('\n');
        runs.stream().sorted().forEach(run -> text.append("run=").append(run).append('\n'));
        text.append("quarantine=")
                .append(EvidenceSet.digestOfLines(quarantines.stream().sorted()))
                .append('\n');
        text.append("reassertion=")
                .append(EvidenceSet.digestOfLines(steps.stream().sorted()))
                .append('\n');
        text.append("escalations=")
                .append(escalations.size())
                .append(':')
                .append(EvidenceSet.digestOfLines(escalations.stream().sorted()))
                .append('\n');
        text.append("resolved-escalations=")
                .append(EvidenceSet.digestOfLines(resolved.stream().sorted()))
                .append('\n');
        text.append("items=")
                .append(EvidenceSet.digestOfLines(items.stream().sorted()))
                .append('\n');
        return text.toString();
    }

    @Test
    void theDocumentIsTheOneThatAnAuthorityRecomputesFromTheStatementsAlone() {
        List<byte[]> statements = List.of(
                STATE.step("wallet", "op-1", "APPLIED"),
                STATE.escalation("e-1", "ledger", "op-2"),
                STATE.pass(1, 0, "e-1"),
                STATE.resolution("e-1", 2),
                STATE.review("e-1"),
                STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "DISCREPANCIES", "finding-1"),
                STATE.quarantine("finding-1"),
                STATE.applied("finding-1"),
                run(EvidenceFixtures.SCOPE_B, "run-2", 1));
        String head = "7:" + "b".repeat(64);
        for (RestoreDeclaration declared :
                List.of(declaring(), declaring(EvidenceFixtures.SCOPE_A, EvidenceFixtures.SCOPE_B))) {
            // Read from the statements as a binding does, and from a summary that holds no statement.
            EvidenceSet parsed = set(statements.toArray(byte[][]::new));
            EvidenceSet summary = new EvidenceSet(
                    parsed.entries().stream()
                            .map(EvidenceSetTest::withoutFindings)
                            .toList(),
                    null,
                    0);
            assertThat(parsed.document(INCIDENT, EPOCH, declared, head))
                    .isEqualTo(recomputed(statements, declared, head));
            assertThat(summary.document(INCIDENT, EPOCH, declared, head))
                    .isEqualTo(recomputed(statements, declared, head));
            assertThat(summary.digest(INCIDENT, EPOCH, declared, head))
                    .isEqualTo(Digests.sha256Hex(recomputed(statements, declared, head)));
        }
    }

    /** The entry as the database summary gives it: a run knows how many findings it has and holds none. */
    private static EvidenceEntry withoutFindings(EvidenceEntry entry) {
        if (!(entry.item() instanceof EvidenceItem.Run run)) {
            return entry;
        }
        return new EvidenceEntry(
                new EvidenceItem.Run(
                        run.scope(),
                        run.runId(),
                        run.runSequence(),
                        run.checkpoint(),
                        run.status(),
                        run.runDigest(),
                        run.counters(),
                        run.findingCount(),
                        List.of()),
                entry.digest(),
                entry.epoch(),
                entry.logSequence());
    }

    @Test
    void aSummaryThatHoldsNoFindingServesTheDecisionsThroughTheFindingsOfTheDatabase() {
        // The same decisions with the findings of a run read one run at a time, as the database serves them.
        byte[] discrepant = STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "DISCREPANCIES", "finding-1");
        EvidenceSet parsed = set(DONE, discrepant, STATE.quarantine("finding-1"), STATE.applied("finding-1"));
        RunFindings recorded = new RunFindings() {
            private EvidenceItem.Run stated(EvidenceItem.Run run) {
                return parsed.entries().stream()
                        .map(EvidenceEntry::item)
                        .filter(EvidenceItem.Run.class::isInstance)
                        .map(EvidenceItem.Run.class::cast)
                        .filter(candidate -> candidate.key().equals(run.key()))
                        .findFirst()
                        .orElseThrow();
            }

            @Override
            public List<EvidenceItem.Run.Finding> of(EvidenceItem.Run run) {
                return stated(run).findings();
            }

            @Override
            public java.util.Optional<EvidenceItem.Run.Finding> find(EvidenceItem.Run run, String findingId) {
                return parsed.findings().find(stated(run), findingId);
            }

            @Override
            public java.util.Set<String> runsNaming(String findingId) {
                return parsed.findings().runsNaming(findingId);
            }
        };
        EvidenceSet summary = new EvidenceSet(
                parsed.entries().stream().map(EvidenceSetTest::withoutFindings).toList(), recorded, 0);
        assertThatCode(() -> summary.requireEligible()).doesNotThrowAnyException();
        // A run whose recorded findings are not the number that it states is not eligible: fail closed.
        EvidenceSet missing = new EvidenceSet(
                summary.entries(),
                new RunFindings() {
                    @Override
                    public List<EvidenceItem.Run.Finding> of(EvidenceItem.Run run) {
                        return List.of();
                    }

                    @Override
                    public java.util.Optional<EvidenceItem.Run.Finding> find(EvidenceItem.Run run, String findingId) {
                        return java.util.Optional.empty();
                    }

                    @Override
                    public java.util.Set<String> runsNaming(String findingId) {
                        return java.util.Set.of();
                    }
                },
                0);
        assertIncomplete("not the 1 that it states", missing::requireEligible);
        assertCode(
                "QUARANTINE_WITHOUT_FINDING",
                () -> missing.requireQuarantinable(
                        SubmittedEvidence.parse(STATE.quarantine("finding-1")).item()));
    }
}
