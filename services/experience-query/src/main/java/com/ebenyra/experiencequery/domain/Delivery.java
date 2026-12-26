package com.ebenyra.experiencequery.domain;

import java.util.UUID;

/** The identity of a received fact and its text, as the inbox judges it. */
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
