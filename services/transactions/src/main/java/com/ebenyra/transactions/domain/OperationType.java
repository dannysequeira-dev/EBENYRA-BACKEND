package com.ebenyra.transactions.domain;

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
}
