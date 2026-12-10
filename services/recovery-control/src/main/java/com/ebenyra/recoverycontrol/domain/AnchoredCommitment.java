package com.ebenyra.recoverycontrol.domain;

/**
 * A commitment as the anchor holds it, with the signature that the anchor verified when it took it.
 *
 * @param signature Base64 of the Ed25519 signature of the anchor key over the exact bytes of the commitment
 */
public record AnchoredCommitment(HeadCommitment commitment, String signature) {

    public String digest() {
        return commitment.digest();
    }
}
