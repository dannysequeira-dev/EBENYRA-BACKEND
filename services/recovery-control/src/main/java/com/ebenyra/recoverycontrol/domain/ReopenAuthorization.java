package com.ebenyra.recoverycontrol.domain;

import java.util.UUID;

/**
 * Proof inside the domain that two valid approvals cover one frozen incident. Only
 * {@link ApprovalPolicy} creates one, so that nothing reopens without that decision.
 */
public final class ReopenAuthorization {

    private final UUID incident;
    private final RecoveryEpoch epoch;
    private final String evidenceDigest;
    private final String digest;

    ReopenAuthorization(UUID incident, RecoveryEpoch epoch, String evidenceDigest, String digest) {
        this.incident = incident;
        this.epoch = epoch;
        this.evidenceDigest = evidenceDigest;
        this.digest = digest;
    }

    boolean covers(RecoveryIncident candidate) {
        return candidate.id().equals(incident)
                && candidate.epoch().equals(epoch)
                && candidate
                        .freeze()
                        .map(freeze -> freeze.digest().equals(evidenceDigest))
                        .orElse(false);
    }

    /** SHA-256 of the sorted pair of approval digests. */
    public String digest() {
        return digest;
    }
}
