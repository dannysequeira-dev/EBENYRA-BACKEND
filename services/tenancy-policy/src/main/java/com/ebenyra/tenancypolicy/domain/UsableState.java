package com.ebenyra.tenancypolicy.domain;

/** The strictest of tenant, operator and book, from the most to the least open. */
public enum UsableState {
    ACTIVE,
    DRAFT,
    SUSPENDED,
    CLOSING,
    CLOSED;

    /**
     * @param operator null when the book has no operator yet
     * @param confirmed false for a tenant or book that nobody confirmed since the security epoch changed
     */
    public static UsableState of(TenantState tenant, PartyState operator, BookState book, boolean confirmed) {
        UsableState byTenant = switch (tenant) {
            case PROVISIONING -> DRAFT;
            case ACTIVE -> ACTIVE;
            case SUSPENDED -> SUSPENDED;
            case CLOSED -> CLOSED;
        };
        UsableState byOperator = operator == null
                ? DRAFT
                : switch (operator) {
                    case ACTIVE -> ACTIVE;
                    case SUSPENDED -> SUSPENDED;
                    case CLOSED -> CLOSED;
                };
        UsableState byBook = switch (book) {
            case DRAFT -> DRAFT;
            case ACTIVE -> ACTIVE;
            case SUSPENDED -> SUSPENDED;
            case CLOSING -> CLOSING;
            case CLOSED -> CLOSED;
        };
        UsableState strictest = strictest(strictest(byTenant, byOperator), byBook);
        return confirmed ? strictest : strictest(strictest, SUSPENDED);
    }

    private static UsableState strictest(UsableState one, UsableState other) {
        return one.compareTo(other) >= 0 ? one : other;
    }
}
