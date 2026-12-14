package com.ebenyra.wallet.domain.core.entities;

import com.ebenyra.wallet.domain.core.events.WalletEvent;
import com.ebenyra.wallet.domain.core.valueobjects.HoldEnd;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The complete effect of one command on balances: the wallet afterwards, the movements that explain
 * the difference, and the hold that opened or ended. All of it commits together. Only {@link Wallet}
 * creates one, so nothing else can be persisted as a balance change.
 */
public final class BalanceChange {

    private final Wallet after;
    private final UUID operationId;
    private final List<Movement> movements;
    private final Hold opened;
    private final HoldEnd ended;
    private final WalletEvent event;

    BalanceChange(
            Wallet after, UUID operationId, List<Movement> movements, Hold opened, HoldEnd ended, WalletEvent event) {
        this.after = after;
        this.operationId = operationId;
        this.movements = List.copyOf(movements);
        this.opened = opened;
        this.ended = ended;
        this.event = event;
    }

    public Wallet after() {
        return after;
    }

    /** The money operation that this change serves. */
    public UUID operationId() {
        return operationId;
    }

    public List<Movement> movements() {
        return movements;
    }

    public Optional<Hold> opened() {
        return Optional.ofNullable(opened);
    }

    public Optional<HoldEnd> ended() {
        return Optional.ofNullable(ended);
    }

    public WalletEvent event() {
        return event;
    }

    /** The movement a command reports in its receipt. */
    public UUID primaryMovement() {
        return movements.getFirst().id();
    }
}
