package com.ebenyra.experiencequery.domain;

import java.util.Map;

/**
 * The configured, versioned grouping of markets for display, by sport and market template. Nothing about it follows
 * the current main line of a family: a line keeps its group when the main line moves. A market that no entry names is
 * OTHER; it is never guessed.
 */
public record MarketGroups(int version, Map<MarketType, Group> groups) {

    public enum Group {
        MAIN,
        DERIVATIVES,
        GAME_PROPS,
        PLAYER_PROPS,
        OTHER
    }

    public MarketGroups {
        groups = Map.copyOf(groups);
    }

    public Group of(OfferRow offer) {
        return offer.type() == null ? Group.OTHER : groups.getOrDefault(offer.type(), Group.OTHER);
    }
}
