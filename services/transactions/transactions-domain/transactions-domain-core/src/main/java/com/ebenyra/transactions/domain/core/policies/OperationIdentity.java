package com.ebenyra.transactions.domain.core.policies;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.transactions.domain.core.valueobjects.OperationType;
import java.util.UUID;

/**
 * The identities of a money intent (ADR-019). They are derived from what makes a request the same
 * request, so a retry reaches the owners under the same identities even when this database no longer
 * remembers it. The payload is deliberately not an input: a retry with another payload must collide
 * with the first one at the owners, never become a second operation.
 */
public final class OperationIdentity {

    private OperationIdentity() {}

    public static UUID operation(Scope scope, String caller, OperationType type, String idempotencyKey) {
        return DerivedId.of("money-operation/1", scope.tenantId(), scope.bookId(), caller, type.name(), idempotencyKey);
    }

    /** The reservation is also the identity of its Wallet hold. */
    public static UUID reservation(UUID reserveOperationId) {
        return DerivedId.of("reservation/1", reserveOperationId);
    }
}
