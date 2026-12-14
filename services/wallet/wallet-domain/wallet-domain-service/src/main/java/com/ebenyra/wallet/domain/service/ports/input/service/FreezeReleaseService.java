package com.ebenyra.wallet.domain.service.ports.input.service;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.UUID;

/**
 * Releases a frozen wallet: requested by one credential, approved by another. If the drift remains,
 * the next reconciliation run freezes the wallet again. No credential holds these permissions in the
 * shipped configuration, because the evidence policy and staff identity (S02, S32) are not decided.
 */
public interface FreezeReleaseService {

    UUID request(Actor actor, Scope scope, UUID walletId, String statedReason);

    void approve(Actor actor, Scope scope, UUID walletId, UUID requestId);
}
