package com.ebenyra.transactions.domain.core.entities;

import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.policies.SagaPlan;
import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.Product;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationTransition;
import com.ebenyra.transactions.domain.core.valueobjects.SagaDecision;
import com.ebenyra.transactions.domain.core.valueobjects.Step;
import com.ebenyra.transactions.domain.core.valueobjects.StepCommand;
import com.ebenyra.transactions.domain.core.valueobjects.StepResult;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The aggregate of a money saga: a persisted intent and its progress. Everything except the saga
 * progress fields is immutable. It decides what each step asks for and what its result means.
 */
public record MoneyOperation(
        UUID id,
        Scope scope,
        String caller,
        OperationType type,
        String idempotencyKey,
        String payloadHash,
        UUID walletId,
        UUID reservationId,
        UUID originalOperationId,
        UUID originalJournalId,
        Product product,
        CurrencyUnit currency,
        long amountMinor,
        long captureMinor,
        long creditMinor,
        UUID journalId,
        Step step,
        OperationStatus status,
        String statusReason,
        boolean recoveryBlocked,
        int attempts,
        long leaseEpoch) {

    /** A new intent at the first step of its saga, leased to whoever persists it. */
    public static MoneyOperation draft(
            UUID id,
            Scope scope,
            String caller,
            OperationType type,
            String idempotencyKey,
            String payloadHash,
            UUID walletId,
            UUID reservationId,
            UUID originalOperationId,
            UUID originalJournalId,
            Product product,
            CurrencyUnit currency,
            long amountMinor,
            long captureMinor,
            long creditMinor) {
        long net = type == OperationType.REVERSE ? Math.subtractExact(creditMinor, captureMinor) : 0;
        return new MoneyOperation(
                id,
                scope,
                caller,
                type,
                idempotencyKey,
                payloadHash,
                walletId,
                reservationId,
                originalOperationId,
                originalJournalId,
                product,
                currency,
                amountMinor,
                captureMinor,
                creditMinor,
                null,
                SagaPlan.first(type, net),
                OperationStatus.PENDING,
                null,
                false,
                0,
                1);
    }

    /** The same operation positioned at another step, to send a recorded step again. Nothing is persisted. */
    public MoneyOperation atStep(Step other) {
        return new MoneyOperation(
                id,
                scope,
                caller,
                type,
                idempotencyKey,
                payloadHash,
                walletId,
                reservationId,
                originalOperationId,
                originalJournalId,
                product,
                currency,
                amountMinor,
                captureMinor,
                creditMinor,
                journalId,
                other,
                status,
                statusReason,
                recoveryBlocked,
                attempts,
                leaseEpoch);
    }

    /**
     * The operation as it stands after a resolution moved it to the next step: attempts start again, the journal
     * stays once it is set, and the last step makes it succeed. Nothing is persisted.
     */
    public MoneyOperation resolvedTo(Step next, UUID confirmedJournalId) {
        return new MoneyOperation(
                id,
                scope,
                caller,
                type,
                idempotencyKey,
                payloadHash,
                walletId,
                reservationId,
                originalOperationId,
                originalJournalId,
                product,
                currency,
                amountMinor,
                captureMinor,
                creditMinor,
                journalId != null ? journalId : confirmedJournalId,
                next,
                next == Step.DONE ? OperationStatus.SUCCEEDED : status,
                statusReason,
                recoveryBlocked,
                0,
                leaseEpoch + 1);
    }

    public Money amount() {
        return Money.ofMinor(currency, amountMinor);
    }

    public Money capture() {
        return Money.ofMinor(currency, captureMinor);
    }

    public Money credit() {
        return Money.ofMinor(currency, creditMinor);
    }

    /** For reversals: positive when funds must be taken back from the wallet. */
    public long net() {
        return type == OperationType.REVERSE ? Math.subtractExact(creditMinor, captureMinor) : 0;
    }

    /** Derived from the operation and step, so every retry of a step is the same command. */
    public String commandKey() {
        return commandKey(step);
    }

    /** The key under which an owner holds the effect of a step of this operation, whichever step it stands at. */
    public String commandKey(Step of) {
        return id + ":" + of;
    }

    public StepCommand command() {
        boolean reversal = type == OperationType.REVERSE;
        return switch (step) {
            case WALLET_VERIFY -> new StepCommand.VerifyWallet(walletId);
            // A reversal secures the funds to take back under its own hold.
            case WALLET_HOLD ->
                new StepCommand.PlaceHold(
                        reversal ? id : reservationId, reversal ? Money.ofMinor(currency, net()) : amount());
            case WALLET_BIND -> new StepCommand.BindHold(reservationId);
            case LEDGER_POST -> new StepCommand.PostJournal(Postings.of(this));
            case LEDGER_REVERSE -> new StepCommand.ReverseJournal(originalJournalId);
            // Partial capture is disabled, so nothing is ever released here (ADR-002).
            case WALLET_CAPTURE ->
                new StepCommand.Capture(
                        reversal ? id : reservationId,
                        journalId,
                        reversal ? Money.ofMinor(currency, net()) : capture(),
                        Money.zero(currency),
                        reversal ? Money.zero(currency) : credit());
            case WALLET_CREDIT ->
                new StepCommand.Credit(
                        journalId, reversal ? Money.ofMinor(currency, Math.negateExact(net())) : amount());
            case WALLET_RELEASE -> new StepCommand.Release(reservationId);
            case DONE -> throw new IllegalStateException("There is nothing to execute");
        };
    }

    public SagaDecision decide(StepResult result) {
        return switch (result) {
            case StepResult.Applied applied ->
                new SagaDecision.Advance(SagaPlan.next(type, step, net()), applied.journalId(), applied.reference());
            case StepResult.Refused refused ->
                SagaPlan.mayReject(type, step, net())
                        ? new SagaDecision.Reject(refused.reason())
                        : new SagaDecision.Block(refused.reason());
            case StepResult.Blocked blocked -> new SagaDecision.Block(blocked.reason());
            case StepResult.Unknown unknown -> new SagaDecision.Retry(unknown.reason());
        };
    }

    /**
     * How the reservation of this operation ends with the operation.
     *
     * @param originalType the type of the reversed operation, read only for a refused reversal
     */
    public ReservationTransition settlement(OperationStatus outcome, Supplier<OperationType> originalType) {
        boolean succeeded = outcome == OperationStatus.SUCCEEDED;
        return switch (type) {
            case RESERVE ->
                transition(
                        ReservationState.RESERVE_PENDING,
                        succeeded ? ReservationState.RESERVED : ReservationState.RESERVE_REJECTED);
            // A decision that is refused its hold has done nothing, so the stake is undecided again.
            case FINALIZE_WIN -> decided(ReservationState.FINALIZE_PENDING, succeeded, ReservationState.SETTLED_WIN);
            case FINALIZE_LOSS -> decided(ReservationState.FINALIZE_PENDING, succeeded, ReservationState.SETTLED_LOSS);
            case FINALIZE_PAYOUT ->
                decided(ReservationState.FINALIZE_PENDING, succeeded, ReservationState.SETTLED_PAYOUT);
            case CANCEL -> decided(ReservationState.RELEASE_PENDING, succeeded, ReservationState.VOIDED);
            // A refused reversal leaves the original settlement in force.
            case REVERSE ->
                transition(
                        ReservationState.REVERSAL_PENDING,
                        succeeded ? ReservationState.REVERSED : settledState(originalType.get()));
            case DEPOSIT -> throw new IllegalStateException(type + " has no reservation");
        };
    }

    private static ReservationTransition decided(
            ReservationState pending, boolean succeeded, ReservationState outcome) {
        return transition(pending, succeeded ? outcome : ReservationState.RESERVED);
    }

    private static ReservationTransition transition(ReservationState from, ReservationState to) {
        return new ReservationTransition(from, to);
    }

    private static ReservationState settledState(OperationType original) {
        return original == OperationType.FINALIZE_WIN ? ReservationState.SETTLED_WIN : ReservationState.SETTLED_LOSS;
    }
}
