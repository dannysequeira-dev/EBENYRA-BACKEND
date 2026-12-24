package com.ebenyra.eventlifecycle.domain.service.dto.command;

import java.time.Instant;
import java.util.UUID;

public record Reschedule(UUID eventId, Integer expectedRevision, Instant scheduledStart) {}
