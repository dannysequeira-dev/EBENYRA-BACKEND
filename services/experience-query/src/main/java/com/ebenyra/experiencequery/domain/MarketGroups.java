package com.ebenyra.experiencequery.domain;

import java.util.Map;

/**
 * The configured, versioned grouping of markets for display. A line derived from a main line is DERIVATIVES whatever
 * its template is. A market that no entry names is in no group: it is never guessed.
 */
public record MarketGroups(int version, Map<MarketType, Group> groups) {

    public enum Group {
        MAIN,
        DERIVATIVES,
        GAME_PROPS,
        PLAYER_PROPS
    }

    public MarketGroups {
        groups = Map.copyOf(groups);
        if (groups.containsValue(Group.DERIVATIVES)) {
            throw new IllegalArgumentException("A derivative is told by its main line and is never configured");
        }
    }

    /** Null for a market in no group. */
    public Group of(OfferRow offer) {
        if (offer.mainMarketId() != null) {
            return Group.DERIVATIVES;
        }
        return offer.type() == null ? null : groups.get(offer.type());
    }
}
