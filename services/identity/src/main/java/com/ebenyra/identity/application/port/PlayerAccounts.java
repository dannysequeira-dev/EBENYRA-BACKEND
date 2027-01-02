package com.ebenyra.identity.application.port;

import java.util.UUID;

/**
 * S03 names the account of a subject in a book. Its commercial state is judged by the owner of an operation. Asked
 * outside any transaction.
 */
public interface PlayerAccounts {

    enum Status {
        FOUND,
        NONE,
        /** S03 is unconfigured or did not answer: nothing bound to an account is given. */
        UNAVAILABLE
    }

    /** @param accountId only where the status is FOUND */
    record Lookup(Status status, UUID accountId) {}

    Lookup account(UUID tenantId, UUID bookId, UUID subjectId);
}
