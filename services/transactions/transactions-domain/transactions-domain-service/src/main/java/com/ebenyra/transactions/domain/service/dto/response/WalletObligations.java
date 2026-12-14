package com.ebenyra.transactions.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * What the Wallet of a player must hold according to Transactions: every reservation, and the holds
 * that reversals place under their own operation identifier.
 */
public record WalletObligations(List<Obligation> reservations, List<UUID> reversalOperationIds) {

    public WalletObligations {
        reservations = List.copyOf(reservations);
        reversalOperationIds = List.copyOf(reversalOperationIds);
    }

    public record Obligation(UUID reservationId, String state, String amount) {}
}
