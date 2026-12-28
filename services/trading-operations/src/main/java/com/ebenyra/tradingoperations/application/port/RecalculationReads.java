package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.MarketChange;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What recalculation reads from the pricing, publication and model owners. It changes nothing there. */
public interface RecalculationReads {

    /**
     * The current price of a market.
     *
     * @param referencedAt when the quote behind it was stated, null when it rests on none
     * @param derived whether it was derived from a main line
     */
    record Price(
            long version,
            String strategy,
            UUID modelId,
            Integer modelVersion,
            long policyVersion,
            Integer pricedEventRevision,
            Instant referencedAt,
            String source,
            boolean derived,
            List<MarketChange.Odds> selections) {
        public Price {
            selections = List.copyOf(selections);
        }
    }

    record Board(long revision, int eventRevision) {}

    Optional<Price> price(Scope scope, UUID profileId, UUID marketId);

    long policyVersion(Scope scope);

    Board board(Scope scope, UUID eventId);

    /** The model version that covers the revision of the event, empty when none does. */
    Optional<Integer> covering(Scope scope, UUID modelId, int eventRevision);
}
