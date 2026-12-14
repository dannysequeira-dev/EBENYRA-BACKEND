package com.ebenyra.wallet.domain.core.valueobjects;

/** The names are persisted and appear in the audit API. */
public enum MovementKind {
    HOLD,
    RELEASE,
    CAPTURE,
    CREDIT;

    /** A permanent change of value, which only a confirmed Ledger journal can justify. */
    public boolean isPermanent() {
        return this == CAPTURE || this == CREDIT;
    }
}
