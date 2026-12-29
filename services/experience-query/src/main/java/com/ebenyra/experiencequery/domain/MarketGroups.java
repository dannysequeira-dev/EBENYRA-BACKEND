package com.ebenyra.experiencequery.domain;

import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The configured, versioned classification of markets, by sport and market template. It is independent of the role of a
 * line: a derived line keeps the classification of its template, and {@link LineRole} says that it is derived. A market
 * that no entry names is OTHER; it is never guessed.
 */
public record MarketGroups(int version, Map<MarketType, Group> groups) {

    public enum Group {
        MAIN,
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

    /** The templates of which some revision and period is classified MAIN. */
    public Set<java.util.UUID> mainTemplates() {
        return groups.entrySet().stream()
                .filter(entry -> entry.getValue() == Group.MAIN)
                .map(entry -> entry.getKey().templateId())
                .collect(Collectors.toSet());
    }
}
