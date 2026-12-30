package com.ebenyra.tenancypolicy.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A host bound to a brand, or to the portal of a tenant when there is no brand.
 *
 * @param noAnswerSince the first lookup of this host that got no answer while the control domains answered
 * @param outageSince the first lookup after which the control domains did not answer either
 */
public record DomainBinding(
        UUID tenantId,
        UUID id,
        String host,
        UUID brandId,
        DomainState state,
        String challenge,
        long version,
        Instant releasedAt,
        Instant lastCheckedAt,
        Instant noAnswerSince,
        Instant outageSince) {

    public DomainBinding released(Instant at) {
        return new DomainBinding(
                tenantId,
                id,
                host,
                brandId,
                DomainState.RELEASED,
                challenge,
                version + 1,
                at,
                lastCheckedAt,
                null,
                null);
    }

    /** A restored proof is trusted by nobody: the host has to be proven again. */
    public DomainBinding unproven() {
        return new DomainBinding(
                tenantId, id, host, brandId, DomainState.PENDING_PROOF, challenge, version + 1, null, null, null, null);
    }
}
