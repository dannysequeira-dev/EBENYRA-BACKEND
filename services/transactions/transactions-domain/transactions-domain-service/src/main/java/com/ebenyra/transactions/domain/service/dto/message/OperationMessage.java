package com.ebenyra.transactions.domain.service.dto.message;

import java.util.Map;
import java.util.UUID;

/** A saga fact as it leaves the service, whatever carries it. */
public record OperationMessage(String type, UUID aggregateId, long aggregateVersion, Map<String, Object> payload) {

    public OperationMessage {
        payload = Map.copyOf(payload);
    }
}
