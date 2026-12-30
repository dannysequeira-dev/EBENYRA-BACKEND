package com.ebenyra.tenancypolicy.application;

import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.Set;
import java.util.UUID;

/**
 * Who asks. A missing permission is refused; a tenant or book outside the scopes is answered as an unknown one.
 *
 * <p>A workload credential can only state pairs of tenant and book, so platform scope is a permission of its own here.
 * C3 replaces this with the delegated context of a person.
 */
public record Principal(String name, Set<String> permissions, Set<Scope> scopes) {

    public static final String PLATFORM = "tenancy:platform";
    public static final String APPROVE = "tenancy:change.approve";

    public Principal {
        permissions = Set.copyOf(permissions);
        scopes = Set.copyOf(scopes);
    }

    public void require(String permission) {
        if (!permissions.contains(permission)) {
            throw Problem.forbidden();
        }
    }

    public void requireTenant(UUID tenantId) {
        if (scopes.stream().noneMatch(scope -> scope.tenantId().equals(tenantId))) {
            throw Problem.notFound();
        }
    }

    public void requireBook(UUID tenantId, UUID bookId) {
        if (!scopes.contains(new Scope(tenantId, bookId))) {
            throw Problem.notFound();
        }
    }
}
