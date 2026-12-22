package com.ebenyra.wallet.domain.core.entities;

import com.ebenyra.common.domain.money.Money;
import com.ebenyra.wallet.domain.core.valueobjects.MovementKind;
import java.util.UUID;

/** One append-only entry of the balance control journal. */
public record Movement(UUID id, MovementKind kind, Money amount, UUID holdId, UUID operationId, UUID journalId) {

    public Movement {
        if (kind.isPermanent() != (journalId != null)) {
            throw new IllegalStateException("Exactly the permanent movements cite a journal");
        }
        if (!amount.isPositive()) {
            throw new IllegalStateException("A movement moves a positive amount");
        }
    }

    static Movement permanent(MovementKind kind, Money amount, UUID holdId, UUID operationId, UUID journalId) {
        return new Movement(UUID.randomUUID(), kind, amount, holdId, operationId, journalId);
    }

    static Movement temporary(MovementKind kind, Money amount, UUID holdId, UUID operationId) {
        return new Movement(UUID.randomUUID(), kind, amount, holdId, operationId, null);
    }
}
