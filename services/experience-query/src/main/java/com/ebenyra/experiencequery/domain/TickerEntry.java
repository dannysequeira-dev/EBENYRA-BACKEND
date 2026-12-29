package com.ebenyra.experiencequery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One line of the staff odds ticker. Entries are appended and never changed.
 *
 * @param refersTo for an attribution, the sequence of the published entry it explains
 * @param timeSource OWNER when the owner stated the time, VIEW when it is when this view learned of it
 */
public record TickerEntry(
        long sequence,
        Kind kind,
        UUID eventId,
        UUID profileId,
        UUID marketId,
        String oldLine,
        String newLine,
        List<OfferRow.Selection> oldOdds,
        List<OfferRow.Selection> newOdds,
        String offerState,
        String instructionState,
        String code,
        String source,
        String strategy,
        String actor,
        String reason,
        String cause,
        UUID instructionId,
        UUID generationId,
        Long priceVersion,
        Long refersTo,
        Instant at,
        String timeSource) {

    public enum Kind {
        INSTRUCTION,
        CALCULATED,
        PUBLISHED,
        ATTRIBUTION,
        GAP
    }

    public TickerEntry {
        oldOdds = oldOdds == null ? List.of() : List.copyOf(oldOdds);
        newOdds = newOdds == null ? List.of() : List.copyOf(newOdds);
    }

    /** The entry at its place in the stream. */
    public TickerEntry at(long place) {
        return new TickerEntry(
                place,
                kind,
                eventId,
                profileId,
                marketId,
                oldLine,
                newLine,
                oldOdds,
                newOdds,
                offerState,
                instructionState,
                code,
                source,
                strategy,
                actor,
                reason,
                cause,
                instructionId,
                generationId,
                priceVersion,
                refersTo,
                at,
                timeSource);
    }
}
