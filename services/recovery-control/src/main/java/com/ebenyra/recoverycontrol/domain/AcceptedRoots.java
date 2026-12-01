package com.ebenyra.recoverycontrol.domain;

import java.util.Collections;
import java.util.Set;

/**
 * The root fingerprints that deployment configuration accepts. No document can change them. With none
 * configured, no trust document is accepted.
 */
public record AcceptedRoots(Set<String> technical, Set<String> financial) {

    public AcceptedRoots {
        technical = Set.copyOf(technical);
        financial = Set.copyOf(financial);
        technical.forEach(TrustRoots::requireFingerprint);
        financial.forEach(TrustRoots::requireFingerprint);
        if (!Collections.disjoint(technical, financial)) {
            throw TrustRules.refused("No root may be accepted for both authorities");
        }
    }

    boolean accepts(TrustRoots roots) {
        return technical.contains(roots.technical()) && financial.contains(roots.financial());
    }
}
