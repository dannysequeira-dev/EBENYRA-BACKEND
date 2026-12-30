package com.ebenyra.tenancypolicy.config;

import com.ebenyra.infrastructure.platform.CallerPolicy;
import com.ebenyra.infrastructure.platform.ServiceAuthProperties;
import java.util.Set;

/** Which credentials may exist. A violation stops the service. */
final class CallerRules {

    static final String ORGANIZER = "sandbox-organizer";

    private static final String APPROVE = "tenancy:change.approve";

    private static final Set<String> REQUESTING = Set.of(
            "tenancy:tenant.write",
            "tenancy:org.write",
            "tenancy:book.configure",
            "tenancy:book.activate",
            "tenancy:domain.write",
            "tenancy:policy.write");

    /** What the temporary sandbox caller may hold: it prepares an organization and decides nothing. */
    private static final Set<String> PREPARATION = Set.of(
            "tenancy:platform",
            "tenancy:tenant.write",
            "tenancy:org.write",
            "tenancy:book.configure",
            "tenancy:book.activate",
            "tenancy:book.rollout",
            "tenancy:book.suspend",
            "tenancy:domain.write",
            "tenancy:policy.write",
            "tenancy:policy.read");

    private static final Set<String> SCOPED = Set.of(
            "tenancy:platform",
            "tenancy:tenant.write",
            "tenancy:org.write",
            "tenancy:book.configure",
            "tenancy:book.activate",
            "tenancy:book.rollout",
            "tenancy:book.suspend",
            "tenancy:domain.write",
            "tenancy:policy.write",
            "tenancy:policy.read",
            "tenancy:directory.read",
            "tenancy:fence.read",
            APPROVE);

    private CallerRules() {}

    static void require(ServiceAuthProperties callers) {
        CallerPolicy.requireExplicitScopes(callers, SCOPED);
        REQUESTING.forEach(request -> CallerPolicy.requireSeparation(callers, request, APPROVE));
        ServiceAuthProperties.Client organizer = callers.callers().get(ORGANIZER);
        if (organizer != null && (organizer.expiresAt() == null || !PREPARATION.containsAll(organizer.permissions()))) {
            throw new IllegalStateException(
                    "Caller " + ORGANIZER + " needs an expiry and may hold preparation permissions only");
        }
    }
}
