package com.ebenyra.wallet.application;

import com.ebenyra.wallet.domain.OperationEffects;
import java.util.List;
import java.util.UUID;

/**
 * The state that a recovery run reads from one wallet in one snapshot: the freeze it holds and every
 * operation that has an effect on it, with the fingerprint that each was claimed under.
 */
public record WalletRecoveryEvidence(
        UUID walletId, long version, String status, long freezeSequence, List<OperationEffects> operations) {

    public WalletRecoveryEvidence {
        operations = List.copyOf(operations);
    }
}
