package com.ebenyra.transactions.domain.service.saga;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ebenyra.common.application.ports.AdmissionMode;
import com.ebenyra.common.application.ports.AdmittedContext;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.entities.Escalation;
import com.ebenyra.transactions.domain.core.entities.MoneyOperation;
import com.ebenyra.transactions.domain.core.entities.OperationUnderResolution;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.OwnerAnswer;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationTransition;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.UnfinishedClassification;
import com.ebenyra.transactions.domain.service.dto.message.OperationMessage;
import com.ebenyra.transactions.domain.service.ports.dataaccess.MoneyOperations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.Reservations;
import com.ebenyra.transactions.domain.service.ports.dataaccess.RestoreRecords;
import com.ebenyra.transactions.domain.service.ports.output.MoneyMetrics;
import com.ebenyra.transactions.domain.service.ports.output.OperationEvents;
import com.ebenyra.transactions.domain.service.ports.output.OwnerReceipts;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

/**
 * The resolver with fakes: it writes only under RESOLVE and in one transaction per operation, reads the owners
 * outside any transaction, loses cleanly to a competing writer, and does the same again when it is repeated.
 */
class UnfinishedOperationResolverTest {

    private static final UUID INCIDENT = UUID.randomUUID();
    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());
    private static final UUID JOURNAL = UUID.randomUUID();

    /** Records the modes it was asked for, whether work runs inside it, and whether it was rolled back. */
    private static final class Transactions implements UnitOfWork {
        final List<AdmissionMode> modes = new ArrayList<>();
        boolean inside;
        int rolledBack;
        AdmittedContext admission = new AdmittedContext(5, INCIDENT.toString(), "REASSERTING");

        @Override
        public <T> T required(Function<Transaction, T> work) {
            throw new AssertionError("The resolver writes only admitted");
        }

        @Override
        public <T> T admitted(AdmissionMode mode, Function<Transaction, T> work) {
            modes.add(mode);
            inside = true;
            try {
                return work.apply(() -> rolledBack++);
            } finally {
                inside = false;
            }
        }

        @Override
        public <T> T admittedWith(AdmissionMode mode, Function<AdmittedContext, T> work) {
            modes.add(mode);
            inside = true;
            try {
                return work.apply(admission);
            } catch (RuntimeException e) {
                rolledBack++;
                throw e;
            } finally {
                inside = false;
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
    }

    private final Transactions transaction = new Transactions();
    private final MoneyOperations operations = mock(MoneyOperations.class);
    private final Reservations reservations = mock(Reservations.class);
    private final OperationEvents events = mock(OperationEvents.class);
    private final OwnerReceipts receipts = mock(OwnerReceipts.class);
    private final RestoreRecords records = mock(RestoreRecords.class);
    private final MoneyMetrics metrics = mock(MoneyMetrics.class);
    private final UnfinishedOperationResolver resolver =
            new UnfinishedOperationResolver(operations, reservations, events, receipts, records, metrics, transaction);

    private static MoneyOperation operation(OperationType type, Step step, int attempts) {
        return new MoneyOperation(
                UUID.randomUUID(),
                SCOPE,
                "caller",
                type,
                "key",
                "a".repeat(64),
                UUID.randomUUID(),
                type == OperationType.DEPOSIT ? null : UUID.randomUUID(),
                null,
                null,
                null,
                CurrencyUnit.XTS,
                1000,
                0,
                0,
                step == Step.WALLET_CREDIT ? JOURNAL : null,
                step,
                OperationStatus.PENDING,
                null,
                false,
                attempts,
                1);
    }

    private void inventory(MoneyOperation... pending) {
        when(operations.unfinished(any()))
                .thenReturn(java.util.Arrays.stream(pending)
                        .map(operation -> new OperationUnderResolution(operation, false, false))
                        .toList());
        when(operations.countUnfinished(any())).thenReturn((long) pending.length);
    }

    private void owner(Step step, OwnerAnswer answer) {
        when(receipts.read(any(), eq(step))).thenAnswer(call -> {
            assertThat(transaction.inside)
                    .as("an owner is read inside a transaction")
                    .isFalse();
            return answer;
        });
    }

    private static OwnerAnswer applied() {
        return new OwnerAnswer.Confirmed("movement", null);
    }

    private UnfinishedOperationResolver.Result resolve() {
        return resolver.resolve(INCIDENT, 5, 1, null);
    }

    @Test
    void staleEpochCannotResolveUnfinishedOperation() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, Step.WALLET_CREDIT, 0);
        inventory(operation);
        owner(Step.WALLET_CREDIT, applied());
        when(operations.resolveAdvance(any(), eq(Step.DONE), any())).thenReturn(true);
        transaction.admission = new AdmittedContext(6, INCIDENT.toString(), "REASSERTING");

        assertThatThrownBy(this::resolve)
                .isInstanceOfSatisfying(
                        Problem.class, problem -> assertThat(problem.code()).isEqualTo("RECOVERY_EPOCH_MISMATCH"));

        verify(operations, never()).resolveAdvance(any(), any(), any());
        verifyNoInteractions(records, events, reservations, metrics);
    }

    @Test
    void aDepositWhoseCreditTheWalletHoldsIsFinishedExactlyAsTheSagaWouldFinishItAndNothingIsSent() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, Step.WALLET_CREDIT, 0);
        inventory(operation);
        owner(Step.WALLET_CREDIT, applied());
        when(operations.resolveAdvance(any(), eq(Step.DONE), any())).thenReturn(true);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(result.complete()).isTrue();
        assertThat(result.changed()).isOne();
        assertThat(result.ended()).containsExactly(operation.id());
        assertThat(result.escalations()).isEmpty();
        // What is stated to the control plane is what was recorded: where it stood, where it went and the class.
        assertThat(result.operations()).singleElement().satisfies(stated -> {
            assertThat(stated.operationId()).isEqualTo(operation.id());
            assertThat(stated.scope()).isEqualTo(SCOPE.tenantId() + "." + SCOPE.bookId());
            assertThat(stated.type()).isEqualTo("DEPOSIT");
            assertThat(stated.before()).isEqualTo(Step.WALLET_CREDIT);
            assertThat(stated.after()).isEqualTo(Step.DONE);
            assertThat(stated.classification()).isEqualTo(UnfinishedClassification.CONFIRMED);
            assertThat(stated.receiptsDigest()).matches("[0-9a-f]{64}");
            assertThat(stated.line()).isEqualTo(operation.id() + ":WALLET_CREDIT:CONFIRMED:DONE");
        });
        assertThat(result.inventoryDigest())
                .isEqualTo(com.ebenyra.common.domain.identity.Digests.sha256Hex(
                        operation.id() + ":WALLET_CREDIT:CONFIRMED:DONE"));
        InOrder order = inOrder(operations, events, records);
        order.verify(operations).resolveAdvance(operation, Step.DONE, null);
        order.verify(operations).resolveReceipt(operation.id(), Step.WALLET_CREDIT, "movement");
        order.verify(events)
                .publish(
                        SCOPE,
                        new OperationMessage(
                                "MoneyOperationCommitted",
                                operation.id(),
                                1L,
                                Map.of("type", "DEPOSIT", "currency", "XTS")));
        order.verify(records)
                .recordOperation(
                        eq(INCIDENT),
                        eq(5L),
                        eq(1),
                        eq(operation),
                        eq(Step.DONE),
                        eq(UnfinishedClassification.CONFIRMED),
                        eq("FINISHED"),
                        anyString());
        assertThat(transaction.modes).containsOnly(AdmissionMode.RESOLVE);
        verify(metrics).operationFinished(OperationType.DEPOSIT, OperationStatus.SUCCEEDED);
    }

    @Test
    void aChainIsAdvancedStepByStepWithTheJournalOfTheLedgerAndItsReceipts() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, Step.WALLET_VERIFY, 0);
        inventory(operation);
        owner(Step.LEDGER_POST, new OwnerAnswer.Confirmed(JOURNAL.toString(), JOURNAL));
        owner(Step.WALLET_CREDIT, new OwnerAnswer.NotFound());
        when(operations.resolveAdvance(any(), any(), any())).thenReturn(true);

        UnfinishedOperationResolver.Result result = resolve();

        InOrder order = inOrder(operations);
        order.verify(operations).resolveAdvance(operation, Step.LEDGER_POST, null);
        order.verify(operations)
                .resolveReceipt(
                        operation.id(), Step.WALLET_VERIFY, operation.walletId().toString());
        order.verify(operations)
                .resolveAdvance(operation.resolvedTo(Step.LEDGER_POST, null), Step.WALLET_CREDIT, JOURNAL);
        order.verify(operations).resolveReceipt(operation.id(), Step.LEDGER_POST, JOURNAL.toString());
        // The operation is escalated where the evidence stops, not finished.
        assertThat(result.ended()).isEmpty();
        assertThat(result.escalations()).hasSize(1);
        assertThat(result.escalations().getFirst().step()).isEqualTo("WALLET_CREDIT");
        assertThat(result.escalations().getFirst().owner()).isEqualTo("wallet");
        assertThat(result.escalations().getFirst().reason()).isEqualTo("UNFINISHED_UNDISPATCHED");
        verify(events, never()).publish(any(), any());
    }

    @Test
    void whatTheOwnerDoesNotHoldIsOnlyRecordedAndEscalatedNeverAdvancedOrRejected() {
        MoneyOperation operation = operation(OperationType.RESERVE, Step.WALLET_HOLD, 2);
        inventory(operation);
        owner(Step.WALLET_HOLD, new OwnerAnswer.NotFound());
        when(operations.resolveHold(any())).thenReturn(true);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(result.complete()).isTrue();
        assertThat(result.changed()).isZero();
        assertThat(result.unfinishedAfter()).isOne();
        assertThat(result.escalations())
                .extracting(Escalation::reason)
                .containsExactly("UNFINISHED_MISSING_RECEIPT_UNCERTAIN");
        // Stated where it stood, as unfinished: nothing moved it.
        assertThat(result.operations()).singleElement().satisfies(stated -> {
            assertThat(stated.before()).isEqualTo(Step.WALLET_HOLD);
            assertThat(stated.after()).isEqualTo(Step.WALLET_HOLD);
            assertThat(stated.classification()).isEqualTo(UnfinishedClassification.MISSING_RECEIPT_UNCERTAIN);
        });
        verify(operations, never()).resolveAdvance(any(), any(), any());
        verify(operations, never()).resolveReject(any(), any());
        verify(operations, never()).resolveReceipt(any(), any(), any());
        verify(reservations, never()).move(any(), any());
        verify(records)
                .recordOperation(
                        eq(INCIDENT),
                        eq(5L),
                        eq(1),
                        eq(operation),
                        eq(Step.WALLET_HOLD),
                        eq(UnfinishedClassification.MISSING_RECEIPT_UNCERTAIN),
                        eq("ESCALATED"),
                        anyString());
    }

    @Test
    void aLostCompareAndSetWritesNothingAndTheOperationIsNotCountedAsExamined() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, Step.WALLET_CREDIT, 0);
        inventory(operation);
        owner(Step.WALLET_CREDIT, applied());
        when(operations.resolveAdvance(any(), any(), any())).thenReturn(false);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(result.examined()).isZero();
        assertThat(result.complete()).isFalse();
        assertThat(result.ended()).isEmpty();
        assertThat(result.escalations()).isEmpty();
        // An operation that was not examined is not stated as examined.
        assertThat(result.operations()).isEmpty();
        assertThat(result.inventoryDigest()).isEqualTo(com.ebenyra.common.domain.identity.Digests.sha256Hex(""));
        assertThat(transaction.rolledBack).isOne();
        verify(records, never()).recordOperation(any(), anyLong(), anyInt(), any(), any(), any(), any(), any());
        verify(events, never()).publish(any(), any());
        verify(metrics, never()).operationFinished(any(), any());
    }

    @Test
    void aRecordThatIsNoLongerHeldByTheObservedStateLosesToo() {
        MoneyOperation operation = operation(OperationType.RESERVE, Step.WALLET_HOLD, 0);
        inventory(operation);
        owner(Step.WALLET_HOLD, new OwnerAnswer.NotFound());
        when(operations.resolveHold(any())).thenReturn(false);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(result.examined()).isZero();
        assertThat(result.escalations()).isEmpty();
        verify(records, never()).recordOperation(any(), anyLong(), anyInt(), any(), any(), any(), any(), any());
    }

    @Test
    void aFailureBetweenTheReadAndTheWriteLeavesNothingAndTheNextPassDoesTheSame() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, Step.WALLET_CREDIT, 0);
        inventory(operation);
        owner(Step.WALLET_CREDIT, applied());
        when(operations.resolveAdvance(any(), any(), any())).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("the database went away"))
                .doNothing()
                .when(operations)
                .resolveReceipt(any(), any(), any());

        UnfinishedOperationResolver.Result crashed = resolve();
        UnfinishedOperationResolver.Result repeated = resolve();

        assertThat(crashed.examined()).isZero();
        assertThat(crashed.ended()).isEmpty();
        assertThat(crashed.complete()).isFalse();
        // The failed transaction was rolled back by its unit of work, so the repeat reads and writes it whole.
        assertThat(repeated.complete()).isTrue();
        assertThat(repeated.ended()).containsExactly(operation.id());
        verify(records, times(1)).recordOperation(any(), anyLong(), anyInt(), any(), any(), any(), any(), any());
        // The crash came before the terminal event, so only the whole repeat published it.
        verify(events, times(1)).publish(any(), any());
    }

    @Test
    void anOwnerThatCannotBeReadIsRetriedAndKeepsThePassUnsettled() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, Step.WALLET_CREDIT, 0);
        inventory(operation);
        when(receipts.read(any(), any())).thenThrow(new IllegalStateException("boom"));
        when(operations.resolveHold(any())).thenReturn(true);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(result.uncertain()).isOne();
        assertThat(result.complete()).isFalse();
        assertThat(result.escalations()).isEmpty();
        verify(records)
                .recordOperation(
                        any(),
                        anyLong(),
                        anyInt(),
                        any(),
                        any(),
                        eq(UnfinishedClassification.UNCERTAIN),
                        eq("RETRY"),
                        anyString());
    }

    @Test
    void aStoredRefusalOfTheFirstStepRejectsTheOperationAndReturnsTheStakeThroughTheExistingRule() {
        MoneyOperation operation = operation(OperationType.FINALIZE_WIN, Step.WALLET_BIND, 0);
        inventory(operation);
        owner(Step.WALLET_BIND, new OwnerAnswer.Denied("HOLD_NOT_ACTIVE"));
        owner(Step.LEDGER_POST, new OwnerAnswer.NotFound());
        when(operations.resolveReject(any(), anyString())).thenReturn(true);
        when(reservations.move(any(), any())).thenReturn(true);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(result.ended()).containsExactly(operation.id());
        assertThat(result.escalations()).isEmpty();
        verify(operations).resolveReject(operation, "HOLD_NOT_ACTIVE");
        verify(reservations)
                .move(
                        operation.reservationId(),
                        new ReservationTransition(ReservationState.FINALIZE_PENDING, ReservationState.RESERVED));
        verify(events)
                .publish(
                        SCOPE,
                        new OperationMessage(
                                "MoneyOperationRejected",
                                operation.id(),
                                1L,
                                Map.of("type", "FINALIZE_WIN", "currency", "XTS")));
        verify(operations, never()).resolveAdvance(any(), any(), any());
        verify(metrics).operationFinished(OperationType.FINALIZE_WIN, OperationStatus.REJECTED);
    }

    @Test
    void aReservationThatAnotherDecisionAlreadySettledRollsTheFinishBackAndEscalatesACompetingDecision() {
        MoneyOperation operation = operation(OperationType.RESERVE, Step.WALLET_HOLD, 0);
        inventory(operation);
        owner(Step.WALLET_HOLD, applied());
        when(operations.resolveAdvance(any(), any(), any())).thenReturn(true);
        when(operations.resolveHold(any())).thenReturn(true);
        when(reservations.move(any(), any())).thenReturn(false);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(transaction.rolledBack).isOne();
        assertThat(result.ended()).isEmpty();
        assertThat(result.examined()).isOne();
        assertThat(result.escalations())
                .extracting(Escalation::reason)
                .containsExactly("UNFINISHED_COMPETING_DECISION");
        ArgumentCaptor<UnfinishedClassification> recorded = ArgumentCaptor.forClass(UnfinishedClassification.class);
        verify(records, times(1))
                .recordOperation(
                        any(),
                        anyLong(),
                        anyInt(),
                        any(),
                        eq(Step.WALLET_HOLD),
                        recorded.capture(),
                        eq("ESCALATED"),
                        anyString());
        assertThat(recorded.getValue()).isEqualTo(UnfinishedClassification.COMPETING_DECISION);
        // The statement says what was recorded: a competing decision at the step it stood, never a confirmed finish.
        assertThat(result.operations()).singleElement().satisfies(stated -> {
            assertThat(stated.classification()).isEqualTo(UnfinishedClassification.COMPETING_DECISION);
            assertThat(stated.before()).isEqualTo(Step.WALLET_HOLD);
            assertThat(stated.after()).isEqualTo(Step.WALLET_HOLD);
        });
        verify(events, never()).publish(any(), any());
        verify(metrics, never()).operationFinished(any(), any());
    }

    @Test
    void everyOperationOfTheInventoryIsExaminedAndNothingIsSkippedForAnotherOnesFailure() {
        MoneyOperation first = operation(OperationType.DEPOSIT, Step.WALLET_CREDIT, 0);
        MoneyOperation second = operation(OperationType.RESERVE, Step.WALLET_HOLD, 0);
        inventory(first, second);
        owner(Step.WALLET_CREDIT, applied());
        owner(Step.WALLET_HOLD, new OwnerAnswer.NotFound());
        when(operations.resolveAdvance(any(), any(), any())).thenReturn(false);
        when(operations.resolveHold(any())).thenReturn(true);

        UnfinishedOperationResolver.Result result = resolve();

        assertThat(result.inventory()).isEqualTo(2);
        assertThat(result.examined()).isOne();
        verify(operations).resolveHold(second);
    }

    @Test
    void anEscalatedOperationThatALaterPassEndsIsReportedAsEndedSoItsEscalationIsSuperseded() {
        MoneyOperation operation = operation(OperationType.DEPOSIT, Step.WALLET_CREDIT, 0);
        inventory(operation);
        owner(Step.WALLET_CREDIT, applied());
        when(operations.resolveAdvance(any(), any(), any())).thenReturn(true);

        assertThat(resolve().ended()).containsExactly(operation.id());
    }
}
