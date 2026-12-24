package com.ebenyra.eventlifecycle.domain.service.dto.command;

import java.time.Instant;
import java.util.UUID;

/** The schedule is stated only when a postponed fixture is scheduled again. */
public record ChangeStatus(UUID eventId, Integer expectedRevision, String status, Instant scheduledStart) {}
