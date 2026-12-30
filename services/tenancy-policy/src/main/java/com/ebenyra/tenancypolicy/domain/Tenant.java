package com.ebenyra.tenancypolicy.domain;

import java.util.UUID;

/** A tenant. */
public record Tenant(UUID id, String name, TenantState state, long version, long confirmedEpoch) {

    public Tenant with(TenantState next, long epoch) {
        return new Tenant(id, name, next, version + 1, epoch);
    }
}
