package com.ebenyra.experiencequery.domain;

import java.util.Map;

/** A board row that may be shown together with the card of its revision and the names that the card pins. */
public record ListedEvent(BoardRow board, EventCard card, Map<EventCard.Ref, String> names) {

    public ListedEvent {
        names = Map.copyOf(names);
    }
}
