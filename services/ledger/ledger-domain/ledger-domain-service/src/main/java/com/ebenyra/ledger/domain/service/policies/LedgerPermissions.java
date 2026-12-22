package com.ebenyra.ledger.domain.service.policies;

/** The credential permissions of this service: the names that a caller must hold, for inbound code and for use cases. */
public final class LedgerPermissions {

    public static final String POST = "ledger:post";
    public static final String READ = "ledger:read";
    /** Reading the receipt of a posting key, read only (ADR-024). */
    public static final String RECEIPT_READ = "ledger:receipt:read";

    private LedgerPermissions() {}
}
