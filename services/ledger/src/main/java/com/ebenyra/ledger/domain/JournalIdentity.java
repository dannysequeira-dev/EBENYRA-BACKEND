package com.ebenyra.ledger.domain;

import com.ebenyra.platform.core.DerivedId;
import com.ebenyra.platform.core.Scope;
import java.util.UUID;

/**
 * The Ledger derives the identity of a journal from its operation, which has at most one (ADR-019). A
 * journal that is posted again after a restore keeps the identity that the Wallet already cites.
 */
public final class JournalIdentity {

    private JournalIdentity() {}

    public static UUID of(Scope scope, UUID operationId) {
        return DerivedId.of("journal/1", scope.tenantId(), scope.bookId(), operationId);
    }
}
