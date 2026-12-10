package com.ebenyra.recoverycontrol.application.port;

import com.ebenyra.recoverycontrol.domain.AnchoredCommitment;
import com.ebenyra.recoverycontrol.domain.HeadCommitment;
import java.util.Optional;

/**
 * An independent, append-only memory of what the control plane committed (ADR-023). The contract: a commitment is
 * appended only as the next of the chain (sequence one higher, previous digest equal to the newest's), so that two
 * writers cannot both succeed and a rewrite of history is refused; the anchor verifies the signature of every
 * commitment against its own configured key; nothing is ever deleted; and it lives in a failure domain that a restore of
 * the control plane, of the financial databases or of their hosts does not reach.
 *
 * <p>Only a sandbox adapter exists. It satisfies the contract and does not satisfy the last requirement: it is no
 * independent failure domain and no write-once store. Production storage is not selected.
 */
public interface HeadAnchor {

    /**
     * The newest commitment, after the anchor verified its whole chain.
     *
     * @return empty when the anchor holds none
     * @throws com.ebenyra.recoverycontrol.domain.AnchorFailure when it cannot be read or does not verify
     */
    Optional<AnchoredCommitment> latest();

    /**
     * Appends the next commitment.
     *
     * @throws com.ebenyra.recoverycontrol.domain.AnchorFailure {@code CONFLICT} when it is not the next one
     */
    void append(HeadCommitment commitment, String signature);
}
