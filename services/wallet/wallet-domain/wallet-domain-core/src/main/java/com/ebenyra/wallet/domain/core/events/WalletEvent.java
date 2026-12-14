package com.ebenyra.wallet.domain.core.events;

import com.ebenyra.wallet.domain.core.valueobjects.Reason;
import java.util.UUID;

/** What one decision of the wallet did. */
public sealed interface WalletEvent {

    record FundsReserved(UUID operationId) implements WalletEvent {}

    record ReservationCaptured(UUID operationId) implements WalletEvent {}

    record FundsReleased(UUID operationId) implements WalletEvent {}

    record BalanceCredited(UUID operationId) implements WalletEvent {}

    record Frozen(Reason reason) implements WalletEvent {}

    /** A further freeze of a frozen wallet: new evidence that voids a pending release. */
    record FreezeReaffirmed(Reason reason) implements WalletEvent {}

    record Unfrozen(UUID requestId) implements WalletEvent {}
}
