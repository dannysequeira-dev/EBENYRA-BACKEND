package com.ebenyra.transactions.domain.service.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.common.recoverytrust.LiftStatements;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.Quarantine;
import com.ebenyra.transactions.domain.core.entities.QuarantineLift;
import com.ebenyra.transactions.domain.core.entities.Reservation;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.service.dto.command.LiftProof;
import com.ebenyra.transactions.domain.service.dto.response.LiftReport;
import com.ebenyra.transactions.domain.service.dto.response.QuarantineStatus;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.QuarantineLifts;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Quarantines;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.input.service.QuarantineLiftService;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** What Transactions verifies, compares and refuses before it records the lift of a quarantine. */
class QuarantineLiftServiceTest {

    private static final UUID INCIDENT = UUID.randomUUID();
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final String SCOPE_TEXT = SCOPE.tenantId() + "." + SCOPE.bookId();
    private static final String INTENT = "a".repeat(64);

    private final List<AdmissionMode> modes = new ArrayList<>();
    /** What happened, in order: the admission and every read or write that the service made inside the transaction. */
    private final List<String> events = new ArrayList<>();
    /** What admission is granted under: by default the incident and epoch that the signed lift names. */
    private AdmittedContext admittedAs = new AdmittedContext(3, INCIDENT.toString(), "RECONCILING");

