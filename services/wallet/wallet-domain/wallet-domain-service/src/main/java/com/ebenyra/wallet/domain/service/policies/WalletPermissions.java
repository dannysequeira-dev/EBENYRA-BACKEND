package com.ebenyra.wallet.domain.service.policies;

/** The credential permissions of this service: the names that a caller must hold, for inbound code and for use cases. */
public final class WalletPermissions {

    public static final String OPEN = "wallet:open";
    public static final String READ = "wallet:read";
    public static final String WRITE = "wallet:write";
    public static final String AUDIT = "wallet:audit";
    public static final String FREEZE = "wallet:freeze";
    public static final String RELEASE_REQUEST = "wallet:unfreeze:request";
    public static final String RELEASE_APPROVE = "wallet:unfreeze:approve";

    /** Reading the receipt of a command key, read only. Only Transactions holds it (ADR-024). */
    public static final String RECEIPT_READ = "wallet:receipt:read";

    private WalletPermissions() {}
}
