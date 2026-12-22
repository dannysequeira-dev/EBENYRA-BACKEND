package com.ebenyra.transactions.domain.core.entities;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.valueobjects.Backoff;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationTransition;
import com.ebenyra.transactions.domain.core.valueobjects.SagaDecision;
import com.ebenyra.transactions.domain.core.valueobjects.SettlementTerms;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.StepCommand;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** The decisions of a money saga, without a framework or a database. */
class MoneyOperationTest {

    private static final Scope SCOPE = new Scope(UUID.randomUUID(), UUID.randomUUID());

    private static Money xts(long minor) {
        return Money.ofMinor(CurrencyUnit.XTS, minor);
    }

    private static MoneyOperation draft(OperationType type, long amount, long capture, long credit) {
        return MoneyOperation.draft(
                UUID.randomUUID(),
                SCOPE,
                "caller",
                type,
                "idempotency",
                "hash",
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                Product.CASINO,
                CurrencyUnit.XTS,
                amount,
                capture,
                credit);
    }

    private static MoneyOperation at(MoneyOperation operation, Step step) {
        return new MoneyOperation(
                operation.id(),
                operation.scope(),
                operation.caller(),
                operation.type(),
                operation.idempotencyKey(),
                operation.payloadHash(),
                operation.walletId(),
                operation.reservationId(),
                operation.originalOperationId(),
                operation.originalJournalId(),
                operation.product(),
                operation.currency(),
                operation.amountMinor(),
                operation.captureMinor(),
                operation.creditMinor(),
                UUID.randomUUID(),
                step,
                operation.status(),
                null,
                false,
                0,
                operation.leaseEpoch());
    }

    /** The steps a saga takes when every step is applied. */
    private static List<Step> path(MoneyOperation operation) {
        List<Step> steps = new ArrayList<>();
        Step step = operation.step();
        while (step != Step.DONE) {
            steps.add(step);
            SagaDecision decision = at(operation, step).decide(new StepResult.Applied(null, "reference"));
            step = ((SagaDecision.Advance) decision).next();
        }
        return steps;
    }

    @Test
    void everySagaTakesItsStepsInTheAdr002Order() {
        assertThat(path(draft(OperationType.DEPOSIT, 5, 0, 0)))
                .containsExactly(Step.WALLET_VERIFY, Step.LEDGER_POST, Step.WALLET_CREDIT);
        assertThat(path(draft(OperationType.RESERVE, 5, 0, 0))).containsExactly(Step.WALLET_HOLD);
        for (OperationType type :
                List.of(OperationType.FINALIZE_WIN, OperationType.FINALIZE_LOSS, OperationType.FINALIZE_PAYOUT)) {
            assertThat(path(draft(type, 5, 5, 0)))
                    .as("the hold is decided before anything is journaled")
                    .containsExactly(Step.WALLET_BIND, Step.LEDGER_POST, Step.WALLET_CAPTURE);
        }
        assertThat(path(draft(OperationType.CANCEL, 5, 0, 0))).containsExactly(Step.WALLET_BIND, Step.WALLET_RELEASE);
        assertThat(path(draft(OperationType.REVERSE, 5, 5, 8)))
                .as("funds taken back are secured before anything is journaled")
                .containsExactly(Step.WALLET_HOLD, Step.LEDGER_REVERSE, Step.WALLET_CAPTURE);
        assertThat(path(draft(OperationType.REVERSE, 5, 5, 0)))
                .containsExactly(Step.LEDGER_REVERSE, Step.WALLET_CREDIT);
        assertThat(path(draft(OperationType.REVERSE, 5, 5, 5))).containsExactly(Step.LEDGER_REVERSE);
    }

    @Test
    void aRefusalRejectsOnlyWhenNothingDurableCanHaveHappened() {
        StepResult refused = new StepResult.Refused("no");

        for (MoneyOperation first : List.of(
                draft(OperationType.DEPOSIT, 5, 0, 0),
                draft(OperationType.RESERVE, 5, 0, 0),
                draft(OperationType.REVERSE, 5, 5, 8))) {
            assertThat(first.decide(refused)).isEqualTo(new SagaDecision.Reject("no"));
        }
        assertThat(at(draft(OperationType.DEPOSIT, 5, 0, 0), Step.WALLET_CREDIT).decide(refused))
                .isEqualTo(new SagaDecision.Block("no"));
        MoneyOperation win = draft(OperationType.FINALIZE_WIN, 5, 5, 9);
        MoneyOperation cancel = draft(OperationType.CANCEL, 5, 0, 0);
        assertThat(win.decide(refused))
                .as("a refused binding has done nothing")
                .isEqualTo(new SagaDecision.Reject("no"));
        assertThat(cancel.decide(refused)).isEqualTo(new SagaDecision.Reject("no"));
        assertThat(at(win, Step.LEDGER_POST).decide(refused)).isEqualTo(new SagaDecision.Block("no"));
        assertThat(at(cancel, Step.WALLET_RELEASE).decide(refused)).isEqualTo(new SagaDecision.Block("no"));
        assertThat(win.settlement(OperationStatus.REJECTED, () -> null))
                .isEqualTo(new ReservationTransition(ReservationState.FINALIZE_PENDING, ReservationState.RESERVED));
        assertThat(draft(OperationType.RESERVE, 5, 0, 0).decide(new StepResult.Blocked("b")))
                .isEqualTo(new SagaDecision.Block("b"));
        assertThat(draft(OperationType.RESERVE, 5, 0, 0).decide(new StepResult.Unknown("u")))
                .isEqualTo(new SagaDecision.Retry("u"));
    }

