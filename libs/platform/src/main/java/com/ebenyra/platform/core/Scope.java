package com.ebenyra.platform.core;

import java.util.UUID;

/** Tenant and book isolation scope. Every owned record carries it and every query filters by it. */
public record Scope(UUID tenantId, UUID bookId) {

    public Scope {
        if (tenantId == null || bookId == null) {
            throw Problem.invalid("SCOPE_REQUIRED", "tenantId and bookId are required");
        }
    }
}
