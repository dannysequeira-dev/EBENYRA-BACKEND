package com.ebenyra.sportscatalog.domain;

import java.util.UUID;

/**
 * The stable identity of a sport, competition, season or participant.
 *
 * @param parentId null for a sport
 * @param latestRevision the number of the newest revision
 * @param activeRevision the number of the newest ACTIVE revision; 0 while there is none
 * @param version increases with every accepted change of the entry; the version of its facts
 */
public record CatalogEntry(
        UUID id,
        UUID tenantId,
        CatalogKind kind,
        UUID parentId,
        String code,
        int latestRevision,
        int activeRevision,
        long version,
        boolean archived) {

    /** May be referenced by something new. */
    public boolean usable() {
        return !archived && activeRevision > 0;
    }
}
