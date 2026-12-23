package com.ebenyra.eventlifecycle.domain.service.dto.message;

import java.util.List;
import java.util.UUID;

/**
 * What the catalog holds for one revision of an entry. Members are the listed participants of a season or the roster
 * of a team.
 */
public record CatalogEntry(
        UUID id,
        UUID parentId,
        boolean archived,
        int activeRevision,
        int revision,
        String state,
        String participantType,
        List<UUID> members) {
    public CatalogEntry {
        members = List.copyOf(members);
    }
}
