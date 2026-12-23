package com.ebenyra.eventlifecycle.domain.core.valueobjects;

import java.time.Instant;
import java.util.List;

/**
 * One accepted mutation of a fixture: what happened, what was before and which facts state it. The previous status
 * is absent for a creation.
 */
public record Change(
        List<String> facts,
        EventStatus previousStatus,
        Instant previousScheduledStart,
        String actor,
        String reason,
        Instant at) {
    public Change {
        facts = List.copyOf(facts);
    }
}
