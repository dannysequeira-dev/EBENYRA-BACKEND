package com.ebenyra.wallet.domain.core.entities;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.money.CurrencyUnit;
import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.domain.core.events.WalletEvent;
import com.ebenyra.wallet.domain.core.policies.Amounts;
import com.ebenyra.wallet.domain.core.valueobjects.Balance;
import com.ebenyra.wallet.domain.core.valueobjects.CaptureTerms;
import com.ebenyra.wallet.domain.core.valueobjects.Denial;
import com.ebenyra.wallet.domain.core.valueobjects.HoldEnd;
import com.ebenyra.wallet.domain.core.valueobjects.HoldState;
import com.ebenyra.wallet.domain.core.valueobjects.MovementKind;
import com.ebenyra.wallet.domain.core.valueobjects.Reason;
import com.ebenyra.wallet.domain.core.valueobjects.ReleaseApproval;
import com.ebenyra.wallet.domain.core.valueobjects.ReleaseRequest;
import com.ebenyra.wallet.domain.core.valueobjects.WalletStatus;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * The aggregate of S24: one wallet account with its holds, release requests and movements. The
 * repository locks the account row before any decision, which serializes every decision of one
 * wallet. There is deliberately no decision that debits without a hold, or that sets a balance.
 *
 * <p>A wallet is immutable. A decision returns a change that only this class can create, and the
 * repository makes exactly that change.
 */
public final class Wallet {

    private final UUID id;
    private final UUID playerRef;
    private final Balance balance;
    private final WalletStatus status;
    private final String frozenReason;
    private final long freezeSequence;
    private final long version;

    private Wallet(
            UUID id,
            UUID playerRef,
            Balance balance,
            WalletStatus status,
            String frozenReason,
            long freezeSequence,
            long version) {
        if ((status == WalletStatus.FROZEN) != (frozenReason != null)) {
            throw new IllegalStateException("Exactly a frozen wallet has a freeze reason");
        }
        this.id = Objects.requireNonNull(id, "id");
        this.playerRef = Objects.requireNonNull(playerRef, "playerRef");
        this.balance = Objects.requireNonNull(balance, "balance");
        this.status = status;
        this.frozenReason = frozenReason;
        this.freezeSequence = freezeSequence;
        this.version = version;
    }

    /**
     * Rebuilds a stored wallet. For repositories only: every new state comes from a decision.
     *
     * @param frozenReason the first reason of the current freeze; absent when active
     * @param freezeSequence increases with every freeze and never decreases
     */
    public static Wallet stored(
            UUID id,
            UUID playerRef,
            Balance balance,
            WalletStatus status,
            String frozenReason,
            long freezeSequence,
            long version) {
        return new Wallet(id, playerRef, balance, status, frozenReason, freezeSequence, version);
    }

    public UUID id() {
        return id;
    }

    public UUID playerRef() {
        return playerRef;
    }

    public Balance balance() {
        return balance;
    }

    public WalletStatus status() {
        return status;
    }

    public String frozenReason() {
        return frozenReason;
    }

    public long freezeSequence() {
        return freezeSequence;
    }

    public long version() {
        return version;
    }

    public CurrencyUnit currency() {
        return balance.available().currency();
    }

    public void requireCurrency(CurrencyUnit expected) {
        if (!currency().equals(expected)) {
            throw Problem.conflict("CURRENCY_MISMATCH", "The wallet holds another currency");
        }
    }

    public HoldDecision hold(UUID holdId, Money amount, UUID operationId) {
        requireOwnPositive(amount);
        if (status == WalletStatus.FROZEN) {
            return new HoldDecision.Denied(Denial.WALLET_BLOCKED);
        }
        if (!balance.covers(amount)) {
            return new HoldDecision.Denied(Denial.INSUFFICIENT_FUNDS);
        }
        return new HoldDecision.Placed(new BalanceChange(
                changed(balance.holding(amount)),
                operationId,
                List.of(Movement.temporary(MovementKind.HOLD, amount, holdId, operationId)),
                new Hold(holdId, id, amount, HoldState.ACTIVE, null),
                null,
                new WalletEvent.FundsReserved(operationId)));
    }

