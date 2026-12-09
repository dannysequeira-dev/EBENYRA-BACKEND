package com.ebenyra.transactions.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ebenyra.money.CurrencyUnit;
import com.ebenyra.platform.core.AdmissionGate;
import com.ebenyra.platform.core.AdmissionMode;
import com.ebenyra.platform.core.Problem;
import com.ebenyra.platform.core.Scope;
import com.ebenyra.platform.core.UnitOfWork;
import com.ebenyra.transactions.application.port.IncidentLock;
import com.ebenyra.transactions.application.port.MoneyOperations;
import com.ebenyra.transactions.application.port.RecoveryControlEvidence;
import com.ebenyra.transactions.application.port.RestoreRecords;
import com.ebenyra.transactions.application.port.SagaSteps;
import com.ebenyra.transactions.domain.Escalation;
import com.ebenyra.transactions.domain.MoneyOperation;
import com.ebenyra.transactions.domain.OperationType;
import com.ebenyra.transactions.domain.Product;
import com.ebenyra.transactions.domain.RecordedStep;
import com.ebenyra.transactions.domain.Step;
import com.ebenyra.transactions.domain.StepResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/**
 * Reassertion keeps a temporary failure apart from a refusal, settles only when nothing is left to retry, and
 * supersedes an escalation that a later pass made unnecessary.
 */
class ReassertionServiceTest {

    private static final UUID INCIDENT = UUID.randomUUID();
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UnitOfWork INLINE = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return work.apply(() -> {});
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
    private static final IncidentLock NO_LOCK = new IncidentLock() {
        @Override
        public <T> T exclusively(UUID incidentId, Supplier<T> work) {
            return work.get();
        }
    };

    private final RestoreRecords records = mock(RestoreRecords.class);
    private final MoneyOperations operations = mock(MoneyOperations.class);
    private final SagaSteps steps = mock(SagaSteps.class);
    private final RecoveryControlEvidence evidence = mock(RecoveryControlEvidence.class);
    private final AdmissionGate gate = mock(AdmissionGate.class);
    private final UnfinishedOperationResolver resolver = mock(UnfinishedOperationResolver.class);
    private final ReassertionService service =
            new ReassertionService(records, operations, steps, evidence, gate, INLINE, NO_LOCK, resolver);

    private final MoneyOperation operation = MoneyOperation.draft(
            UUID.randomUUID(),
            SCOPE,
            "caller",
            OperationType.RESERVE,
            "key",
            "a".repeat(64),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            UUID.randomUUID(),
            Product.CASINO,
            CurrencyUnit.XTS,
            1000,
            0,
            0);
    private final RecordedStep hold = new RecordedStep(operation.id(), "wallet", Step.WALLET_HOLD, false);
    private final List<Escalation> standing = new ArrayList<>();

    private void world() {
        when(gate.currentEpoch()).thenReturn(5L);
        when(gate.currentIncident()).thenReturn(INCIDENT.toString());
        when(records.nextPass(INCIDENT)).thenReturn(1);
        when(records.appliedCommands(INCIDENT)).thenReturn(java.util.Set.of());
        when(records.recordedSteps(any())).thenReturn(List.of(hold));
        when(operations.require(operation.id())).thenReturn(operation);
        when(records.raise(any())).thenAnswer(call -> standing.add(call.getArgument(0)));
        when(records.escalations(INCIDENT)).thenAnswer(call -> List.copyOf(standing));
        when(records.resolutions(INCIDENT)).thenReturn(List.of());
        when(evidence.submit(any(), any())).thenReturn(new RecoveryControlEvidence.Receipt(true, "KEPT"));
        when(resolver.resolve(any(), anyLong(), anyInt(), any())).thenReturn(UnfinishedOperationResolver.Result.none());
    }

    private static StepResult applied() {
        return new StepResult.Applied(null, "ref");
    }

