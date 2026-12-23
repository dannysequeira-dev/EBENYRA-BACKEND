package com.ebenyra.marketcatalog.domain.core.valueobjects;

import java.util.Set;
import java.util.UUID;

/** What of a fixture revision a market depends on. */
public record FixtureFacts(
        UUID eventId,
        int revision,
        String status,
        UUID sportId,
        int sportRevision,
        Set<UUID> sides,
        Set<UUID> players) {
    public FixtureFacts {
        sides = Set.copyOf(sides);
        players = Set.copyOf(players);
    }

    /** A draft, postponed or terminal fixture takes no new market definition. */
    public boolean definable() {
        return "SCHEDULED".equals(status) || "IN_PROGRESS".equals(status) || "SUSPENDED".equals(status);
    }
}
