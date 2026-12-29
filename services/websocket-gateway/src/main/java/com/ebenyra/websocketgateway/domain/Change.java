package com.ebenyra.websocketgateway.domain;

/**
 * What changed for one event.
 *
 * @param event the event now as S35 states it, or null when it is not in the view: read again or drop it
 */
public record Change(
        long sequence,
        String eventId,
        String event,
        String status,
        String sportId,
        String competitionId,
        String seasonId,
        String markets) {

    public Change gone() {
        return new Change(sequence, eventId, null, null, null, null, null, null);
    }

    /** With the markets and prices of the event as they are now, for one who watches that event. */
    public Change with(String now) {
        return new Change(sequence, eventId, event, status, sportId, competitionId, seasonId, now);
    }
}
