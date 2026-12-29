package com.ebenyra.pricingengine.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/** One version of the pricing policy of a scope. Fractions are written as numerator/denominator. */
public record PolicyView(
        Long version,
        String margin,
        String minOverround,
        String maxOverround,
        String minFactor,
        String maxFactor,
        String maxMove,
        String maxReferenceOverround,
        Long maxAgeSeconds,
        String ladderVersion,
        String rounding,
        String maxLine,
        List<String> strategies,
        List<Mapping> markets,
        String maxCalibrationShift) {

    public PolicyView {
        strategies = strategies == null ? List.of() : List.copyOf(strategies);
        markets = markets == null ? List.of() : List.copyOf(markets);
    }

    /**
     * The registered meaning of one market template revision: its pricing rule and the statistic that it counts.
     * Only a registered template is priced.
     */
    public record Mapping(UUID templateId, int templateRevision, String rule, String statisticCode) {}
}
