package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.Set;
import java.util.UUID;

/** A service that reads for itself, with its own permissions and scopes. No person is behind it. */
public record Workload(String name, Set<String> permissions, Set<Scope> scopes) {

    public Workload {
        permissions = Set.copyOf(permissions);
        scopes = Set.copyOf(scopes);
    }

    public void require(String permission) {
        if (!permissions.contains(permission)) {
            throw Problem.forbidden();
        }
    }

    public void requireBook(UUID tenantId, UUID bookId) {
        if (!scopes.contains(new Scope(tenantId, bookId))) {
            throw Problem.notFound();
        }
    }
}
