package com.ebenyra.experiencequery.domain;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The main line of a family for a profile, as the publication owner states it. It is the only thing that makes a line
 * primary.
 *
 * @param marketIds every market known to belong to the family
 * @param revision counts the changes of this record
 */
public record MainLine(
        UUID eventId,
        UUID profileId,
        String familyId,
        UUID marketId,
        long pointerRevision,
        List<UUID> marketIds,
        long revision) {

    public MainLine {
        marketIds = List.copyOf(marketIds);
        if (!marketIds.contains(marketId)) {
            throw new IllegalArgumentException("The main line is one of its family");
        }
    }

    /**
     * The main market of the family of each market named, for the lines of one profile. A market for which two records
     * differ is left out: its role is not guessed.
     */
    public static Map<UUID, UUID> byMarket(List<MainLine> lines) {
        Map<UUID, UUID> mains = new HashMap<>();
        Set<UUID> disputed = new HashSet<>();
        for (MainLine line : lines) {
            for (UUID market : line.marketIds()) {
                UUID other = mains.put(market, line.marketId());
                if (other != null && !other.equals(line.marketId())) {
                    disputed.add(market);
                }
            }
        }
        disputed.forEach(mains::remove);
        return Map.copyOf(mains);
    }
}
