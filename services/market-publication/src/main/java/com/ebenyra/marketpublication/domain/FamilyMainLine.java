package com.ebenyra.marketpublication.domain;

import java.util.List;
import java.util.UUID;

/**
 * The main line of a family as last published for a profile, as trading stated it with that publication. It stays while
 * the offers of the family go down and come back.
 *
 * @param pointerRevision of trading's main-line pointer
 * @param marketIds every market that a publication has named as one of the family
 * @param revision counts the changes of this record
 */
public record FamilyMainLine(
        UUID profileId,
        UUID eventId,
        String familyId,
        UUID marketId,
        long pointerRevision,
        List<UUID> marketIds,
        long revision) {
    public FamilyMainLine {
        marketIds = List.copyOf(marketIds);
    }
}
