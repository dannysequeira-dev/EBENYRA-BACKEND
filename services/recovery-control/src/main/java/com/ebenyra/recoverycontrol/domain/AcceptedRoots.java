package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.recoverytrust.SignedStatements;
import java.util.Collections;
import java.util.Set;
import java.util.stream.Stream;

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

    /** @param rootKey Base64 of a root public key */
    public boolean acceptsTechnical(String rootKey) {
        return technical.contains(SignedStatements.keyDigest(rootKey));
    }

    public boolean acceptsFinancial(String rootKey) {
        return financial.contains(SignedStatements.keyDigest(rootKey));
    }

    Stream<String> digests() {
        return Stream.concat(technical.stream(), financial.stream());
    }

    boolean accepts(TrustRoots roots) {
        return technical.contains(roots.technical()) && financial.contains(roots.financial());
    }
}
