package com.ebenyra.common.application.ports;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.Map;
import java.util.UUID;

/**
 * Records an integration fact in the transaction of the state change it describes. Event and
 * aggregate names belong to the producing service.
 */
public interface OutboxWriter {

    /** The payload must not contain secrets or unnecessary personal data. */
    void append(
            Scope scope,
            String eventType,
            String aggregateType,
            UUID aggregateId,
            long aggregateVersion,
            Map<String, Object> payload);
}
