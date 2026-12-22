package com.ebenyra.ledger.domain.core.valueobjects;

/** The closed synthetic chart of accounts (ADR-017). The names are persisted and hashed. */
public enum Account {
    SYNTHETIC_FUNDING_CLEARING,
    PLAYER_CASH_LIABILITY,
    GAMING_STAKES,
    GAMING_PAYOUTS;

    /** Every account except the funding clearing account names whose line it is. */
    public boolean qualified() {
        return this != SYNTHETIC_FUNDING_CLEARING;
    }
}
