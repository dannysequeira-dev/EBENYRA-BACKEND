package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.platform.core.Problem;
import java.util.List;
import java.util.Optional;

/** A trust document that both of its roots signed. Whether it may follow the current one is open. */
public record VerifiedTrustDocument(SignedTrustDocument signed, TrustDocument document, TrustRoots signers) {

    /**
     * Decides whether this document may become the current one, and returns the keys it adds.
     * Versions advance by one from the named predecessor. The roots stay the same unless the
     * predecessor announced the new pair.
     */
    public List<AuthorityKey> succeed(Optional<CurrentTrust> current, List<AuthorityKey> registered) {
        int expectedVersion = current.map(trust -> trust.version() + 1).orElse(1);
        String expectedPrevious = current.map(CurrentTrust::digest).orElse(TrustDocument.NO_PREVIOUS);
        if (document.version() != expectedVersion || !document.previousDigest().equals(expectedPrevious)) {
            throw Problem.conflict("TRUST_VERSION_CONFLICT", "The document does not follow the current trust document");
        }
        boolean rootsContinue = current.map(trust ->
                        trust.signers().equals(signers) || trust.nextRoots().equals(Optional.of(signers)))
                .orElse(true);
        if (!rootsContinue) {
            throw TrustRules.refused("The current trust document did not announce these roots");
        }
        return TrustRules.additions(registered, document.keys());
    }
}
