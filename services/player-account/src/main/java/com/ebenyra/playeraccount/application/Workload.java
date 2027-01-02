package com.ebenyra.playeraccount.application;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.Set;
import java.util.UUID;

/** A workload acting for itself, as its credential states it. */
public record Workload(String name, Set<String> permissions, Set<Scope> scopes) implements Actor {

    public Workload {
        permissions = Set.copyOf(permissions);
        scopes = Set.copyOf(scopes);
    }

    @Override
    public boolean has(String permission) {
        return permissions.contains(permission);
    }

    void requireBook(UUID tenantId, UUID bookId) {
        if (!scopes.contains(new Scope(tenantId, bookId))) {
            throw Problem.forbidden();
        }
    }
}
