package com.ebenyra.eventlifecycle.domain.service.dto.message;

import java.time.Instant;
import java.util.UUID;

/** One durable fact about one accepted revision of a fixture. Its identity follows from these values. */
public record LifecycleFact(
        String type,
        UUID tenantId,
        UUID eventId,
        int revision,
        UUID sportId,
        UUID competitionId,
        UUID seasonId,
        String previousStatus,
        String status,
        Instant previousScheduledStart,
        Instant scheduledStart,
        Instant statusChangedAt,
        UUID relationshipId,
        String relationshipType,
        UUID sourceEventId,
        UUID targetEventId,
        String actor,
        String causationId,
        Instant occurredAt) {}
