package com.ebenyra.infrastructure.messaging;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** A fact as it arrived. The book is null for a fact of a whole tenant. */
public record ReceivedFact(
        UUID eventId,
        String producer,
        String eventType,
        int schemaVersion,
        String aggregateType,
        UUID aggregateId,
        long aggregateVersion,
        UUID tenantId,
        UUID bookId,
        JsonNode payload) {}
