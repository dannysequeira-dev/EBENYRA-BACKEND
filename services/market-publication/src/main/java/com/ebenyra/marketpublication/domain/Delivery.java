package com.ebenyra.marketpublication.domain;

import java.util.UUID;

/** A received fact of an owner, with its payload as it was sent. The book is null for a fact of a whole tenant. */
public record Delivery(
        UUID eventId,
        String producer,
        String eventType,
        int schemaVersion,
        String aggregateType,
        UUID aggregateId,
        long aggregateVersion,
        UUID tenantId,
        UUID bookId,
        String payload) {}
