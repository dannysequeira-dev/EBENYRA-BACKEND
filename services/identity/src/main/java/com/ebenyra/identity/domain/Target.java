package com.ebenyra.identity.domain;

import java.util.UUID;

/** The resolved scope of a request. The operator is the one of the book now, and null when it has none. */
public record Target(ScopeKind kind, UUID tenantId, UUID bookId, UUID operatorId) {

    public static Target platform() {
        return new Target(ScopeKind.PLATFORM, null, null, null);
    }
}
