package com.ebenyra.identity.domain;

import java.time.Instant;
import java.util.List;

/**
 * What the grants of a person give in one scope: the union of the grants in force that cover it, minus the
 * restrictions, minus the write half of an incompatible pair. The result does not depend on the order of the grants.
 *
 * @param epoch the present security epoch: a grant of an earlier one waits to be attested again
 */
public record Holdings(List<Grant> grants, List<Restriction> restrictions, Instant now, long epoch) {

    public enum Holding {
        HELD,
        /** Only a grant that waits for attestation after a declared restore gives it. */
        UNATTESTED,
        /** Only a grant that waits for confirmation after a factor reset gives it. */
        UNCONFIRMED,
        NOT_HELD
    }

    public Holdings {
        grants = List.copyOf(grants);
        restrictions = List.copyOf(restrictions);
    }

    public Holding of(Permission permission, Target target) {
        String name = permission.name();
        if (restrictions.stream().anyMatch(restriction -> restriction.takes(name, target))
                || incompatible(permission, target)) {
            return Holding.NOT_HELD;
        }
        Holding best = Holding.NOT_HELD;
        for (Grant grant : grants) {
            if (!grant.inForce(now) || !grant.covers(target) || !grant.usable().contains(name)) {
                continue;
            }
            if (!grant.confirmed()) {
                best = best == Holding.NOT_HELD ? Holding.UNCONFIRMED : best;
            } else if (grant.attestedEpoch() < epoch) {
                best = Holding.UNATTESTED;
            } else {
                return Holding.HELD;
            }
        }
        return best;
    }

    /** Whether the person has anything at all in the tenant, so that its scopes may be named to them. */
    public boolean knows(Target target) {
        return grants.stream()
                .anyMatch(grant -> grant.inForce(now)
                        && (target.tenantId() == null
                                ? grant.tenantId() == null
                                : target.tenantId().equals(grant.tenantId())));
    }

    /**
     * An operator change can bring the two halves of a pair together: the write half is then denied. The pairs of
     * approval of policies and grants are kept apart by "not the same request" and are not judged here.
     */
    private boolean incompatible(Permission permission, Target target) {
        if (permission.writes()
                && target.tenantId() != null
                && grants.stream()
                        .anyMatch(grant -> grant.independent()
                                && grant.inForce(now)
                                && target.tenantId().equals(grant.tenantId()))) {
            return true;
        }
        return "models:write".equals(permission.name())
                && grants.stream()
                        .anyMatch(grant -> grant.inForce(now)
                                && grant.covers(target)
                                && grant.usable().contains("models:approve"));
    }
}
