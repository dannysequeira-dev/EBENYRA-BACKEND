package com.ebenyra.pricingengine.domain.service.dto.message;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** What the owner of an approved model version states about it. */
public record ModelSnapshot(
        UUID eventId,
        int eventRevision,
        String periodCode,
        String statisticCode,
        UUID homeParticipantId,
        UUID awayParticipantId,
        Instant validUntil,
        String artifactHash,
        List<Score> scores) {

    public ModelSnapshot {
        scores = List.copyOf(scores);
    }

    /** One joint count of the two sides and its share of the mass, as the owner states it. */
    public record Score(int home, int away, long weight) {}
}
