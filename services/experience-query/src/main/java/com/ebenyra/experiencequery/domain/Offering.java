package com.ebenyra.experiencequery.domain;

import java.util.List;
import java.util.Map;

/** Under what the events that may be shown now are offered, and the names of it. */
public record Offering(List<Group> groups, Map<EventCard.Ref, String> names) {

    public Offering {
        groups = List.copyOf(groups);
        names = Map.copyOf(names);
    }

    /**
     * The visible events of one sport, competition and season as their cards pin them.
     *
     * @param competition null for events without one
     * @param season null for events without one
     * @param live how many of them are in progress
     */
    public record Group(EventCard.Ref sport, EventCard.Ref competition, EventCard.Ref season, int live) {}
}
