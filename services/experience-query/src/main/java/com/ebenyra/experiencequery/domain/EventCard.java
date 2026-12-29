package com.ebenyra.experiencequery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What S07 states about an event at one revision. It decides nothing about visibility: that is the board's.
 *
 * @param scheduledStart null while no start is stated
 */
public record EventCard(
        UUID eventId,
        int revision,
        Ref sport,
        Ref competition,
        Ref season,
        Instant scheduledStart,
        List<Participant> participants) {

    public EventCard {
        participants = List.copyOf(participants);
    }

    /** A catalog entry at the revision that the event pins. */
    public record Ref(UUID id, int revision) {}

    public record Participant(Ref participant, String role) {}

    public enum Kind {
        SPORT("sports"),
        COMPETITION("competitions"),
        SEASON("seasons"),
        PARTICIPANT("participants");

        private final String collection;

        Kind(String collection) {
            this.collection = collection;
        }

        public String collection() {
            return collection;
        }
    }

    /** A name of the catalog that this card needs. */
    public record Named(Kind kind, Ref ref) {}

    public List<Named> names() {
        var needed = new java.util.ArrayList<Named>();
        needed.add(new Named(Kind.SPORT, sport));
        if (competition != null) {
            needed.add(new Named(Kind.COMPETITION, competition));
        }
        if (season != null) {
            needed.add(new Named(Kind.SEASON, season));
        }
        participants.forEach(one -> needed.add(new Named(Kind.PARTICIPANT, one.participant())));
        return needed.stream().distinct().toList();
    }
}
