package com.ebenyra.recoverycontrol.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.identity.Digests;
import com.ebenyra.recoverycontrol.EvidenceFixtures;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;

/** Every step of the recovery state machine, and every refusal. */
class RecoveryIncidentTest {

    private static final UUID ID = UUID.fromString("00000000-0000-4000-8000-0000000000e2");
    private static final Instant START = Instant.parse("2026-06-01T00:00:00Z");
    private static final FenceTiming TIMING = new FenceTiming(Duration.ofSeconds(10), Duration.ofSeconds(5));
    private static final ControlIdentity IDENTITY = new ControlIdentity("sandbox", "local-test");
    private static final Set<Participant> ALL = EnumSet.allOf(Participant.class);
    private static final LogPosition HEAD_AT_FREEZE = new LogPosition(9, "c".repeat(64));

    private static ControlHead head(long epoch, long latest, RecoveryPhase phase) {
        return new ControlHead(
                IDENTITY, new RecoveryEpoch(epoch), new CheckpointSequence(latest), phase, false, Optional.empty(), 1);
    }

    private static RecoveryIncident initiate(long fromEpoch) {
        return RecoveryIncident.initiate(
                head(fromEpoch, 2, RecoveryPhase.OPEN), ID, "synthetic reason", "operator", START);
    }

    private static BackupCheckpoint checkpoint(long sequence, String deployment) {
        List<String> order = List.of("ledger", "wallet", "transactions", "reconciliation");
        BackupManifest manifest = new BackupManifest(
                "sandbox",
                deployment,
                "job",
                order,
                order.stream()
                        .map(name -> new BackupManifest.Database(
                                name,
                                name + ".dump",
                                Digests.sha256Hex(name),
                                "1",
                                1,
                                "OPEN",
                                1,
                                "0/1",
                                "0/2",
                                Digests.sha256Hex(name)))
                        .toList(),
                new BackupManifest.Consistency(CheckpointRules.CRITERION, true, 0, Digests.sha256Hex("none")),
                Digests.sha256Hex("report"));
        return new BackupCheckpoint(
                manifest,
                BackupCheckpoint.State.REGISTERED,
                Optional.of(new CheckpointSequence(sequence)),
                "registrar");
    }

    private static RecoveryIncident fenced(long fromEpoch) {
        return initiate(fromEpoch)
                .fenced(START.plus(TIMING.quietPeriod()), TIMING, Set.of(), Set.of())
                .orElseThrow();
    }

    private static RecoveryIncident restoring() {
        return fenced(1)
                .declareRestore(
                        new CheckpointSequence(1),
                        Set.of(Participant.WALLET),
                        Optional.of(checkpoint(1, "local-test")),
                        head(2, 2, RecoveryPhase.FENCED));
    }

    private static EvidenceSet evidence(byte[]... statements) {
        List<EvidenceEntry> entries = new ArrayList<>();
        for (byte[] statement : statements) {
            entries.add(EvidenceEntry.of(SubmittedEvidence.parse(statement), entries.size() + 1));
        }
        return new EvidenceSet(entries);
    }

    private static final EvidenceFixtures STATE = new EvidenceFixtures(ID, 2);

