package com.ebenyra.tradingoperations.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What a trader asks for one market: the pinned definition, the price version that was seen and how the price is to
 * be calculated. The pricing owner judges every value; nothing here is computed.
 */
public record MarketChange(
        UUID marketId,
        Integer marketRevision,
        Strategy strategy,
        List<Odds> selections,
        Long expectedVersion,
        UUID modelId,
        Integer modelVersion,
        String source,
        Instant quotedAt,
        String quotedLine,
        Boolean redistribute,
        UUID mainMarketId) {

    public enum Strategy {
        MODEL,
        REFERENCE,
        MANUAL,
        MANUAL_ONE_SIDE,
        /** An alternate line, added by this service to the instruction of its main line; a caller never asks for it. */
        DERIVED,
        /** The price in force again, keeping its expiry and origin; only recalculation asks for it. */
        CARRIED
    }

    public record Odds(String key, String american) {}

    public MarketChange {
        selections = selections == null ? List.of() : List.copyOf(selections);
    }
}
