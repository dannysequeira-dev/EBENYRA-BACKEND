package com.ebenyra.pricingengine.dataaccess.price.entities;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The stored document of one price version. Its names are the storage format and change only by migration. */
public record PriceBatchRow(
        UUID marketId,
        UUID profileId,
        long version,
        UUID generationId,
        String rule,
        String strategy,
        String line,
        List<SelectionRow> selections,
        String overround,
        long policyVersion,
        String ladderVersion,
        int marketRevision,
        UUID eventId,
        int eventRevision,
        UUID modelId,
        Integer modelVersion,
        String artifactHash,
        String source,
        Instant quotedAt,
        Instant calculatedAt,
        Instant validUntil,
        Instant referencedAt,
        CalibratedRow calibration,
        Integer pricedEventRevision) {

    public PriceBatchRow {
        selections = List.copyOf(selections);
    }

    public record SelectionRow(
            String key, String role, String net, String american, String decimal, String fairShare, String stated) {}

    public record CalibratedRow(
            UUID mainMarketId,
            long mainVersion,
            String mainLine,
            long exponent,
            String modelShare,
            String targetShare,
            String overround) {}
}
