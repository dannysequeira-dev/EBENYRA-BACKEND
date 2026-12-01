package com.ebenyra.recoverycontrol.domain;

import java.time.Instant;
import java.util.Set;

/**
 * What an approval is judged against, all read at the same moment.
 *
 * @param trust the current trust document, verified again against the configured roots
 * @param revoked every key that has been revoked for any reason
 * @param now the clock of the control plane
 */
public record ApprovalContext(
        ControlHead head, RecoveryIncident incident, TrustDocument trust, Set<KeyReference> revoked, Instant now) {

    public ApprovalContext {
        revoked = Set.copyOf(revoked);
    }
}
