package com.ebenyra.wallet.domain.core.valueobjects;

import java.util.List;
import java.util.UUID;

/**
 * What one money operation did in this Wallet, for the recovery evidence of Reconciliation.
 *
 * @param intentHash the stored fingerprint of the operation's intent; absent for an effect that is
 *     older than the claims
 * @param effects the kinds of effect, sorted: {@code HOLD}, {@code DECISION}, {@code RELEASE},
 *     {@code CAPTURE} and {@code CREDIT}
 */
public record OperationEffects(UUID operationId, String intentHash, List<String> effects) {

    public OperationEffects {
        effects = List.copyOf(effects);
    }
}
