package com.ebenyra.eventlifecycle.domain.service.dto.query;

import java.time.Instant;
import java.util.UUID;

/** A view (ALL, LIVE, UPCOMING) or a status, never both. The start range is half-open: from is in, to is out. */
public record ListEvents(
        String view,
        String status,
        UUID sportId,
        UUID competitionId,
        UUID seasonId,
        Instant startFrom,
        Instant startTo,
        String cursor,
        int limit) {}