    private static final EvidenceSet COMPLETE =
            evidence(STATE.pass(1, 0), STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "PASSED"));

    private static RecoveryIncident awaiting() {
        return restoring().startReassertion(ALL).startReconciliation(COMPLETE).freeze(COMPLETE, HEAD_AT_FREEZE);
    }

    private static void assertCode(String code, ThrowingCallable attempt) {
        assertThatThrownBy(attempt)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    @Test
    void onlyInitiationAdvancesTheEpochAndFromAnyPhase() {
        for (RecoveryPhase from : RecoveryPhase.values()) {
            RecoveryIncident incident = RecoveryIncident.initiate(head(4, 0, from), ID, "reason", "operator", START);
            assertThat(incident.phase()).isEqualTo(RecoveryPhase.FENCING);
            assertThat(incident.epoch()).isEqualTo(new RecoveryEpoch(5));
            assertThat(incident.declaration()).isEmpty();
            assertThat(incident.freeze()).isEmpty();
        }
        assertThat(awaiting().epoch()).isEqualTo(new RecoveryEpoch(2));
        for (String reason : new String[] {null, "", "   ", "line\nbreak", "x".repeat(501)}) {
            assertCode(
                    "INVALID_REQUEST",
                    () -> RecoveryIncident.initiate(head(0, 0, RecoveryPhase.LEGACY), ID, reason, "operator", START));
        }
    }

    @Test
    void fencingNeedsTheQuietPeriodAndEveryServiceThatStillAsks() {
        RecoveryIncident fencing = initiate(1);
        assertThat(TIMING.quietPeriod()).isEqualTo(Duration.ofSeconds(17));
        Instant late = START.plusSeconds(3600);

        assertThat(fencing.fenced(START.plusMillis(16_999), TIMING, Set.of(), ALL))
                .isEmpty();
        assertThat(fencing.fenced(START.plusSeconds(17), TIMING, Set.of(), Set.of()))
                .map(RecoveryIncident::phase)
                .contains(RecoveryPhase.FENCED);
        // However late, a service that still asks must have fenced its gate.
        assertThat(fencing.fenced(late, TIMING, Set.of(Participant.WALLET), Set.of(Participant.LEDGER)))
                .isEmpty();
        assertThat(fencing.fenced(late, TIMING, Set.of(Participant.WALLET), Set.of(Participant.WALLET)))
                .isPresent();
        assertThat(fenced(1).fenced(late, TIMING, Set.of(), ALL)).isEmpty();
        assertThatThrownBy(() -> new FenceTiming(Duration.ZERO, Duration.ofSeconds(5)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FenceTiming(Duration.ofSeconds(10), Duration.ofMinutes(2)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aRestoreNamesARegisteredCheckpointOfThisEnvironmentOrNothing() {
        ControlHead head = head(2, 2, RecoveryPhase.FENCED);
        CheckpointSequence one = new CheckpointSequence(1);
        Set<Participant> wallet = Set.of(Participant.WALLET);
        Optional<BackupCheckpoint> registered = Optional.of(checkpoint(1, "local-test"));

        RecoveryIncident declared = fenced(1).declareRestore(one, wallet, registered, head);
        assertThat(declared.phase()).isEqualTo(RecoveryPhase.RESTORING);
        assertThat(declared.declared().checkpointDigest())
                .isEqualTo(registered.orElseThrow().digest());
        assertThat(fenced(1)
                        .declareRestore(CheckpointSequence.NONE, Set.of(), Optional.empty(), head)
                        .declared())
                .isEqualTo(RestoreDeclaration.nothing());

        assertCode("CHECKPOINT_UNKNOWN", () -> fenced(1).declareRestore(one, wallet, Optional.empty(), head));
        assertCode(
                "CHECKPOINT_UNKNOWN",
                () -> fenced(1).declareRestore(new CheckpointSequence(2), wallet, registered, head));
        // A number above the newest one was never registered here.
        assertCode(
                "CHECKPOINT_UNKNOWN",
                () -> fenced(1)
                        .declareRestore(
                                new CheckpointSequence(3), wallet, Optional.of(checkpoint(3, "local-test")), head));
        assertCode(
                "CHECKPOINT_OUT_OF_SCOPE",
                () -> fenced(1).declareRestore(one, wallet, Optional.of(checkpoint(1, "elsewhere")), head));
        assertCode("INVALID_DECLARATION", () -> fenced(1).declareRestore(one, Set.of(), registered, head));
        assertCode(
                "INVALID_DECLARATION",
                () -> fenced(1).declareRestore(CheckpointSequence.NONE, wallet, Optional.empty(), head));
        // The first epoch is the cut-over and restores nothing.
        assertCode("INVALID_DECLARATION", () -> fenced(0).declareRestore(one, wallet, registered, head));
        assertThat(fenced(0)
                        .declareRestore(CheckpointSequence.NONE, Set.of(), Optional.empty(), head)
                        .phase())
                .isEqualTo(RecoveryPhase.RESTORING);
    }

    @Test
    void reassertionNeedsEveryService() {
        assertCode(
                "RECOVERY_PHASE_BLOCKED",
                () -> restoring().startReassertion(EnumSet.complementOf(EnumSet.of(Participant.RECONCILIATION))));
        assertThat(restoring().startReassertion(ALL).phase()).isEqualTo(RecoveryPhase.REASSERTING);
    }

    @Test
    void reconciliationAndTheFreezeNeedTheirEvidence() {
        RecoveryIncident reasserting = restoring().startReassertion(ALL);
        assertCode("EVIDENCE_INCOMPLETE", () -> reasserting.startReconciliation(evidence()));
        RecoveryIncident reconciling = reasserting.startReconciliation(COMPLETE);
        assertCode("EVIDENCE_INCOMPLETE", () -> reconciling.freeze(evidence(STATE.pass(1, 0)), HEAD_AT_FREEZE));

        RecoveryIncident frozen = reconciling.freeze(COMPLETE, HEAD_AT_FREEZE);
        assertThat(frozen.phase()).isEqualTo(RecoveryPhase.AWAITING_AUTHORIZATION);
        assertThat(frozen.freeze())
                .contains(new EvidenceFreeze(
                        COMPLETE.digest(ID, new RecoveryEpoch(2), frozen.declared(), HEAD_AT_FREEZE.text()),
                        HEAD_AT_FREEZE.text()));
        RecoveryIncident thawed = frozen.unfreeze();
        assertThat(thawed.phase()).isEqualTo(RecoveryPhase.RECONCILING);
        assertThat(thawed.freeze()).isEmpty();
    }

    /** Each step, with everything it could ask for, tried in every phase. */
    private static final List<Function<RecoveryIncident, Optional<RecoveryIncident>>> STEPS = List.of(
            incident -> incident.fenced(START.plusSeconds(3600), TIMING, ALL, ALL),
            incident -> Optional.of(incident.declareRestore(
                    CheckpointSequence.NONE, Set.of(), Optional.empty(), head(2, 2, RecoveryPhase.FENCED))),
            incident -> Optional.of(incident.startReassertion(ALL)),
            incident -> Optional.of(incident.startReconciliation(COMPLETE)),
            incident -> Optional.of(incident.freeze(COMPLETE, HEAD_AT_FREEZE)),
            incident -> Optional.of(incident.unfreeze()));

    private static List<RecoveryIncident> inEveryPhase() {
        RecoveryIncident reasserting = restoring().startReassertion(ALL);
        return List.of(
                initiate(1),
                fenced(1),
                restoring(),
                reasserting,
                reasserting.startReconciliation(COMPLETE),
                awaiting());
    }

    @Test
    void everyStepIsRefusedOutsideItsPhase() {
        List<String> allowed = new ArrayList<>();
        for (RecoveryIncident incident : inEveryPhase()) {
            for (int step = 0; step < STEPS.size(); step++) {
                try {
                    int index = step;
                    STEPS.get(step)
                            .apply(incident)
                            .ifPresent(next -> allowed.add(index + " " + incident.phase() + ">" + next.phase()));
                } catch (Problem refused) {
                    assertThat(refused.code()).isEqualTo("RECOVERY_PHASE_BLOCKED");
                }
            }
        }
        assertThat(allowed)
                .containsExactly(
                        "0 FENCING>FENCED",
                        "1 FENCED>RESTORING",
                        "2 RESTORING>REASSERTING",
                        "3 REASSERTING>RECONCILING",
                        "4 RECONCILING>AWAITING_AUTHORIZATION",
                        "5 AWAITING_AUTHORIZATION>RECONCILING");
    }

    @Test
    void noPathToOpenExceptReopen() {
        for (RecoveryIncident incident : inEveryPhase()) {
            for (Function<RecoveryIncident, Optional<RecoveryIncident>> step : STEPS) {
                try {
                    assertThat(step.apply(incident))
                            .map(RecoveryIncident::phase)
                            .isNotEqualTo(Optional.of(RecoveryPhase.OPEN));
                } catch (Problem refused) {
                    assertThat(refused.code()).isEqualTo("RECOVERY_PHASE_BLOCKED");
                }
            }
        }
        // No other method of the aggregate returns an incident. reopen alone leads to OPEN, and only with an
        // authorization that the two-of-two decision creates (ApprovalPolicyTest).
        assertThat(java.util.Arrays.stream(RecoveryIncident.class.getMethods())
                        .filter(method -> method.getDeclaringClass() == RecoveryIncident.class)
                        .filter(method -> method.getReturnType() == RecoveryIncident.class
                                || method.toGenericString().contains("Optional<" + RecoveryIncident.class.getName()))
                        .map(java.lang.reflect.Method::getName))
                .containsExactlyInAnyOrder(
                        "initiate",
                        "fenced",
                        // The overloads that declare a scope list, and the newest set that states scopes, as well.
                        "declareRestore",
                        "declareRestore",
                        "declareRestore",
                        "startReassertion",
                        "startReconciliation",
                        "freeze",
                        "unfreeze",
                        "reopen");
    }

    @Test
    void evidenceIsAcceptedOnlyInItsPhaseAndForThisIncidentAndCheckpoint() {
        RecoveryIncident reasserting = restoring().startReassertion(ALL);
        RecoveryIncident reconciling = reasserting.startReconciliation(COMPLETE);
        SubmittedEvidence run = SubmittedEvidence.parse(STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "PASSED"));
        SubmittedEvidence pass = SubmittedEvidence.parse(STATE.pass(1, 0));

        reconciling.requireAccepts(run);
        reasserting.requireAccepts(pass);
        assertCode("RECOVERY_PHASE_BLOCKED", () -> reasserting.requireAccepts(run));
        assertCode("RECOVERY_PHASE_BLOCKED", () -> reconciling.requireAccepts(pass));
        for (RecoveryIncident early : List.of(initiate(1), fenced(1), restoring())) {
            assertCode("RECOVERY_PHASE_BLOCKED", () -> early.requireAccepts(run));
            assertCode("RECOVERY_PHASE_BLOCKED", () -> early.requireAccepts(pass));
        }
        for (EvidenceFixtures other :
                List.of(new EvidenceFixtures(ID, 1), new EvidenceFixtures(UUID.randomUUID(), 2))) {
            assertCode(
                    "INVALID_EVIDENCE",
                    () -> reconciling.requireAccepts(
                            SubmittedEvidence.parse(other.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "PASSED"))));
        }
        assertCode(
                "INVALID_EVIDENCE",
                () -> reconciling.requireAccepts(
                        SubmittedEvidence.parse(STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 2, "PASSED"))));
    }

    private static RecoveryIncident reconcilingFor(List<String> scopes) {
        return fenced(1)
                .declareRestore(
                        new CheckpointSequence(1),
                        Set.of(Participant.WALLET),
                        scopes,
                        Optional.of(checkpoint(1, "local-test")),
                        head(2, 2, RecoveryPhase.FENCED))
                .startReassertion(ALL)
                .startReconciliation(COMPLETE);
    }

    @Test
    void aDeclaredScopeListIsKeptWithTheRestoreAndNeedsARunForEveryScopeToFreeze() {
        List<String> scopes = RestoreDeclaration.scopesOf(List.of(EvidenceFixtures.SCOPE_B, EvidenceFixtures.SCOPE_A));
        RecoveryIncident reconciling = reconcilingFor(scopes);
        assertThat(reconciling.declared().scopes()).containsExactly(EvidenceFixtures.SCOPE_A, EvidenceFixtures.SCOPE_B);
        assertThat(reconciling.declared().coverage()).isEqualTo(RestoreDeclaration.Coverage.DECLARED_ONLY);

        // COMPLETE holds a run of the first scope only: the second was not examined.
        assertCode("SCOPE_NOT_EXAMINED", () -> reconciling.freeze(COMPLETE, HEAD_AT_FREEZE));
        EvidenceSet both = evidence(
                STATE.pass(1, 0),
                STATE.run(EvidenceFixtures.SCOPE_A, "run-1", 1, "PASSED"),
                STATE.run(EvidenceFixtures.SCOPE_B, "run-2", 1, "PASSED"));
        RecoveryIncident frozen = reconciling.freeze(both, HEAD_AT_FREEZE);
        assertThat(frozen.phase()).isEqualTo(RecoveryPhase.AWAITING_AUTHORIZATION);
        // The two authorities attest the list: another list is another digest of the same evidence.
        assertThat(frozen.freeze().orElseThrow().digest())
                .isNotEqualTo(restoring()
                        .startReassertion(ALL)
                        .startReconciliation(both)
                        .freeze(both, HEAD_AT_FREEZE)
                        .freeze()
                        .orElseThrow()
                        .digest());
        frozen.requireEvidenceStillComplete(both);
        assertCode("SCOPE_NOT_EXAMINED", () -> frozen.requireEvidenceStillComplete(COMPLETE));
    }

    @Test
    void aRunOfAScopeOutsideTheDeclaredListIsRefusedAndNothingIsDeclaredWithoutARestore() {
        RecoveryIncident reconciling = reconcilingFor(List.of(EvidenceFixtures.SCOPE_A));
        reconciling.requireAccepts(SubmittedEvidence.parse(STATE.run(EvidenceFixtures.SCOPE_A, "run-3", 1, "PASSED")));
        assertCode(
                "SCOPE_UNEXPECTED",
                () -> reconciling.requireAccepts(
                        SubmittedEvidence.parse(STATE.run(EvidenceFixtures.SCOPE_B, "run-3", 1, "PASSED"))));
        assertCode("SCOPE_UNEXPECTED", () -> reconciling.requireScopeDeclared(EvidenceFixtures.SCOPE_B));
        // Without a list every scope is accepted, as before.
        restoring().startReassertion(ALL).startReconciliation(COMPLETE).requireScopeDeclared(EvidenceFixtures.SCOPE_B);

        assertCode(
                "INVALID_DECLARATION",
                () -> fenced(1)
                        .declareRestore(
                                CheckpointSequence.NONE,
                                Set.of(),
                                List.of(EvidenceFixtures.SCOPE_A),
                                Optional.empty(),
                                head(2, 2, RecoveryPhase.FENCED)));
    }

    @Test
    void aScopeListIsRefusedUnlessItIsAListOfDistinctScopes() {
        assertThat(RestoreDeclaration.scopesOf(null)).isEmpty();
        assertThat(RestoreDeclaration.scopesOf(List.of("b.2", "B.1", "a.1"))).containsExactly("B.1", "a.1", "b.2");
        for (List<String> bad : List.of(
                List.<String>of(),
                List.of("a", "a"),
                List.of("a b"),
                List.of(""),
                List.of("x".repeat(81)),
                java.util.stream.IntStream.range(0, RestoreDeclaration.MAX_SCOPES + 1)
                        .mapToObj(n -> "s" + n)
                        .toList(),
                java.util.Arrays.asList("a", null))) {
            assertCode("INVALID_DECLARATION", () -> RestoreDeclaration.scopesOf(bad));
        }
    }

    /** A registered set of the third format that states these scopes. */
    private static BackupCheckpoint checkpointStating(long sequence, String... scopes) {
        BackupManifest second = checkpoint(sequence, "local-test").manifest();
        List<String> sorted = java.util.Arrays.stream(scopes).sorted().toList();
        String digest = ExpectedScopes.digestOf(sorted);
        ExpectedScopes expected = new ExpectedScopes(
                ExpectedScopes.DERIVATION,
                ExpectedScopes.SOURCES.stream()
                        .map(name -> new ExpectedScopes.Source(name, sorted.size(), digest))
                        .toList(),
                sorted,
                digest);
        return new BackupCheckpoint(
                new BackupManifest(
                        second.environment(),
                        second.deployment(),
                        second.createdBy(),
                        second.dumpOrder(),
                        second.databases(),
                        second.consistency(),
                        second.verificationReportDigest(),
                        expected),
                BackupCheckpoint.State.REGISTERED,
                Optional.of(new CheckpointSequence(sequence)),
                "registrar");
    }

    @Test
    void aRestoreTakesItsExpectedScopesFromTheDeclaredManifestAndTheNewestOneThatStatesAnyAsAFloor() {
        String a = EvidenceFixtures.SCOPE_A;
        String b = EvidenceFixtures.SCOPE_B;
        ControlHead head = head(2, 2, RecoveryPhase.FENCED);
        CheckpointSequence one = new CheckpointSequence(1);
        Set<Participant> wallet = Set.of(Participant.LEDGER, Participant.WALLET, Participant.TRANSACTIONS);

        // The declared checkpoint states its scopes: verified from the manifest.
        RestoreDeclaration manifest = fenced(1)
                .declareRestore(one, wallet, List.of(), Optional.of(checkpointStating(1, a)), Optional.empty(), head)
                .declared();
        assertThat(manifest.basis()).isEqualTo(RestoreDeclaration.ScopeBasis.MANIFEST);
        assertThat(manifest.expectedScopes()).containsExactly(a);
        assertThat(manifest.coverage()).isEqualTo(RestoreDeclaration.Coverage.VERIFIED_FROM_MANIFEST);

        // Another registered set states more: those scopes are required too, never fewer than the floor.
        RestoreDeclaration withFloor = fenced(1)
                .declareRestore(
                        one,
                        wallet,
                        List.of(),
                        Optional.of(checkpointStating(1, a)),
                        Optional.of(checkpointStating(2, a, b)),
                        head)
                .declared();
        assertThat(withFloor.expectedScopes()).containsExactly(a, b);
        assertThat(withFloor.coverage()).isEqualTo(RestoreDeclaration.Coverage.VERIFIED_FROM_MANIFEST);

        // A second manifest is never read as one that states none: its set is unknown, and the floor is the least.
        RestoreDeclaration legacy = fenced(1)
                .declareRestore(
                        one,
                        wallet,
                        List.of(),
                        Optional.of(checkpoint(1, "local-test")),
                        Optional.of(checkpointStating(2, a, b)),
                        head)
                .declared();
        assertThat(legacy.basis()).isEqualTo(RestoreDeclaration.ScopeBasis.FLOOR);
        assertThat(legacy.expectedScopes()).containsExactly(a, b);
        assertThat(legacy.coverage()).isEqualTo(RestoreDeclaration.Coverage.UNKNOWN_LEGACY);
        // No set states scopes at all: as it always was.
        RestoreDeclaration none = fenced(1)
                .declareRestore(
                        one, wallet, List.of(), Optional.of(checkpoint(1, "local-test")), Optional.empty(), head)
                .declared();
        assertThat(none.basis()).isEqualTo(RestoreDeclaration.ScopeBasis.NONE);
        assertThat(none.expectedScopes()).isEmpty();

        // Checkpoint zero restores nothing, and still has the floor, which empty scopes pass.
        RestoreDeclaration zero = fenced(1)
                .declareRestore(
                        CheckpointSequence.NONE,
                        Set.of(),
                        List.of(),
                        Optional.empty(),
                        Optional.of(checkpointStating(2, a, b)),
                        head)
                .declared();
        assertThat(zero.basis()).isEqualTo(RestoreDeclaration.ScopeBasis.FLOOR);
        assertThat(zero.expectedScopes()).containsExactly(a, b);
        assertThat(zero.restored()).isEmpty();
    }
}