    private boolean inTransaction;
    private final UnitOfWork inline = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            throw new AssertionError("A lift is never written without admission");
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            modes.add(mode);
            return work.apply(() -> {});
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            modes.add(mode);
            events.add("admit:" + mode);
            inTransaction = true;
            try {
                return work.apply(admittedAs);
            } finally {
                inTransaction = false;
            }
        }

        @Override
        public <T> T readOnly(Supplier<T> work) {
            return work.get();
        }

        @Override
        public <T> T snapshot(Supplier<T> work) {
            return work.get();
        }
    };

    private final LiftProofFixture authorities = new LiftProofFixture();
    private final Quarantines quarantines = mock(Quarantines.class);
    private final QuarantineLifts lifts = mock(QuarantineLifts.class);
    private final MoneyOperations operations = mock(MoneyOperations.class);
    private final Reservations reservations = mock(Reservations.class);
    private final RecoveryControlEvidence evidence = mock(RecoveryControlEvidence.class);
    private final AdmissionGate gate = mock(AdmissionGate.class);
    private Instant now = LiftProofFixture.NOW;
    private final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };
    private final QuarantineLiftService service = new QuarantineLiftServiceImpl(
            quarantines, lifts, operations, reservations, evidence, gate, inline, authorities.trust(), clock);

    private final UUID operationId = UUID.randomUUID();
    private final Quarantine quarantine = new Quarantine(
            "finding-1", UUID.randomUUID(), 1, Quarantine.Category.OPERATION, operationId, operationId, INTENT);

    private static MoneyOperation operation(
            UUID id, OperationType type, UUID reservation, String hash, Step step, OperationStatus status) {
        return new MoneyOperation(
                id,
                SCOPE,
                "caller",
                type,
                "key",
                hash,
                UUID.randomUUID(),
                reservation,
                null,
                null,
                Product.CASINO,
                CurrencyUnit.XTS,
                1000,
                0,
                0,
                null,
                step,
                status,
                null,
                false,
                0,
                1);
    }

    private void ready(Quarantine held, Optional<MoneyOperation> completed) {
        when(gate.currentEpoch()).thenReturn(3L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(quarantines.find(held.findingId())).thenReturn(Optional.of(held));
        when(lifts.find(held.findingId())).thenReturn(Optional.empty());
        when(lifts.recordedAt(held.findingId())).thenReturn(Optional.empty());
        when(lifts.add(any())).thenReturn(true);
        when(operations.find(held.expectedOperation())).thenReturn(completed);
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
    }

    private LiftProof proofFor(Quarantine held) {
        return authorities.proof(LiftProofFixture.request(held, INCIDENT, 3, SCOPE_TEXT));
    }

    private static void assertRefusedWith(Runnable call, String code) {
        assertThatThrownBy(call::run)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo(code));
    }

    private Optional<MoneyOperation> succeeded() {
        return Optional.of(
                operation(operationId, OperationType.DEPOSIT, null, INTENT, Step.DONE, OperationStatus.SUCCEEDED));
    }

    @Test
    void aVerifiedLiftOfAnOperationThatCompletedByItsIntentIsRecordedUnderTheLiftModeAndStated() {
        ready(quarantine, succeeded());

        LiftReport report = service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine));

        assertThat(report.status()).isEqualTo("LIFTED");
        assertThat(report.recorded()).isTrue();
        assertThat(modes).containsExactly(AdmissionMode.LIFT);
        verify(lifts).add(any());
        org.mockito.ArgumentCaptor<byte[]> stated = org.mockito.ArgumentCaptor.forClass(byte[].class);
        verify(evidence).submit(any(), stated.capture());
        LiftStatements.Applied applied = LiftStatements.Applied.parse(stated.getValue());
        assertThat(applied.findingId()).isEqualTo("finding-1");
        assertThat(applied.incident()).isEqualTo(INCIDENT.toString());
    }

    @Test
    void aLiftOfAnotherIncidentOrEpochThanTheLeaseIsRefusedBeforeAnythingIsRecorded() {
        ready(quarantine, succeeded());
        LiftProof proof = proofFor(quarantine);

        when(gate.currentEpoch()).thenReturn(4L);
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_MISMATCH");

        when(gate.currentEpoch()).thenReturn(3L);
        when(gate.currentIncident()).thenReturn(UUID.randomUUID().toString());
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "INCIDENT_MISMATCH");
        verify(lifts, never()).add(any());
    }

    @Test
    void aLiftThatNamesAnotherFindingOrScopeThanTheCallIsRefused() {
        ready(quarantine, succeeded());
        LiftProof proof = proofFor(quarantine);

        assertRefusedWith(() -> service.lift(INCIDENT, "finding-2", SCOPE, proof), "LIFT_MISMATCH");
        assertRefusedWith(
                () -> service.lift(INCIDENT, "finding-1", new Scope(UUID.randomUUID(), UUID.randomUUID()), proof),
                "LIFT_MISMATCH");
        verify(lifts, never()).add(any());
    }

    @Test
    void aLiftOfAQuarantineThisServiceNeverAppliedIsRefused() {
        ready(quarantine, succeeded());
        when(quarantines.find("finding-1")).thenReturn(Optional.empty());

        assertRefusedWith(
                () -> service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine)), "QUARANTINE_NOT_APPLIED");
        verify(lifts, never()).add(any());
    }

    @Test
    void everyValueOfTheQuarantineThatThisServiceHoldsMustBeTheOneThatWasApproved() {
        ready(quarantine, succeeded());
        LiftProof approved = proofFor(quarantine);
        Quarantine other = new Quarantine(
                "finding-1",
                quarantine.incidentId(),
                1,
                Quarantine.Category.OPERATION,
                operationId,
                operationId,
                "b".repeat(64));
        when(quarantines.find("finding-1")).thenReturn(Optional.of(other));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, approved), "LIFT_MISMATCH");

        Quarantine laterEpoch = new Quarantine(
                "finding-1",
                quarantine.incidentId(),
                2,
                Quarantine.Category.OPERATION,
                operationId,
                operationId,
                INTENT);
        when(quarantines.find("finding-1")).thenReturn(Optional.of(laterEpoch));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, approved), "LIFT_MISMATCH");
        verify(lifts, never()).add(any());
    }

    @Test
    void anOperationThatIsPendingOrRejectedOrOfAnotherIntentOrScopeDoesNotResolveTheQuarantine() {
        LiftProof proof = proofFor(quarantine);
        ready(
                quarantine,
                Optional.of(operation(
                        operationId, OperationType.DEPOSIT, null, INTENT, Step.WALLET_HOLD, OperationStatus.PENDING)));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_REFUSED");

        ready(
                quarantine,
                Optional.of(operation(
                        operationId, OperationType.DEPOSIT, null, INTENT, Step.WALLET_HOLD, OperationStatus.REJECTED)));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_REFUSED");

        ready(
                quarantine,
                Optional.of(operation(
                        operationId,
                        OperationType.DEPOSIT,
                        null,
                        "c".repeat(64),
                        Step.DONE,
                        OperationStatus.SUCCEEDED)));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_REFUSED");

        ready(quarantine, Optional.empty());
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_REFUSED");
        verify(lifts, never()).add(any());
    }

    @Test
    void aReservationQuarantineNeedsTheDecisionRowAndATerminalReservation() {
        UUID reservation = UUID.randomUUID();
        UUID decision = UUID.randomUUID();
        Quarantine held = new Quarantine(
                "finding-1", UUID.randomUUID(), 1, Quarantine.Category.RESERVATION, reservation, decision, INTENT);
        LiftProof proof = proofFor(held);
        MoneyOperation win = operation(
                decision, OperationType.FINALIZE_WIN, reservation, INTENT, Step.DONE, OperationStatus.SUCCEEDED);

        ready(held, Optional.of(win));
        when(reservations.find(any(), any(), any()))
                .thenReturn(Optional.of(new Reservation(
                        reservation,
                        "caller",
                        UUID.randomUUID(),
                        Product.CASINO,
                        CurrencyUnit.XTS,
                        1000,
                        ReservationState.FINALIZE_PENDING,
                        1)));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_REFUSED");

        when(reservations.find(any(), any(), any()))
                .thenReturn(Optional.of(new Reservation(
                        reservation,
                        "caller",
                        UUID.randomUUID(),
                        Product.CASINO,
                        CurrencyUnit.XTS,
                        1000,
                        ReservationState.SETTLED_WIN,
                        2)));
        ready(
                held,
                Optional.of(operation(
                        decision, OperationType.DEPOSIT, reservation, INTENT, Step.DONE, OperationStatus.SUCCEEDED)));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_REFUSED");

        ready(held, Optional.of(win));
        assertThat(service.lift(INCIDENT, "finding-1", SCOPE, proof).recorded()).isTrue();
    }

    @Test
    void aLegacyQuarantineIsNeverLifted() {
        Quarantine legacy = new Quarantine(
                "finding-1", UUID.randomUUID(), 1, Quarantine.Category.LEGACY, operationId, operationId, INTENT);
        ready(legacy, succeeded());

        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proofFor(legacy)), "LIFT_REFUSED");
    }

    @Test
    void aSecondLiftOfTheSameQuarantineByAnotherRequestIsAConflictAndTheSameRequestIsIdempotent() {
        ready(quarantine, succeeded());
        LiftProof proof = proofFor(quarantine);
        service.lift(INCIDENT, "finding-1", SCOPE, proof);
        LiftStatements.Request request = LiftProofFixture.request(quarantine, INCIDENT, 3, SCOPE_TEXT);
        QuarantineLift recorded = new QuarantineLift(
                "finding-1",
                INCIDENT,
                3,
                request.disposition(),
                SCOPE_TEXT,
                request.digest(),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                request.basisRunDigest(),
                request.basisRunSequence(),
                1);

        when(lifts.find("finding-1")).thenReturn(Optional.of(recorded));
        when(lifts.recordedAt("finding-1")).thenReturn(Optional.of(now));
        assertThat(service.lift(INCIDENT, "finding-1", SCOPE, proof).recorded()).isFalse();
        verify(lifts, org.mockito.Mockito.times(1)).add(any());

        QuarantineLift other = new QuarantineLift(
                "finding-1",
                INCIDENT,
                3,
                request.disposition(),
                SCOPE_TEXT,
                "9".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                request.basisRunDigest(),
                request.basisRunSequence(),
                1);
        when(lifts.find("finding-1")).thenReturn(Optional.of(other));
        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_CONFLICT");
    }

    @Test
    void anInterruptedLiftIsRepeatedAfterItsApprovalsExpiredBecauseItIsJudgedWhenItWasRecorded() {
        ready(quarantine, succeeded());
        LiftProof proof = proofFor(quarantine);
        LiftStatements.Request request = LiftProofFixture.request(quarantine, INCIDENT, 3, SCOPE_TEXT);
        QuarantineLift recorded = new QuarantineLift(
                "finding-1",
                INCIDENT,
                3,
                request.disposition(),
                SCOPE_TEXT,
                request.digest(),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                request.basisRunDigest(),
                request.basisRunSequence(),
                1);
        when(lifts.find("finding-1")).thenReturn(Optional.of(recorded));
        when(lifts.recordedAt("finding-1")).thenReturn(Optional.of(LiftProofFixture.NOW));

        // The approvals expired two days ago, but the lift was recorded while they were valid.
        now = LiftProofFixture.NOW.plusSeconds(2 * 86_400);
        LiftReport report = service.lift(INCIDENT, "finding-1", SCOPE, proof);

        assertThat(report.recorded()).isFalse();
        verify(evidence).submit(any(), any());

        // A lift that was not recorded yet is judged now, and expired approvals are refused.
        when(lifts.recordedAt("finding-1")).thenReturn(Optional.empty());
        when(lifts.find("finding-1")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof))
                .isInstanceOf(Problem.class);
    }

    @Test
    void aControlPlaneThatDoesNotKeepTheAppliedStatementLeavesTheLiftRecordedAndRetryable() {
        ready(quarantine, succeeded());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(false, "UNREACHABLE"));

        assertThatThrownBy(() -> service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine)))
                .isInstanceOfSatisfying(Problem.class, problem -> {
                    assertThat(problem.code()).isEqualTo("LIFT_NOT_STATED");
                    assertThat(problem.retryable()).isTrue();
                });
        verify(lifts).add(any());
    }

    @Test
    void aLiftOfAnotherDeploymentOrSignedByAnotherStateKeyIsRefusedBeforeAnythingIsRead() {
        ready(quarantine, succeeded());
        LiftProofFixture strangers = new LiftProofFixture();

        assertThatThrownBy(() -> service.lift(
                        INCIDENT,
                        "finding-1",
                        SCOPE,
                        strangers.proof(LiftProofFixture.request(quarantine, INCIDENT, 3, SCOPE_TEXT))))
                .isInstanceOf(Problem.class);
        verify(quarantines, never()).find(any());
    }

    private QuarantineLift recordedWithDigestOf(LiftStatements.Request request) {
        return new QuarantineLift(
                "finding-1",
                INCIDENT,
                3,
                request.disposition(),
                SCOPE_TEXT,
                request.digest(),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                request.basisRunDigest(),
                request.basisRunSequence(),
                1);
    }

    private void recordWhatHappens() {
        when(quarantines.find("finding-1")).thenAnswer(call -> {
            events.add(inTransaction ? "quarantines.find" : "quarantines.find OUTSIDE");
            return Optional.of(quarantine);
        });
        when(lifts.find("finding-1")).thenAnswer(call -> {
            events.add(inTransaction ? "lifts.find" : "lifts.find OUTSIDE");
            return Optional.empty();
        });
        when(operations.find(operationId)).thenAnswer(call -> {
            events.add(inTransaction ? "operations.find" : "operations.find OUTSIDE");
            return succeeded();
        });
        when(lifts.add(any())).thenAnswer(call -> {
            events.add(inTransaction ? "lifts.add" : "lifts.add OUTSIDE");
            return true;
        });
        when(evidence.submit(any(), any())).thenAnswer(call -> {
            events.add(inTransaction ? "evidence.submit IN TRANSACTION" : "evidence.submit");
            return new RecoveryControlEvidence.Receipt(true, "KEPT");
        });
    }

    @Test
    void aNewLiftIsAdmittedBeforeAnyDatabaseWorkAndTheEvidenceIsStatedAfterTheTransaction() {
        ready(quarantine, succeeded());
        recordWhatHappens();

        assertThat(service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine))
                        .recorded())
                .isTrue();

        assertThat(events)
                .containsExactly(
                        "admit:LIFT",
                        "quarantines.find",
                        "lifts.find",
                        "operations.find",
                        "lifts.add",
                        "evidence.submit");
    }

    @Test
    void aLiftWhoseEpochChangedBeforeAdmissionIsRefusedAndNothingIsRead() {
        ready(quarantine, succeeded());
        recordWhatHappens();
        // The advisory reads still saw epoch 3. The admission was granted under epoch 4.
        admittedAs = new AdmittedContext(4, INCIDENT.toString(), "RECONCILING");

        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine)), "LIFT_MISMATCH");

        assertThat(events).containsExactly("admit:LIFT");
        verify(lifts, never()).add(any());
        verify(evidence, never()).submit(any(), any());
    }

    @Test
    void aLiftWhoseIncidentChangedBeforeAdmissionIsRefusedAndNothingIsRead() {
        ready(quarantine, succeeded());
        recordWhatHappens();
        admittedAs = new AdmittedContext(3, UUID.randomUUID().toString(), "RECONCILING");

        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine)), "INCIDENT_MISMATCH");

        assertThat(events).containsExactly("admit:LIFT");
        verify(lifts, never()).add(any());
        verify(evidence, never()).submit(any(), any());
    }

    @Test
    void aRefusedAdmissionRecordsNothingAndStatesNothing() {
        ready(quarantine, succeeded());
        UnitOfWork refusing = new UnitOfWork() {
            @Override
            public <T> T required(Function<Transaction, T> work) {
                throw new AssertionError("never without admission");
            }

            @Override
            public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
                throw new AssertionError("not used by a lift");
            }

            @Override
            public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
                throw new Problem(
                        com.ebenyra.common.domain.exceptions.ErrorKind.UNAVAILABLE,
                        "RECOVERY_FENCE_UNAVAILABLE",
                        "No valid recovery lease is held",
                        true);
            }

            @Override
            public <T> T readOnly(Supplier<T> work) {
                return work.get();
            }

            @Override
            public <T> T snapshot(Supplier<T> work) {
                return work.get();
            }
        };
        QuarantineLiftService fenced = new QuarantineLiftServiceImpl(
                quarantines, lifts, operations, reservations, evidence, gate, refusing, authorities.trust(), clock);

        assertRefusedWith(
                () -> fenced.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine)), "RECOVERY_FENCE_UNAVAILABLE");

        verify(quarantines, never()).find(any());
        verify(lifts, never()).add(any());
        verify(evidence, never()).submit(any(), any());
    }

    @Test
    void aRecordedLiftIsAnsweredWithoutAdmissionAndWithoutANewWrite() {
        ready(quarantine, succeeded());
        recordWhatHappens();
        LiftStatements.Request request = LiftProofFixture.request(quarantine, INCIDENT, 3, SCOPE_TEXT);
        when(lifts.find("finding-1")).thenReturn(Optional.of(recordedWithDigestOf(request)));
        when(lifts.recordedAt("finding-1")).thenReturn(Optional.of(now));
        LiftProof proof = proofFor(quarantine);
        events.clear();

        LiftReport report = service.lift(INCIDENT, "finding-1", SCOPE, proof);

        assertThat(report.recorded()).isFalse();
        assertThat(modes).isEmpty();
        verify(lifts, never()).add(any());
        // Only reads, outside any admitted transaction, and then the statement to the control plane.
        assertThat(events).doesNotContain("admit:LIFT", "lifts.add").endsWith("evidence.submit");
    }

    @Test
    void aRecordedLiftOfAnotherRequestIsAConflictWithoutAdmission() {
        ready(quarantine, succeeded());
        LiftStatements.Request request = LiftProofFixture.request(quarantine, INCIDENT, 3, SCOPE_TEXT);
        QuarantineLift other = new QuarantineLift(
                "finding-1",
                INCIDENT,
                3,
                request.disposition(),
                SCOPE_TEXT,
                "9".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                "0".repeat(64),
                request.basisRunDigest(),
                request.basisRunSequence(),
                1);
        when(lifts.find("finding-1")).thenReturn(Optional.of(other));
        when(lifts.recordedAt("finding-1")).thenReturn(Optional.of(now));

        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine)), "LIFT_CONFLICT");

        assertThat(modes).isEmpty();
        verify(evidence, never()).submit(any(), any());
    }

    @Test
    void aConcurrentRequestThatRecordedTheLiftFirstIsAnsweredWithoutASecondRecord() {
        ready(quarantine, succeeded());
        LiftStatements.Request request = LiftProofFixture.request(quarantine, INCIDENT, 3, SCOPE_TEXT);
        // Not recorded when the call started, recorded by another request by the time this one is admitted.
        when(lifts.recordedAt("finding-1")).thenReturn(Optional.empty());
        when(lifts.find("finding-1")).thenReturn(Optional.of(recordedWithDigestOf(request)));

        LiftReport report = service.lift(INCIDENT, "finding-1", SCOPE, proofFor(quarantine));

        assertThat(report.recorded()).isFalse();
        assertThat(modes).containsExactly(AdmissionMode.LIFT);
        verify(lifts, never()).add(any());
        verify(evidence).submit(any(), any());
    }

    @Test
    void aRefusalOfTheQuarantineOrItsResolutionNowHappensAfterAdmissionForANewLift() {
        ready(quarantine, Optional.empty());
        recordWhatHappens();
        when(operations.find(operationId)).thenAnswer(call -> {
            events.add("operations.find");
            return Optional.empty();
        });
        LiftProof proof = proofFor(quarantine);
        events.clear();

        assertRefusedWith(() -> service.lift(INCIDENT, "finding-1", SCOPE, proof), "LIFT_REFUSED");

        // Corrected precedence: the refusal is made inside the admitted transaction, after the admission.
        assertThat(events).startsWith("admit:LIFT");
        verify(lifts, never()).add(any());
    }

    private QuarantineLift recordedLift(String scope) {
        return new QuarantineLift(
                "finding-1",
                INCIDENT,
                3,
                "ORIGINAL_INTENT_RESOLVED",
                scope,
                "1".repeat(64),
                "1".repeat(64),
                "1".repeat(64),
                "1".repeat(64),
                "1".repeat(64),
                "1".repeat(64),
                1,
                1);
    }

    @Test
    void theStatusOfAQuarantineIsActiveUntilALiftIsRecordedAndOnlyInItsOwnScope() {
        Scope other = new Scope(UUID.randomUUID(), UUID.randomUUID());
        when(quarantines.find("finding-1")).thenReturn(Optional.of(quarantine));
        when(lifts.find("finding-1")).thenReturn(Optional.empty());
        when(operations.find(operationId)).thenReturn(succeeded());

        // Positive: the scope of the expected operation.
        assertThat(service.status("finding-1", SCOPE)).contains(QuarantineStatus.ACTIVE);
        // Negative: another tenant and book learns nothing.
        assertThat(service.status("finding-1", other)).isEmpty();
        assertThat(service.status("finding-1", new Scope(SCOPE.tenantId(), other.bookId())))
                .isEmpty();
        assertThat(service.status("finding-1", new Scope(other.tenantId(), SCOPE.bookId())))
                .isEmpty();

        // Once lifted the recorded scope is the authority.
        when(lifts.find("finding-1")).thenReturn(Optional.of(recordedLift(SCOPE_TEXT)));
        assertThat(service.status("finding-1", SCOPE)).contains(QuarantineStatus.LIFTED);
        assertThat(service.status("finding-1", other)).isEmpty();
        when(lifts.find("finding-1")).thenReturn(Optional.of(recordedLift(other.tenantId() + "." + other.bookId())));
        assertThat(service.status("finding-1", SCOPE)).isEmpty();

        when(quarantines.find("finding-1")).thenReturn(Optional.empty());
        assertThat(service.status("finding-1", SCOPE)).isEmpty();
    }

    @Test
    void whenNoScopeCanBeEstablishedNobodyReadsTheStatus() {
        when(quarantines.find("finding-1")).thenReturn(Optional.of(quarantine));
        when(lifts.find("finding-1")).thenReturn(Optional.empty());
        // The expected operation is not in this database: a restore made Transactions forget it.
        when(operations.find(operationId)).thenReturn(Optional.empty());

        assertThat(service.status("finding-1", SCOPE)).isEmpty();
        assertThat(service.status("finding-1", new Scope(UUID.randomUUID(), UUID.randomUUID())))
                .isEmpty();
    }
}
