package com.ebenyra.identity.domain;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Who reaches a scope (contracts/identity.md, "Delegated administration"). A giver holds every permission of the role as
 * delegable, in a scope that contains the target scope, for at least the validity of the new grant. A restriction of the
 * giver wins over the grants of the giver.
 */
public record Delegation(List<Grant> grants, List<Restriction> restrictions, Instant now, long epoch) {

    /**
     * The scope that is acted on.
     *
     * @param operatorId the operator of an OPERATOR_BOOKS scope, or the operator of the book of a BOOK scope
     */
    public record Reach(Grant.Scope scope, UUID tenantId, UUID bookId, UUID operatorId) {

        public static Reach platform() {
            return new Reach(Grant.Scope.PLATFORM, null, null, null);
        }

        public static Reach tenant(UUID tenantId) {
            return tenantId == null ? platform() : new Reach(Grant.Scope.TENANT, tenantId, null, null);
        }

        public static Reach of(Grant grant) {
            return new Reach(grant.scope(), grant.tenantId(), grant.bookId(), grant.operatorId());
        }

        public Target target() {
            ScopeKind kind = scope == Grant.Scope.PLATFORM
                    ? ScopeKind.PLATFORM
                    : scope == Grant.Scope.BOOK ? ScopeKind.BOOK : ScopeKind.TENANT;
            return new Target(kind, tenantId, bookId, operatorId);
        }
    }

    public Delegation {
        grants = List.copyOf(grants);
        restrictions = List.copyOf(restrictions);
    }

    public static boolean contains(Grant grant, Reach reach) {
        if (reach.scope() == Grant.Scope.PLATFORM) {
            return grant.scope() == Grant.Scope.PLATFORM;
        }
        if (grant.tenantId() == null || !grant.tenantId().equals(reach.tenantId())) {
            return false;
        }
        boolean sameOperator = grant.scope() == Grant.Scope.OPERATOR_BOOKS
                && grant.operatorId().equals(reach.operatorId());
        return switch (reach.scope()) {
            case TENANT -> grant.scope() == Grant.Scope.TENANT;
            case ALL_BOOKS -> grant.scope() == Grant.Scope.TENANT || grant.scope() == Grant.Scope.ALL_BOOKS;
            case OPERATOR_BOOKS -> grant.scope() == Grant.Scope.TENANT || sameOperator;
            case BOOK ->
                grant.scope() == Grant.Scope.TENANT
                        || grant.scope() == Grant.Scope.ALL_BOOKS
                        || sameOperator
                        || (grant.scope() == Grant.Scope.BOOK && grant.bookId().equals(reach.bookId()));
            case PLATFORM -> false;
        };
    }

    private boolean counts(Grant grant, Reach reach) {
        return grant.inForce(now) && grant.confirmed() && grant.attestedEpoch() >= epoch && contains(grant, reach);
    }

    private boolean restricted(String permission, Reach reach) {
        return restrictions.stream().anyMatch(restriction -> restriction.takes(permission, reach.target()));
    }

    /** Whether the person may use this permission over the whole of the scope. */
    public boolean uses(String permission, Reach reach) {
        return !restricted(permission, reach)
                && grants.stream()
                        .anyMatch(
                                grant -> counts(grant, reach) && grant.usable().contains(permission));
    }

    /** Whether every one of these permissions may be given in this scope until that time (null: without an end). */
    public boolean gives(Set<String> permissions, Reach reach, Instant until) {
        return permissions.stream()
                .allMatch(permission -> !restricted(permission, reach)
                        && grants.stream()
                                .anyMatch(grant -> counts(grant, reach)
                                        && grant.delegable().contains(permission)
                                        && (grant.expiresAt() == null
                                                || (until != null && !until.isAfter(grant.expiresAt())))));
    }

    /**
     * A usable administrator holds, over the whole tenant (or the platform for null), grants that have no end and let the
     * person both write grants and approve changes (C3 clarification 9).
     */
    public boolean administers(UUID tenantId) {
        Reach reach = Reach.tenant(tenantId);
        return List.of("identity:grant.write", "identity:change.approve").stream()
                .allMatch(permission -> !restricted(permission, reach)
                        && grants.stream()
                                .anyMatch(grant -> counts(grant, reach)
                                        && grant.expiresAt() == null
                                        && grant.usable().contains(permission)));
    }
}