    @Test
    void anOwnerThatIsUnavailableThenRecoversLeavesNoEscalationAndSettlesOnlyAfterTheSuccess() {
        world();
        when(steps.reassert(any(), any()))
                .thenReturn(new StepResult.Unknown("NO_RESPONSE"), applied(), new StepResult.Applied(null, "ref"));

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isZero();
        assertThat(standing).isEmpty();
        // Pass 1 retried, pass 2 applied it, pass 3 found nothing to do and nothing to retry.
        assertThat(report.passes()).isEqualTo(3);
        assertThat(report.applied()).isOne();
        assertThat(report.settled()).isTrue();
        ArgumentCaptor<String> outcome = ArgumentCaptor.forClass(String.class);
        verify(records, org.mockito.Mockito.times(3)).recordStep(any(), anyLong(), anyInt(), any(), outcome.capture());
        assertThat(outcome.getAllValues()).containsExactly("RETRY", "APPLIED", "ALREADY_APPLIED");
    }

    @Test
    void anOwnerThatStaysUnavailableNeverSettlesAndNeverEscalates() {
        world();
        when(steps.reassert(any(), any())).thenReturn(new StepResult.Unknown("NO_RESPONSE"));

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isFalse();
        assertThat(report.retrying()).isOne();
        assertThat(report.escalations()).isZero();
        verify(records, never()).raise(any());
    }

    @Test
    void aSendThatFailsIsRetriedAndNotEscalated() {
        world();
        when(steps.reassert(any(), any())).thenThrow(new IllegalStateException("broken"));

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isFalse();
        verify(records, never()).raise(any());
    }

    @Test
    void aRefusalWhileAnotherStepProgressedIsRetriedAndLaterAppliedWithoutAnEscalation() {
        world();
        RecordedStep other = new RecordedStep(UUID.randomUUID(), "wallet", Step.WALLET_HOLD, false);
        MoneyOperation otherOperation = operation.atStep(Step.WALLET_HOLD);
        when(operations.require(other.operationId())).thenReturn(otherOperation);
        when(records.recordedSteps(any())).thenReturn(List.of(hold, other));
        // The first step is refused until the second has been applied in an earlier pass.
        when(steps.reassert(any(), any()))
                .thenReturn(new StepResult.Refused("HOLD_NOT_FOUND"), applied())
                .thenReturn(applied(), applied())
                .thenReturn(applied(), applied());

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isZero();
        verify(records, never()).raise(any());
        assertThat(report.settled()).isTrue();
    }

    @Test
    void aRefusalInAPassWithoutProgressIsEscalatedForAPerson() {
        world();
        when(steps.reassert(any(), any())).thenReturn(new StepResult.Refused("HOLD_DECIDED"));

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isOne();
        assertThat(report.settled()).isTrue();
        verify(records).raise(any());
    }

    @Test
    void aLaterPassThatAppliesTheStepSupersedesItsEscalation() {
        world();
        when(steps.reassert(any(), any())).thenReturn(new StepResult.Refused("HOLD_DECIDED"), applied());
        service.reassert(INCIDENT, null);
        when(records.nextPass(INCIDENT)).thenReturn(3);

        service.reassert(INCIDENT, null);

        ArgumentCaptor<String> escalation = ArgumentCaptor.forClass(String.class);
        verify(records, org.mockito.Mockito.atLeastOnce())
                .resolve(eq(INCIDENT), eq(5L), anyInt(), escalation.capture());
        assertThat(escalation.getAllValues())
                .contains(Escalation.of(INCIDENT, 5, "wallet", operation.id(), Step.WALLET_HOLD, "X")
                        .id());
    }

