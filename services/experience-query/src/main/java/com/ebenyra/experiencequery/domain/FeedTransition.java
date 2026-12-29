package com.ebenyra.experiencequery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A state that the trading owner recorded for an instruction, with the markets it names. */
public record FeedTransition(
        long sequence,
        String state,
        String code,
        Instant recordedAt,
        UUID instructionId,
        UUID profileId,
        UUID eventId,
        String actor,
        String reason,
        UUID generationId,
        List<Market> markets) {

    /**
     * @param movedFrom the main line that a move left, on the market it moved to
     * @param line and {@code odds} what was calculated, absent before that and on rows kept before they were recorded
     */
    public record Market(
            UUID marketId,
            String strategy,
            String source,
            UUID movedFrom,
            UUID eventId,
            String line,
            List<OfferRow.Selection> odds,
            boolean priced) {
        public Market {
            odds = List.copyOf(odds);
        }
    }

    public FeedTransition {
        markets = List.copyOf(markets);
    }
}
