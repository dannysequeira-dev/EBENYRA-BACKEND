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
        Boolean redistribute) {

    public enum Strategy {
        MODEL,
        REFERENCE,
        MANUAL,
        MANUAL_ONE_SIDE
    }

    public record Odds(String key, String american) {}

    public MarketChange {
        selections = selections == null ? List.of() : List.copyOf(selections);
    }
}
