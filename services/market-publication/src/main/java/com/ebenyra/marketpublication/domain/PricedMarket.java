package com.ebenyra.marketpublication.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One price version as the pricing owner states it, with what a publication has to check. The odds are shown and never
 * computed with.
 *
 * @param statement everything the pricing owner stated, kept as received so that no pin is lost
 */
public record PricedMarket(
        UUID marketId,
        UUID profileId,
        UUID generationId,
        long version,
        int marketRevision,
        UUID eventId,
        Instant validUntil,
        List<Selection> selections,
        String statement,
        Lineage lineage,
        Integer pricedEventRevision,
        Main main,
        String line,
        Typing typing) {

    /** What the market owner defines the market as; absent for a publication stored before it was kept. */
    public record Typing(UUID sportId, UUID templateId, int templateRevision, String periodCode) {}

    public PricedMarket typed(Typing of) {
        return new PricedMarket(
                marketId,
                profileId,
                generationId,
                version,
                marketRevision,
                eventId,
                validUntil,
                selections,
                statement,
                lineage,
                pricedEventRevision,
                main,
                line,
                of);
    }

    /** The price of a main line that a derived price was made from. */
    public record Main(UUID marketId, long version) {}

    /** What the price was calculated with; absent for a publication stored before it was kept. */
    public record Lineage(String modelId, Integer modelVersion, Long policyVersion, Instant referencedAt) {}

    public record Selection(String key, String american, String decimal) {}

    /** The main market of the family that a derived price belongs to; null for any other. */
    public UUID mainMarketId() {
        return main == null ? null : main.marketId();
    }

    public PricedMarket {
        selections = List.copyOf(selections);
        // A type kept by an earlier format names no sport. It is then no type: the offer is still stated and lowered.
        if (typing != null && typing.sportId() == null) {
            typing = null;
        }
    }
}
