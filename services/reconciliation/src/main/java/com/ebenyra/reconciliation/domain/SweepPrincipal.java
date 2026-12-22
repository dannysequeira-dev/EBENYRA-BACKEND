package com.ebenyra.reconciliation.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Set;

/**
 * Who a scheduled sweep acts as. A schedule is a caller like any other: it holds a name and permissions, and the use
 * case asks for the one it needs. The only permission that exists for it is the routine run. No recovery permission,
 * no permission to issue a run ticket, to state evidence, to lift a quarantine or to reopen anything can be given to a
 * schedule, because the principal refuses to hold one.
 */
public record SweepPrincipal(String name, Set<String> permissions) {

    /** The one permission of a schedule. */
    public static final String ROUTINE_RUN = "reconciliation:run:routine";

    public SweepPrincipal {
        if (name == null || name.isBlank() || name.length() > 100) {
            throw new IllegalStateException("A schedule has a name of at most 100 characters");
        }
        permissions = Set.copyOf(permissions == null ? Set.of() : permissions);
        if (!Set.of(ROUTINE_RUN).containsAll(permissions)) {
            throw new IllegalStateException("A schedule may hold no permission but " + ROUTINE_RUN);
        }
    }

    /** Refuses unless the principal holds the permission. Nothing about the refusal says what else exists. */
    public void require(String permission) {
        if (!permissions.contains(permission)) {
            throw Problem.forbidden();
        }
    }
}
