package com.ebenyra.infrastructure.platform;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.Set;
import java.util.UUID;

/**
 * An authenticated workload, what it may do and where. Derived only from the verified credential; a
 * tenant or book named by a request is a claim that must be checked against it.
 */
public record Caller(String name, Set<String> permissions, Set<Scope> scopes, boolean allScopes) implements Actor {

    /** Request attribute that carries the caller after authentication. */
    public static final String ATTRIBUTE = "ebenyra.caller";

    public Caller {
        permissions = Set.copyOf(permissions);
        scopes = Set.copyOf(scopes);
    }

    @Override
    public boolean has(String permission) {
        return permissions.contains(permission);
    }

    /** The only way an API turns requested identifiers into a scope. */
    public Scope scope(UUID tenantId, UUID bookId) {
        Scope requested = new Scope(tenantId, bookId);
        if (!allScopes && !scopes.contains(requested)) {
            throw Problem.forbidden();
        }
        return requested;
    }
}
