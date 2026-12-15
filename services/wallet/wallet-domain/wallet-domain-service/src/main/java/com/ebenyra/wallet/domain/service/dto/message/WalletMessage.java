package com.ebenyra.wallet.domain.service.dto.message;

import java.util.Map;
import java.util.UUID;

/** A wallet fact as it leaves the service, whatever carries it. */
public record WalletMessage(String type, UUID aggregateId, long aggregateVersion, Map<String, Object> payload) {

    public WalletMessage {
        payload = Map.copyOf(payload);
    }
}
