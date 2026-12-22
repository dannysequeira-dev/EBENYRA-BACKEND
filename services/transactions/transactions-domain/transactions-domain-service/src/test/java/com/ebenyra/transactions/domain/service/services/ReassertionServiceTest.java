package com.ebenyra.transactions.domain.service.services;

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

import com.ebenyra.common.application.ports.AdmissionGate;
import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Escalation;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.RecordedStep;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification;
import com.ebenyra.transactions.domain.service.dto.response.ReassertionReport;
import com.ebenyra.transactions.domain.service.ports.dataaccess.IncidentLock;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.RestoreRecords;
import com.ebenyra.transactions.domain.service.ports.input.service.ReassertionService;
import com.ebenyra.transactions.domain.service.ports.output.RecoveryControlEvidence;
import com.ebenyra.transactions.domain.service.ports.output.SagaSteps;
import com.ebenyra.transactions.domain.service.saga.UnfinishedOperationResolver;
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
    private AdmittedContext admission = new AdmittedContext(5, INCIDENT.toString(), "REASSERTING");
    private final UnitOfWork inline = new UnitOfWork() {
        @Override
        public <T> T required(Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            return work.apply(() -> {});
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            return work.apply(admission);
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
            new ReassertionServiceImpl(records, operations, steps, evidence, gate, inline, NO_LOCK, resolver);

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
    void staleEpochCannotRecordReassertionPass() {
        world();
        when(records.recordedSteps(any())).thenReturn(List.of());
        admission = new AdmittedContext(6, INCIDENT.toString(), "REASSERTING");

        assertThatThrownBy(() -> service.reassert(INCIDENT, null))
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_EPOCH_MISMATCH"));

        verify(records, never())
                .recordPass(any(), anyLong(), anyInt(), anyString(), anyLong(), anyLong(), anyLong(), anyString());
        verify(evidence, never()).submit(any(), any());
    }

    @Test
    void anOwnerThatIsUnavailableThenRecoversLeavesNoEscalationAndSettlesOnlyAfterTheSuccess() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L)))
                .thenReturn(new StepResult.Unknown("NO_RESPONSE"), applied(), new StepResult.Applied(null, "ref"));

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isZero();
        assertThat(standing).isEmpty();
        // Pass 1 retried, pass 2 applied it, pass 3 found nothing to do and nothing to retry.
        assertThat(report.passes()).isEqualTo(3);
        assertThat(report.applied()).isOne();
        assertThat(report.settled()).isTrue();
        ArgumentCaptor<String> outcome = ArgumentCaptor.forClass(String.class);
        verify(records, org.mockito.Mockito.times(3)).recordStep(any(), anyLong(), anyInt(), any(), outcome.capture());
        assertThat(outcome.getAllValues()).containsExactly("RETRY", "APPLIED", "ALREADY_APPLIED");
        verify(steps, org.mockito.Mockito.times(3)).reassert(any(), any(), eq(INCIDENT), eq(5L));
    }

    @Test
    void anOwnerThatStaysUnavailableNeverSettlesAndNeverEscalates() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(new StepResult.Unknown("NO_RESPONSE"));

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isFalse();
        assertThat(report.retrying()).isOne();
        assertThat(report.escalations()).isZero();
        verify(records, never()).raise(any());
    }

    @Test
    void aSendThatFailsIsRetriedAndNotEscalated() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenThrow(new IllegalStateException("broken"));

        ReassertionReport report = service.reassert(INCIDENT, null);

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
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L)))
                .thenReturn(new StepResult.Refused("HOLD_NOT_FOUND"), applied())
                .thenReturn(applied(), applied())
                .thenReturn(applied(), applied());

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isZero();
        verify(records, never()).raise(any());
        assertThat(report.settled()).isTrue();
    }

    @Test
    void aRefusalInAPassWithoutProgressIsEscalatedForAPerson() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(new StepResult.Refused("HOLD_DECIDED"));

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isOne();
        assertThat(report.settled()).isTrue();
        verify(records).raise(any());
    }

    @Test
    void aLaterPassThatAppliesTheStepSupersedesItsEscalation() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L)))
                .thenReturn(new StepResult.Refused("HOLD_DECIDED"), applied());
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
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(new StepResult.Unknown("NO_RESPONSE"));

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
        verify(steps, never()).reassert(any(), any(), any(), anyLong());
    }

    @Test
    void aLegacyStepIsAlwaysEscalatedAndNeverSent() {
        world();
        when(records.recordedSteps(any()))
                .thenReturn(List.of(new RecordedStep(operation.id(), "wallet", Step.WALLET_HOLD, true)));

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.escalations()).isOne();
        verify(steps, never()).reassert(any(), any(), any(), anyLong());
    }

    private static UnfinishedOperationResolver.Result result(int inventory, int examined, int uncertain, int changed) {
        return new UnfinishedOperationResolver.Result(
                inventory, examined, inventory - changed, uncertain, changed, List.of(), List.of());
    }

    @Test
    void aPassIsNotSettledWhileAnOperationWasNotExaminedAndTheReportSaysHow() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(applied());
        when(resolver.resolve(any(), anyLong(), anyInt(), any())).thenReturn(result(3, 2, 0, 0));

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isFalse();
        assertThat(report.passes()).isEqualTo(12);
        assertThat(report.inventoryCount()).isEqualTo(3);
        assertThat(report.examined()).isEqualTo(2);
        assertThat(report.unfinishedAfter()).isEqualTo(3);
    }

    @Test
    void anUncertainOperationKeepsThePassUnsettled() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(applied());
        when(resolver.resolve(any(), anyLong(), anyInt(), any())).thenReturn(result(1, 1, 1, 0));

        assertThat(service.reassert(INCIDENT, null).settled()).isFalse();
    }

    @Test
    void anOperationThatTheResolutionMovedIsExaminedAgainInTheNextPass() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(applied());
        when(resolver.resolve(any(), anyLong(), anyInt(), any())).thenReturn(result(2, 2, 0, 1), result(1, 1, 0, 0));

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isTrue();
        assertThat(report.inventoryCount()).isOne();
        assertThat(report.examined()).isOne();
        assertThat(report.unfinishedAfter()).isOne();
    }

    @Test
    void anEscalatedOperationIsRaisedThroughTheEscalationMechanismAndItsEndSupersedesIt() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(applied());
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

    // ---- ADR-024 slice H1-C: what the pass states to the control plane about the operations ----

    private UnfinishedOperationResolver.ExaminedOperation examined(
            UUID id, Step before, Step after, UnfinishedClassification classification) {
        return new UnfinishedOperationResolver.ExaminedOperation(
                id, SCOPE.tenantId() + "." + SCOPE.bookId(), "DEPOSIT", before, after, classification, "c".repeat(64));
    }

    private List<String> statedTexts() {
        ArgumentCaptor<byte[]> statements = ArgumentCaptor.forClass(byte[].class);
        verify(evidence, org.mockito.Mockito.atLeastOnce()).submit(eq(INCIDENT), statements.capture());
        return statements.getAllValues().stream()
                .map(bytes -> new String(bytes, java.nio.charset.StandardCharsets.UTF_8))
                .toList();
    }

    @Test
    void everyPassIsStatedAsAPassOfVersionTwoAfterTheOperationsItExaminedAndTheyRecomputeItsInventoryDigest() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(applied());
        UUID stuck = UUID.fromString("00000000-0000-4000-8000-0000000000b2");
        UUID left = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
        UnfinishedOperationResolver.ExaminedOperation first =
                examined(stuck, Step.LEDGER_POST, Step.LEDGER_POST, UnfinishedClassification.UNDISPATCHED);
        UnfinishedOperationResolver.ExaminedOperation second =
                examined(left, Step.WALLET_CREDIT, Step.WALLET_CREDIT, UnfinishedClassification.QUARANTINED);
        when(resolver.resolve(any(), anyLong(), anyInt(), any()))
                .thenReturn(new UnfinishedOperationResolver.Result(
                        2, 2, 2, 0, 0, List.of(), List.of(), List.of(first, second)));

        ReassertionReport report = service.reassert(INCIDENT, null);

        assertThat(report.settled()).isTrue();
        List<String> texts = statedTexts();
        // The pass/1 of earlier versions is no longer stated.
        assertThat(texts).noneMatch(text -> text.startsWith("ebenyra-recovery-reassertion-pass/1\n"));
        List<String> operations = texts.stream()
                .filter(text -> text.startsWith("ebenyra-recovery-operation/1\n"))
                .toList();
        assertThat(operations).hasSize(2 * report.passes());
        assertThat(operations.getFirst())
                .contains("pass=1\n")
                .contains("operation=" + stuck + "\n")
                .contains("scope=" + SCOPE.tenantId() + "." + SCOPE.bookId() + "\n")
                .contains("type=DEPOSIT\n")
                .contains("step-before=LEDGER_POST\n")
                .contains("step-after=LEDGER_POST\n")
                .contains("class=UNDISPATCHED\n")
                .contains("receipts-digest=" + "c".repeat(64) + "\n");
        String lastPass = texts.stream()
                .filter(text -> text.startsWith("ebenyra-recovery-reassertion-pass/2\n"))
                .reduce((earlier, later) -> later)
                .orElseThrow();
        String expected = com.ebenyra.common.domain.identity.Digests.sha256Hex(
                java.util.stream.Stream.of(first.line(), second.line())
                        .sorted()
                        .collect(java.util.stream.Collectors.joining("\n")));
        assertThat(lastPass)
                .contains("inventory-count=2\n")
                .contains("inventory-digest=" + expected + "\n")
                .contains("unfinished-after=2\n")
                .contains("examined=2\n")
                .contains("retrying=0\n");
        // The operations of a pass come before the pass that states how many it examined.
        assertThat(texts.indexOf(operations.getFirst())).isLessThan(texts.indexOf(lastPass));
        // The line is the one that the control plane computes: operation:stepBefore:class:stepAfter.
        assertThat(first.line()).isEqualTo(stuck + ":LEDGER_POST:UNDISPATCHED:LEDGER_POST");
    }

    @Test
    void anOperationThatMustBeReadAgainCountsAsAStepToRetryInTheStatementSoThatNoFinishedPassHidesIt() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(applied());
        UUID read = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
        UnfinishedOperationResolver.ExaminedOperation one =
                examined(read, Step.LEDGER_POST, Step.LEDGER_POST, UnfinishedClassification.UNCERTAIN);
        // Three operations began the pass; one was examined and was uncertain; one was lost to a competing change.
        when(resolver.resolve(any(), anyLong(), anyInt(), any()))
                .thenReturn(
                        new UnfinishedOperationResolver.Result(3, 2, 3, 1, 0, List.of(), List.of(), List.of(one, one)));

        service.reassert(INCIDENT, null);

        String pass = statedTexts().stream()
                .filter(text -> text.startsWith("ebenyra-recovery-reassertion-pass/2\n"))
                .findFirst()
                .orElseThrow();
        // The retrying of the statement: no step to send again, one operation not examined, one without an answer.
        assertThat(pass)
                .contains("retrying=2\n")
                .contains("inventory-count=3\n")
                .contains("examined=2\n")
                .contains("unfinished-after=3\n");
    }

    @Test
    void aPassWithNoUnfinishedOperationStatesAnEmptyInventoryWithTheDigestOfNothing() {
        world();
        when(steps.reassert(any(), any(), eq(INCIDENT), eq(5L))).thenReturn(applied());

        service.reassert(INCIDENT, null);

        assertThat(statedTexts())
                .anyMatch(text -> text.startsWith("ebenyra-recovery-reassertion-pass/2\n")
                        && text.contains("inventory-count=0\n")
                        && text.contains(
                                "inventory-digest=" + com.ebenyra.common.domain.identity.Digests.sha256Hex("") + "\n")
                        && text.contains("examined=0\n"));
        assertThat(statedTexts()).noneMatch(text -> text.startsWith("ebenyra-recovery-operation/1\n"));
    }

    @Test
    void statingAPassAgainStatesTheSameBytes() {
        UUID id = UUID.fromString("00000000-0000-4000-8000-0000000000b1");
        UnfinishedOperationResolver.ExaminedOperation operationOne =
                examined(id, Step.LEDGER_POST, Step.LEDGER_POST, UnfinishedClassification.UNDISPATCHED);
        assertThat(RecoveryStatements.operation(INCIDENT, 5, 2, operationOne))
                .isEqualTo(RecoveryStatements.operation(INCIDENT, 5, 2, operationOne));
        assertThat(RecoveryStatements.pass(INCIDENT, 5, 2, "ALL", 0, 0, 1, "d".repeat(64), 1, "e".repeat(64), 1, 1))
                .isEqualTo(RecoveryStatements.pass(
                        INCIDENT, 5, 2, "ALL", 0, 0, 1, "d".repeat(64), 1, "e".repeat(64), 1, 1));
    }
}
