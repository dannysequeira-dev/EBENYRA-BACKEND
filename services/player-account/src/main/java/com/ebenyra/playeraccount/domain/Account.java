package com.ebenyra.playeraccount.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * The account of one identity in one book: the membership itself. Tenant, book, realm, subject and number never change.
 *
 * @param openedEpoch the security epoch in which it was opened: an older one is on hold until its book is released
 * @param closedBy null while the account is not closed
 */
public record Account(
        UUID id,
        UUID tenantId,
        UUID bookId,
        UUID realmId,
        UUID subjectId,
        long number,
        State state,
        long version,
        long openedEpoch,
        Instant openedAt,
        ClosedBy closedBy,
        String closedReason,
        Instant closedAt) {

    public enum State {
        OPEN,
        RESTRICTED,
        SUSPENDED,
        CLOSED
    }

    public enum ClosedBy {
        BY_PLAYER,
        BY_STAFF,
        PROTECTIVE
    }

    public boolean closed() {
        return closedBy != null;
    }

    public Account in(State next) {
        return new Account(
                id,
                tenantId,
                bookId,
                realmId,
                subjectId,
                number,
                next,
                version,
                openedEpoch,
                openedAt,
                closedBy,
                closedReason,
                closedAt);
    }

    public Account closedAs(ClosedBy by, String reason, Instant at) {
        return new Account(
                id,
                tenantId,
                bookId,
                realmId,
                subjectId,
                number,
                State.CLOSED,
                version,
                openedEpoch,
                openedAt,
                by,
                reason,
                at);
    }

    public Account reopened(State next) {
        return new Account(
                id,
                tenantId,
                bookId,
                realmId,
                subjectId,
                number,
                next,
                version,
                openedEpoch,
                openedAt,
                null,
                null,
                null);
    }
}
