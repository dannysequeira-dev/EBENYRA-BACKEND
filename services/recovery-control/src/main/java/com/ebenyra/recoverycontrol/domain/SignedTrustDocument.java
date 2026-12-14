package com.ebenyra.recoverycontrol.domain;

import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.recoverytrust.SignedStatements;
import java.util.Base64;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A submitted trust document with a signature of each root, all as Base64. The root keys travel with
 * it and count only if configuration accepts their fingerprints.
 */
public record SignedTrustDocument(
        String document,
        String technicalRootKey,
        String technicalSignature,
        String financialRootKey,
        String financialSignature) {

    /** A technical bound, applied before anything is decoded. */
    private static final int MAX_TEXT = 100_000;

    public SignedTrustDocument {
        if (!Stream.of(document, technicalRootKey, technicalSignature, financialRootKey, financialSignature)
                .allMatch(part -> part != null && !part.isEmpty() && part.length() <= MAX_TEXT)) {
            throw TrustRules.refused("A signed trust document has a document, two root keys and two signatures");
        }
    }

    public byte[] bytes() {
        try {
            return Base64.getDecoder().decode(document);
        } catch (IllegalArgumentException e) {
            throw TrustRules.refused("The document is not Base64");
        }
    }

    /**
     * Both configured roots must have signed these exact bytes. The content is read only after that,
     * so nothing unsigned is interpreted.
     */
    public VerifiedTrustDocument verify(AcceptedRoots accepted) {
        TrustRoots signers = new TrustRoots(
                SignedStatements.keyDigest(technicalRootKey), SignedStatements.keyDigest(financialRootKey));
        byte[] bytes = bytes();
        if (!accepted.accepts(signers)
                || !SignedStatements.verifies(bytes, technicalSignature, technicalRootKey)
                || !SignedStatements.verifies(bytes, financialSignature, financialRootKey)) {
            throw new Problem(
                    ErrorKind.FORBIDDEN,
                    "RECOVERY_AUTHORIZATION_INVALID",
                    "Both configured roots must sign the trust document",
                    false);
        }
        TrustDocument parsed = TrustDocument.parse(bytes);
        TrustRules.requireNoRootKey(
                parsed.keys(),
                Stream.of(
                                accepted.digests(),
                                signers.digests(),
                                parsed.nextRoots().stream().flatMap(TrustRoots::digests))
                        .flatMap(digests -> digests)
                        .collect(Collectors.toSet()));
        return new VerifiedTrustDocument(this, parsed, signers);
    }
}
