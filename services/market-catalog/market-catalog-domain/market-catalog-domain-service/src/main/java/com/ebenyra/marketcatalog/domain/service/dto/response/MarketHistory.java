package com.ebenyra.marketcatalog.domain.service.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The next page starts after revision {@code next}, which is null when there is no further one. */
public record MarketHistory(UUID marketId, List<Entry> entries, Integer next) {
    public MarketHistory {
        entries = List.copyOf(entries);
    }

    public record Entry(int revision, String state, String actor, String reason, Instant recordedAt, int selections) {}
}
