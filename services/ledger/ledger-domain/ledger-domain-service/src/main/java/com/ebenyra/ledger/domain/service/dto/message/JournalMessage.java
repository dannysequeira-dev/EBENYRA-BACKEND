package com.ebenyra.ledger.domain.service.dto.message;

import java.util.Map;
import java.util.UUID;

/** A ledger fact as it leaves the service, whatever carries it. */
public record JournalMessage(String type, UUID aggregateId, long aggregateVersion, Map<String, Object> payload) {

    public JournalMessage {
        payload = Map.copyOf(payload);
    }
}
