package com.ebenyra.tenancypolicy.application.port;

import java.util.OptionalInt;
import java.util.UUID;

/** How many usable administrators a tenant has. S02 answers this from C3 on. */
public interface AdministratorDirectory {

    /** @param usable empty when nobody can answer, which counts as not enough */
    record Count(OptionalInt usable, long sentAtNanos) {}

    /** Called outside any transaction. */
    Count usable(UUID tenantId);
}
