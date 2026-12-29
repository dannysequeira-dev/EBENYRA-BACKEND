package com.ebenyra.pricingengine.domain.service.dto.command;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One calculation of one or more markets of a profile, under the policy version that the caller saw. All succeed
 * together under one generation, or none is written, except that a line of a family may be left out by itself. What a market and its selections mean is never stated here.
 */
public record CalculatePrices(
        UUID profileId, String idempotencyKey, String reason, Long policyVersion, List<MarketRequest> markets) {

    public CalculatePrices {
        markets = markets == null ? List.of() : List.copyOf(markets);
    }

    public enum Strategy {
        MODEL,
        REFERENCE,
        MANUAL,
        MANUAL_ONE_SIDE,
        /** A line of a family, priced from a model calibrated to the main line named beside it. */
        DERIVED,
        /** The current price again, unchanged and not renewed. */
        CARRIED
    }

    /** The odds of a selection, only where the strategy states them. */
    public record SelectionInput(String key, String american) {}

    /**
     * @param marketRevision the definition revision that the caller saw
     * @param expectedVersion the current price version that the caller saw, 0 when there is none
     * @param source where a reference or a manual price comes from
     * @param quotedAt when a reference was quoted
     * @param quotedLine the line that a reference was quoted for
     * @param mainMarketId the main line of a derived market, priced in the same calculation
     */
    public record MarketRequest(
            UUID marketId,
            Integer marketRevision,
            Strategy strategy,
            List<SelectionInput> selections,
            Long expectedVersion,
            UUID modelId,
            Integer modelVersion,
            String source,
            Instant quotedAt,
            String quotedLine,
            Boolean redistribute,
            UUID mainMarketId) {

        public MarketRequest {
            selections = selections == null ? List.of() : List.copyOf(selections);
        }
    }
}
