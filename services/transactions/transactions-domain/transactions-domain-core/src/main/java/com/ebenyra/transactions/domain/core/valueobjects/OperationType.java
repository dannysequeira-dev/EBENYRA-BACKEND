package com.ebenyra.transactions.domain.core.valueobjects;

public enum OperationType {
    DEPOSIT,
    RESERVE,
    FINALIZE_WIN,
    FINALIZE_LOSS,
    FINALIZE_PAYOUT,
    CANCEL,
    REVERSE;

    /** New money intents, which must pass the protection guard. Settling an obligation does not. */
    public boolean guarded() {
        return this == DEPOSIT || this == RESERVE;
    }

    /** The finalizations that journal the settlement of a reservation. */
    public boolean settles() {
        return this == FINALIZE_WIN || this == FINALIZE_LOSS || this == FINALIZE_PAYOUT;
    }
}
