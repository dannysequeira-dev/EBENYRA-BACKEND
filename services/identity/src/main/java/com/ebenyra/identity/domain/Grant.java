package com.ebenyra.identity.domain;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * One grant that is neither revoked nor of a withdrawn role version, with what it lets the person use. The access
 * scopes: the platform, a tenant, all books of a tenant, the books of one operator, or one book.
 *
 * @param independent a grant of an Auditor role: its holder writes nothing in the tenant
 */
public record Grant(
        Scope scope,
        UUID tenantId,
        UUID bookId,
        UUID operatorId,
        Set<String> usable,
        Set<String> delegable,
        boolean independent,
        Instant expiresAt,
        boolean confirmed,
        long attestedEpoch) {

    public enum Scope {
        PLATFORM,
        TENANT,
        ALL_BOOKS,
        OPERATOR_BOOKS,
        BOOK
    }

    public Grant {
        usable = Set.copyOf(usable);
        delegable = Set.copyOf(delegable);
    }

    /** A grant ends at its time without a job. */
    public boolean inForce(Instant now) {
        return expiresAt == null || now.isBefore(expiresAt);
    }

    /** A dynamic scope follows the directory: a new book, or a book that changes operator, needs no new row. */
    public boolean covers(Target target) {
        if (target.kind() == ScopeKind.PLATFORM) {
            return scope == Scope.PLATFORM;
        }
        if (tenantId == null || !tenantId.equals(target.tenantId())) {
            return false;
        }
        boolean ofBook = target.kind() == ScopeKind.BOOK;
        return switch (scope) {
            case TENANT -> true;
            case ALL_BOOKS -> ofBook;
            case OPERATOR_BOOKS -> ofBook && operatorId.equals(target.operatorId());
            case BOOK -> ofBook && bookId.equals(target.bookId());
            case PLATFORM -> false;
        };
    }
}
