package com.ebenyra.tradingoperations.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * What a source says about one market now.
 *
 * @param selections stated odds, or for a model-priced source only the keys
 * @param observedAt the oldest time at which this could have been known, which locks and traders are compared with
 * @param expiresAt until when the source stands behind it, null when it does not say
 * @param reference identifies the input, so that the same one is not acted on twice
 */
public record Observation(
        UUID marketId,
        List<MarketChange.Odds> selections,
        String source,
        Instant quotedAt,
        Instant observedAt,
        Instant expiresAt,
        String reference,
        UUID modelId,
        Integer modelVersion,
        String mainLine) {
    public Observation {
        selections = List.copyOf(selections);
    }
}
