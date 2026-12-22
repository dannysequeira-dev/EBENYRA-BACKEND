package com.ebenyra.transactions.domain.service.policies;

/** The permissions of the money use cases: the names that a caller must hold, for inbound code and for use cases. */
public final class MoneyPermissions {

    public static final String DEPOSIT = "money:deposit";
    public static final String REVERSE = "money:reverse";
    public static final String READ = "money:read";
    public static final String RECONCILE = "money:reconcile";
    public static final String RECOVERY_READ = "money:recovery:read";
    public static final String RECOVERY_REQUEST = "money:recovery:request";
    public static final String RECOVERY_APPROVE = "money:recovery:approve";
    public static final String RESTORE_REASSERT = "money:restore:reassert";
    public static final String RESTORE_QUARANTINE = "money:restore:quarantine";
    /** The governed lift of a quarantine (ADR-021). No shipped credential holds it; a drill states who does. */
    public static final String RESTORE_LIFT = "money:restore:lift";
    /** Reassertion of every tenant and book at once, which a caller of one scope may not do. */
    public static final String RESTORE_REASSERT_ALL = "money:restore:reassert:all";

    private MoneyPermissions() {}

    /** The permission to reserve for a product, named as the product is (the name of the core product or of its request enum). */
    public static String reserve(String productName) {
        return "money:reserve:" + productName;
    }
}
