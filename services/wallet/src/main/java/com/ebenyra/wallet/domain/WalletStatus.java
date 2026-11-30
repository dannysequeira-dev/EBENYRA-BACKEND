package com.ebenyra.wallet.domain;

/** The names are persisted. */
public enum WalletStatus {
    ACTIVE,
    /** Refuses new holds. Existing obligations still settle and confirmed funds still arrive. */
    FROZEN
}
