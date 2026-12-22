package com.ebenyra.transactions.domain.service.dto.response;

import java.util.UUID;

/** Authoritative status of an intent. Only {@code SUCCEEDED} means the money moved. */
public record OperationView(
        UUID operationId,
        OperationTypeView type,
        OperationStatusView status,
        String reason,
        boolean recoveryBlocked,
        UUID walletId,
        UUID reservationId,
        ReservationStateView reservationState,
        String amount,
        String currency,
        UUID journalId) {

    /** The outcome is not yet known. It is not a component, so it is not part of the serialized form. */
    public boolean outcomePending() {
        return status == OperationStatusView.PENDING;
    }
}
