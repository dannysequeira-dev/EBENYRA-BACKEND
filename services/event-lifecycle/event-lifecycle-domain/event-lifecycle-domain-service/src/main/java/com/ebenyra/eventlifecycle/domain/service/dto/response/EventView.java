package com.ebenyra.eventlifecycle.domain.service.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record EventView(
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

    public EventView {
        participants = List.copyOf(participants);
    }

    public record Reference(UUID id, int revision) {}

    public record Participant(Reference participant, String role, List<Reference> roster) {
        public Participant {
            roster = List.copyOf(roster);
        }
    }
}
