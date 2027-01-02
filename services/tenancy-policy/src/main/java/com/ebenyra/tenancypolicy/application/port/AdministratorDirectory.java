package com.ebenyra.tenancypolicy.application.port;

import java.util.OptionalInt;
import java.util.UUID;

/** How many usable administrators a tenant has, answered by S02 with the question about a requester. */
public interface AdministratorDirectory {

    /** @param usable empty when nobody can answer, which counts as not enough */
    record Count(OptionalInt usable, long sentAtNanos) {}

    /**
     * Called outside any transaction.
     *
     * @param requester the actor reference of the requester in this tenant
     */
    Count usable(UUID tenantId, String requester);
}
