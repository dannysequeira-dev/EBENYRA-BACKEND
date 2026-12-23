package com.ebenyra.eventlifecycle.domain.service.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The next page starts after revision {@code next}, which is null when there is no further one. */
public record EventHistory(UUID eventId, List<Entry> entries, Integer next) {
    public EventHistory {
        entries = List.copyOf(entries);
    }

    public record Entry(
            int revision,
            List<String> facts,
            String previousStatus,
            String status,
            Instant previousScheduledStart,
            Instant scheduledStart,
            String actor,
            String reason,
            Instant recordedAt) {
        public Entry {
            facts = List.copyOf(facts);
        }
    }
}