    @Test
    void theStatementOfAPassNamesItsScopeAndWhatIsStillToRetry() {
        world();
        when(steps.reassert(any(), any())).thenReturn(new StepResult.Unknown("NO_RESPONSE"));

        service.reassert(INCIDENT, SCOPE);

        verify(records, org.mockito.Mockito.atLeastOnce())
                .recordPass(
                        eq(INCIDENT),
                        eq(5L),
                        anyInt(),
                        eq(SCOPE.tenantId() + "." + SCOPE.bookId()),
                        eq(0L),
                        eq(1L),
                        eq(0L),
                        anyString());
    }

    @Test
    void anIncidentThatIsNotTheOneOfTheLeaseIsRefusedBeforeAnythingIsWritten() {
        world();
        when(gate.currentIncident()).thenReturn(UUID.randomUUID().toString());

        assertThatThrownBy(() -> service.reassert(INCIDENT, null))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("INCIDENT_MISMATCH"));

        verify(records, never()).recordStep(any(), anyLong(), anyInt(), any(), any());
        verify(steps, never()).reassert(any(), any());
    }

    @Test
    void aLegacyStepIsAlwaysEscalatedAndNeverSent() {
        world();
        when(records.recordedSteps(any()))
                .thenReturn(List.of(new RecordedStep(operation.id(), "wallet", Step.WALLET_HOLD, true)));

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isOne();
        verify(steps, never()).reassert(any(), any());
    }

    private static UnfinishedOperationResolver.Result result(int inventory, int examined, int uncertain, int changed) {
        return new UnfinishedOperationResolver.Result(
                inventory, examined, inventory - changed, uncertain, changed, List.of(), List.of());
    }

    @Test
    void aPassIsNotSettledWhileAnOperationWasNotExaminedAndTheReportSaysHow() {
        world();
        when(steps.reassert(any(), any())).thenReturn(applied());
        when(resolver.resolve(any(), anyLong(), anyInt(), any())).thenReturn(result(3, 2, 0, 0));

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isFalse();
        assertThat(report.passes()).isEqualTo(12);
        assertThat(report.inventoryCount()).isEqualTo(3);
        assertThat(report.examined()).isEqualTo(2);
        assertThat(report.unfinishedAfter()).isEqualTo(3);
    }

    @Test
    void anUncertainOperationKeepsThePassUnsettled() {
        world();
        when(steps.reassert(any(), any())).thenReturn(applied());
        when(resolver.resolve(any(), anyLong(), anyInt(), any())).thenReturn(result(1, 1, 1, 0));

        assertThat(service.reassert(INCIDENT, null).settled()).isFalse();
    }

    @Test
    void anOperationThatTheResolutionMovedIsExaminedAgainInTheNextPass() {
        world();
        when(steps.reassert(any(), any())).thenReturn(applied());
        when(resolver.resolve(any(), anyLong(), anyInt(), any())).thenReturn(result(2, 2, 0, 1), result(1, 1, 0, 0));

        ReassertionService.Report report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isTrue();
        assertThat(report.inventoryCount()).isOne();
        assertThat(report.examined()).isOne();
        assertThat(report.unfinishedAfter()).isOne();
    }

    @Test
    void anEscalatedOperationIsRaisedThroughTheEscalationMechanismAndItsEndSupersedesIt() {
        world();
        when(steps.reassert(any(), any())).thenReturn(applied());
        Escalation raised = Escalation.of(
                INCIDENT,
                5,
                "wallet",
                operation.id(),
                Step.WALLET_HOLD,
                UnfinishedOperationResolver.REASON_PREFIX + "UNDISPATCHED");
        UUID ended = UUID.randomUUID();
        when(resolver.resolve(any(), anyLong(), anyInt(), any()))
                .thenReturn(new UnfinishedOperationResolver.Result(2, 2, 1, 0, 0, List.of(raised), List.of(ended)));

        service.reassert(INCIDENT, null);

        verify(records, org.mockito.Mockito.atLeastOnce()).raise(raised);
        verify(records, org.mockito.Mockito.atLeastOnce())
                .supersedeUnfinished(eq(INCIDENT), eq(5L), anyInt(), eq(ended));
    }
}
