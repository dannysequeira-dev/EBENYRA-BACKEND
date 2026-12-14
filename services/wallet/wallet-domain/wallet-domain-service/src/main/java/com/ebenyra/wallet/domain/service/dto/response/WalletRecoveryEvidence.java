package com.ebenyra.wallet.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/**
 * The state that a recovery run reads from one wallet in one snapshot: the freeze it holds and every
 * operation that has an effect on it, with the fingerprint that each was claimed under.
 */
public record WalletRecoveryEvidence(
        UUID walletId, long version, String status, long freezeSequence, List<Operation> operations) {

    public WalletRecoveryEvidence {
        operations = List.copyOf(operations);
    }

    /**
     * What one money operation did in this Wallet.
     *
     * @param intentHash the stored fingerprint of the operation's intent; absent for an effect that is
     *     older than the claims
     * @param effects the kinds of effect, sorted: {@code HOLD}, {@code DECISION}, {@code RELEASE},
     *     {@code CAPTURE} and {@code CREDIT}
     */
    public record Operation(UUID operationId, String intentHash, List<String> effects) {

        public Operation {
            effects = List.copyOf(effects);
        }
    }
}
