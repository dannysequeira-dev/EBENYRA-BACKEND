package com.ebenyra.pricingengine.domain.service.dto.response;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One immutable price version of a market in a profile, with what it was calculated from. It is a calculation and not
 * a publication: nothing here says that the market is offered.
 */
public record PriceBatch(
        UUID marketId,
        UUID profileId,
        long version,
        UUID generationId,
        String rule,
        String strategy,
        String line,
        List<Selection> selections,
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
        Calibrated calibration,
        Integer pricedEventRevision) {

    public PriceBatch {
        selections = List.copyOf(selections);
    }

    /**
     * What a derived price was made from, so that it can be calculated again. The shares are exact fractions; the fair
     * share shown beside a derived selection is rounded.
     *
     * @param exponent the calibration found, in steps of 2^-32
     */
    public record Calibrated(
            UUID mainMarketId,
            long mainVersion,
            String mainLine,
            long exponent,
            String modelShare,
            String targetShare,
            String overround) {}

    /** The exact net return is canonical; the American and decimal texts show it. */
    public record Selection(
            String key, String role, String net, String american, String decimal, String fairShare, String stated) {}
}
