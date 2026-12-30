package com.ebenyra.tenancypolicy.domain;

import java.util.UUID;

/** An operator of one tenant. */
public record Operator(UUID tenantId, UUID id, String name, PartyState state, long version) {

    public Operator with(PartyState next) {
        return new Operator(tenantId, id, name, next, version + 1);
    }
}
