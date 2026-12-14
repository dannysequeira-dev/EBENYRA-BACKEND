package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.money.Money;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** What Transactions says the Wallet must hold: reservations, and the holds of reversals. */
public record Obligations(List<Reserved> reservations, Set<UUID> reversalOperations) {

    public Obligations {
        reservations = List.copyOf(reservations);
        reversalOperations = Set.copyOf(reversalOperations);
    }

    public record Reserved(UUID reservationId, String state, Money amount) {}
}
