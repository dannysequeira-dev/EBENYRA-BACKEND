package com.ebenyra.pricingengine.dataaccess.price.entities;

import java.util.List;
import java.util.UUID;

/** The stored document of one policy version. */
public record PolicyRow(
        long version,
        String margin,
        String minOverround,
        String maxOverround,
        String minFactor,
        String maxFactor,
        String maxMove,
        String maxReferenceOverround,
        long maxAgeSeconds,
        String ladderVersion,
        String rounding,
        String maxLine,
        List<String> strategies,
        List<MappingRow> markets,
        String maxCalibrationShift) {

    public PolicyRow {
        strategies = List.copyOf(strategies);
        markets = List.copyOf(markets);
    }

    public record MappingRow(UUID templateId, int templateRevision, String rule, String statisticCode) {}
}
