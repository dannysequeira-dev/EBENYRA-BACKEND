package com.ebenyra.eventlifecycle.dataaccess.event.entities;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The stored form of a fixture at one revision, in the history and in command receipts. Format 1. */
public record FixtureDocument(
        int format,
        UUID id,
        UUID tenantId,
        String fixtureKey,
        Reference sport,
        Reference competition,
        Reference season,
        List<Participant> participants,
        String status,
        Instant scheduledStart,
        int revision,
        Instant statusChangedAt) {

    public FixtureDocument {
        participants = List.copyOf(participants);
    }

    public record Reference(UUID id, int revision) {}

    public record Participant(Reference participant, String role, List<Reference> roster) {
        public Participant {
            roster = List.copyOf(roster);
        }
    }
}
