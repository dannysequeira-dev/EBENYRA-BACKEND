package com.ebenyra.tenancypolicy.domain;

import com.ebenyra.common.domain.exceptions.Problem;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * The person who asks, as a delegated context states them (ADR-030). A context has one scope of one kind, and every
 * command asks for its exact kind. A missing permission is refused; another scope is answered as an unknown one.
 *
 * @param name the opaque subject identifier in platform scope, else the actor reference of the tenant (F012-08)
 * @param origin the workload that carried the request and the decision of S02 behind it, stored with histories
 */
public record Principal(String name, Set<String> permissions, Kind kind, UUID tenantId, UUID bookId, Origin origin) {

    public enum Kind {
        PLATFORM,
        TENANT,
        BOOK
    }

    public record Origin(String workload, UUID decisionId, long grantVersion) {}

    public static final String APPROVE = "tenancy:change.approve";

    public Principal {
        permissions = Set.copyOf(permissions);
    }

    public void require(String permission) {
        if (!permissions.contains(permission)) {
            throw Problem.forbidden();
        }
    }

    public void requirePlatform() {
        if (kind != Kind.PLATFORM) {
            throw Problem.notFound();
        }
    }

    public void requireTenant(UUID tenant) {
        if (kind != Kind.TENANT || !Objects.equals(tenantId, tenant)) {
            throw Problem.notFound();
        }
    }

    public void requireBook(UUID tenant, UUID book) {
        if (kind != Kind.BOOK || !Objects.equals(tenantId, tenant) || !Objects.equals(bookId, book)) {
            throw Problem.notFound();
        }
    }
}
