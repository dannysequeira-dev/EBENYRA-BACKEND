package com.ebenyra.tradingoperations.domain;

import java.util.List;
import java.util.UUID;

/** One price version that the pricing owner wrote for an instruction, with what it was calculated from. */
public record Priced(
        UUID marketId,
        long version,
        String overround,
        long policyVersion,
        String ladderVersion,
        UUID modelId,
        Integer modelVersion,
        String rule,
        String artifactHash,
        UUID eventId,
        String line,
        List<Selection> selections) {

    /** A calculated price as it is shown; rows written before these were kept have none. */
    public record Selection(String key, String american, String decimal) {}

    public Priced {
        selections = selections == null ? List.of() : List.copyOf(selections);
    }
}
