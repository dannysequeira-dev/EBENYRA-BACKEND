package com.ebenyra.tradingoperations.domain;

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
        String artifactHash) {}
