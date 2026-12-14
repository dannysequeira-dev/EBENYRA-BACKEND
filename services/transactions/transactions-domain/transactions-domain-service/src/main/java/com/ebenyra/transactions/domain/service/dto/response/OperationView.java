package com.ebenyra.transactions.domain.service.dto.response;

import com.ebenyra.transactions.domain.core.valueobjects.OperationStatus;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import com.ebenyra.transactions.domain.core.valueobjects.ReservationState;
import java.util.UUID;

/** Authoritative status of an intent. Only {@code SUCCEEDED} means the money moved. */
public record OperationView(
        UUID operationId,
        OperationType type,
        OperationStatus status,
        String reason,
        boolean recoveryBlocked,
        UUID walletId,
        UUID reservationId,
        ReservationState reservationState,
        String amount,
        String currency,
        UUID journalId) {

    /** The outcome is not yet known. It is not a component, so it is not part of the serialized form. */
    public boolean outcomePending() {
        return status == OperationStatus.PENDING;
    }
}
