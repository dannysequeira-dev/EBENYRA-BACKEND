package com.ebenyra.eventlifecycle.domain.core.valueobjects;

import java.util.List;

/** A side of a fixture, its role and the roster members that were named for it. */
public record Participation(CatalogRef participant, String role, List<CatalogRef> roster) {
    public Participation {
        roster = List.copyOf(roster);
    }
}
