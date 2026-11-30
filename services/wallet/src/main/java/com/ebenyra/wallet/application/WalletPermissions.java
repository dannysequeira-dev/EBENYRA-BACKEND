package com.ebenyra.wallet.application;

/** The credential permissions of this service. */
public final class WalletPermissions {

    public static final String OPEN = "wallet:open";
    public static final String READ = "wallet:read";
    public static final String WRITE = "wallet:write";
    public static final String AUDIT = "wallet:audit";
    public static final String FREEZE = "wallet:freeze";
    public static final String RELEASE_REQUEST = "wallet:unfreeze:request";
    public static final String RELEASE_APPROVE = "wallet:unfreeze:approve";

    private WalletPermissions() {}
}
