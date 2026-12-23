package com.ebenyra.marketcatalog.domain.service.dto.message;

import java.util.List;
import java.util.UUID;

/** The current revision of a fixture as its owner states it. */
public record FixtureSnapshot(
        UUID id, int revision, String status, UUID sportId, int sportRevision, List<UUID> sides, List<UUID> players) {

    public FixtureSnapshot {
        sides = List.copyOf(sides);
        players = List.copyOf(players);
    }
}
