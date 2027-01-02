package com.ebenyra.identity.domain;

import java.util.Set;
import java.util.UUID;

/** Wins over every grant. It names one book or the tenant, never an operator, so it stays with the book. */
public record Restriction(Kind kind, UUID tenantId, UUID bookId) {

    public enum Kind {
        /** Everything in the tenant. */
        TENANT,
        /** The trading, board, price, model and feed permissions of one book. */
        BOOK,
        /** Events and markets of the tenant, and nothing else. */
        DESK
    }

    private static final Set<String> OF_A_BOOK =
            Set.of("trading:", "board:", "publications:", "prices:", "models:", "feed:");
    private static final Set<String> OF_THE_DESK = Set.of("events:write", "markets:write");

    public boolean takes(String permission, Target target) {
        if (!tenantId.equals(target.tenantId())) {
            return false;
        }
        return switch (kind) {
            case TENANT -> true;
            case DESK -> OF_THE_DESK.contains(permission);
            case BOOK -> bookId.equals(target.bookId()) && OF_A_BOOK.stream().anyMatch(permission::startsWith);
        };
    }
}
