package com.ebenyra.eventlifecycle.domain.service.dto.command;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record CreateEvent(
        String fixtureKey,
        Reference sport,
        Reference competition,
        Reference season,
        List<Participant> participants,
        Instant scheduledStart) {

    public CreateEvent {
        // A missing list stays missing, so that the use case can refuse it.
        participants = participants == null
                ? null
                : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(participants));
    }

    public record Reference(UUID id, Integer revision) {}

    public record Participant(UUID id, Integer revision, String role, List<Reference> roster) {
        public Participant {
            roster = roster == null ? null : java.util.Collections.unmodifiableList(new java.util.ArrayList<>(roster));
        }
    }
}