    /** Allowed while frozen: an existing obligation must stay settleable. */
    public BalanceChange capture(Hold hold, CaptureTerms terms, UUID operationId, UUID journalId) {
        requireOwn(hold);
        requireCurrency(terms.capture().currency());
        HoldEnd end = hold.capture(terms.capture(), terms.release(), operationId);
        List<Movement> movements = new ArrayList<>();
        movements.add(Movement.permanent(MovementKind.CAPTURE, terms.capture(), hold.id(), operationId, journalId));
        if (terms.release().isPositive()) {
            movements.add(Movement.temporary(MovementKind.RELEASE, terms.release(), hold.id(), operationId));
        }
        if (terms.credit().isPositive()) {
            movements.add(Movement.permanent(MovementKind.CREDIT, terms.credit(), hold.id(), operationId, journalId));
        }
        return new BalanceChange(
                changed(balance.settling(hold.amount(), terms.release(), terms.credit())),
                operationId,
                movements,
                null,
                end,
                new WalletEvent.ReservationCaptured(operationId));
    }

    /**
     * Reserves the decision of a hold for one operation, before that operation changes anything
     * elsewhere. Allowed while frozen: an existing obligation must stay settleable.
     */
    public Optional<Denial> bind(Hold hold, UUID operationId) {
        requireOwn(hold);
        boolean available = hold.state() == HoldState.ACTIVE && hold.isDecidableBy(operationId);
        return available ? Optional.empty() : Optional.of(Denial.HOLD_DECIDED);
    }

    public BalanceChange release(Hold hold, UUID operationId) {
        requireOwn(hold);
        HoldEnd end = hold.release(operationId);
        Money none = Money.zero(currency());
        return new BalanceChange(
                changed(balance.settling(hold.amount(), hold.amount(), none)),
                operationId,
                List.of(Movement.temporary(MovementKind.RELEASE, hold.amount(), hold.id(), operationId)),
                null,
                end,
                new WalletEvent.FundsReleased(operationId));
    }

    /** Adds funds that the Ledger has already journaled. */
    public BalanceChange credit(Money amount, UUID operationId, UUID journalId) {
        requireOwnPositive(amount);
        return new BalanceChange(
                changed(balance.crediting(amount)),
                operationId,
                List.of(Movement.permanent(MovementKind.CREDIT, amount, null, operationId, journalId)),
                null,
                null,
                new WalletEvent.BalanceCredited(operationId));
    }

    /** Freezing a frozen wallet keeps the first reason and still advances the sequence. */
    public StatusChange freeze(Reason reason) {
        boolean alreadyFrozen = status == WalletStatus.FROZEN;
        Wallet after = new Wallet(
                id,
                playerRef,
                balance,
                WalletStatus.FROZEN,
                alreadyFrozen ? frozenReason : reason.text(),
                freezeSequence + 1,
                version + 1);
        return new StatusChange(
                after, null, alreadyFrozen ? new WalletEvent.FreezeReaffirmed(reason) : new WalletEvent.Frozen(reason));
    }

    /** L2: opening a release request is a decision of the wallet, bound to the current freeze. */
    public ReleaseRequest requestRelease(UUID requestId, String requestedBy) {
        requireFrozen();
        return new ReleaseRequest(requestId, freezeSequence, requestedBy);
    }

    public void requireFrozen() {
        if (status != WalletStatus.FROZEN) {
            throw Problem.conflict("WALLET_NOT_FROZEN", "The wallet is not frozen");
        }
    }

    /**
     * Lifts the freeze. The request must belong to the current freeze, and its requester cannot
     * approve it. A release changes no balance and proves nothing about the drift.
     */
    public StatusChange approveRelease(ReleaseRequest request, String approver) {
        requireFrozen();
        if (request.freezeSequence() != freezeSequence) {
            throw Problem.conflict("RELEASE_REQUEST_NOT_PENDING", "No pending request matches the current freeze");
        }
        if (request.requestedBy().equals(approver)) {
            throw new Problem(ErrorKind.FORBIDDEN, "SAME_PRINCIPAL", "The requester cannot approve the request", false);
        }
        Wallet after = new Wallet(id, playerRef, balance, WalletStatus.ACTIVE, null, freezeSequence, version + 1);
        return new StatusChange(
                after, new ReleaseApproval(request.id(), approver), new WalletEvent.Unfrozen(request.id()));
    }

    private void requireOwn(Hold hold) {
        if (!hold.walletId().equals(id)) {
            throw new IllegalStateException("The hold belongs to another wallet");
        }
    }

    private void requireOwnPositive(Money amount) {
        Amounts.requirePositive(amount);
        requireCurrency(amount.currency());
    }

    private Wallet changed(Balance next) {
        return new Wallet(id, playerRef, next, status, frozenReason, freezeSequence, version + 1);
    }
}
