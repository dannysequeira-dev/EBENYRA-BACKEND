package com.ebenyra.reconciliation.domain;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The freeze that a wallet holds and every operation that has an effect on it, as the Wallet states
 * them in one snapshot.
 *
 * @param status {@code ACTIVE} or {@code FROZEN}
 * @param freezeSequence grows with every freeze and never shrinks, unless the database was restored
 */
public record WalletEvidence(long version, String status, long freezeSequence, List<Effects> operations) {

    public WalletEvidence {
        operations = List.copyOf(operations);
    }

    /**
     * @param intentHash absent for an effect older than the fingerprints
     * @param effects {@code HOLD}, {@code DECISION}, {@code RELEASE}, {@code CAPTURE}, {@code CREDIT}
     */
    public record Effects(UUID operationId, String intentHash, Set<String> effects) {

        public Effects {
            effects = Set.copyOf(effects);
        }
    }
}