    @Test
    void aReversalUsesItsOwnHoldAndTheNetAmount() {
        MoneyOperation debit = draft(OperationType.REVERSE, 100, 100, 250);

        assertThat(debit.command()).isEqualTo(new StepCommand.PlaceHold(debit.id(), xts(150)));
        MoneyOperation capture = at(debit, Step.WALLET_CAPTURE);
        assertThat(capture.command())
                .isEqualTo(new StepCommand.Capture(debit.id(), capture.journalId(), xts(150), xts(0), xts(0)));
        MoneyOperation refund = at(draft(OperationType.REVERSE, 100, 100, 0), Step.WALLET_CREDIT);
        assertThat(refund.command()).isEqualTo(new StepCommand.Credit(refund.journalId(), xts(100)));
    }

    @Test
    void aSettlementCapturesItsReservationAndReleasesNothing() {
        MoneyOperation win = at(draft(OperationType.FINALIZE_WIN, 100, 100, 250), Step.WALLET_CAPTURE);

        assertThat(win.command())
                .isEqualTo(new StepCommand.Capture(win.reservationId(), win.journalId(), xts(100), xts(0), xts(250)));
        assertThat(win.commandKey()).isEqualTo(win.id() + ":WALLET_CAPTURE");
    }

    @Test
    void aReservationEndsWithItsOperation() {
        assertThat(draft(OperationType.RESERVE, 5, 0, 0).settlement(OperationStatus.REJECTED, () -> null))
                .isEqualTo(
                        new ReservationTransition(ReservationState.RESERVE_PENDING, ReservationState.RESERVE_REJECTED));
        MoneyOperation reversal = draft(OperationType.REVERSE, 5, 5, 8);
        assertThat(reversal.settlement(OperationStatus.REJECTED, () -> OperationType.FINALIZE_LOSS))
                .as("a refused reversal leaves the original settlement in force")
                .isEqualTo(new ReservationTransition(ReservationState.REVERSAL_PENDING, ReservationState.SETTLED_LOSS));
        assertThatThrownBy(
                        () -> draft(OperationType.DEPOSIT, 5, 0, 0).settlement(OperationStatus.SUCCEEDED, () -> null))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void decisionTermsFollowTheStake() {
        Reservation reservation = new Reservation(
                UUID.randomUUID(),
                "caller",
                UUID.randomUUID(),
                Product.CASINO,
                CurrencyUnit.XTS,
                100,
                ReservationState.RESERVED,
                0);

        assertThat(reservation.terms(OperationType.CANCEL, null))
                .isEqualTo(new SettlementTerms(xts(0), xts(0), xts(0)));
        assertThat(reservation.terms(OperationType.FINALIZE_WIN, xts(250)))
                .isEqualTo(new SettlementTerms(xts(100), xts(250), xts(0)));
        assertThatThrownBy(() -> reservation.terms(OperationType.FINALIZE_LOSS, null))
                .isInstanceOf(Problem.class);
        assertThatThrownBy(() -> reservation.requireFullLoss(xts(99))).isInstanceOf(Problem.class);
        assertThatThrownBy(() -> reservation.requireAllows(OperationType.FINALIZE_PAYOUT))
                .isInstanceOf(Problem.class);
    }

    @Test
    void theRetryDelayDoublesUpToItsCeiling() {
        Backoff backoff = new Backoff(java.time.Duration.ofSeconds(1), java.time.Duration.ofSeconds(10));

        assertThat(List.of(backoff.delay(-1), backoff.delay(0), backoff.delay(3), backoff.delay(1000)))
                .extracting(java.time.Duration::toSeconds)
                .containsExactly(1L, 1L, 8L, 10L);
    }
}
