package com.ebenyra.reconciliation.domain;

/** Only {@code PASSED} states that every wallet checked agreed with the Ledger. */
public enum RunStatus {
    RUNNING,
    PASSED,
    DISCREPANCIES,
    INCONCLUSIVE,
    FAILED
}
