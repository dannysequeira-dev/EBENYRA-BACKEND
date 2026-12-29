package com.ebenyra.experiencequery.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** What a book offers for a market of a profile, as last told. */
public record OfferRow(
        UUID eventId,
        UUID profileId,
        UUID marketId,
        long revision,
        String state,
        long boardRevision,
        UUID generationId,
        long priceVersion,
        long marketRevision,
        Instant validUntil,
        List<Selection> selections,
        String line,
        UUID mainMarketId,
        MarketType type,
        String cause) {

    public record Selection(String key, String american, String decimal) {}

    public OfferRow {
        selections = List.copyOf(selections);
    }

    /**
     * The profiles whose unlocked offers name more than one calculation. S14 offers one at a time, so this is a view
     * between two of its facts, and nothing of such a profile is shown as open.
     */
    public static Set<UUID> mixedProfiles(List<OfferRow> offers, long shownBoardRevision, Instant now) {
        return offers.stream()
                .filter(offer -> !offer.locked(shownBoardRevision, now))
                .collect(Collectors.groupingBy(
                        OfferRow::profileId, Collectors.mapping(OfferRow::generationId, Collectors.toSet())))
                .entrySet()
                .stream()
                .filter(profile -> profile.getValue().size() > 1)
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet());
    }

    /** Whether the current publication of the book no longer covers this market. */
    public boolean superseded() {
        return !"OPEN".equals(state) && "SUPERSEDED_GENERATION".equals(cause);
    }

    /**
     * From what the publication states, never from which other lines are offered: a derived price names its main line,
     * and only main lines are stated directly.
     */
    public LineRole lineRole() {
        if (mainMarketId != null) {
            return LineRole.DERIVED;
        }
        return line == null || superseded() ? LineRole.NOT_APPLICABLE : LineRole.PRIMARY;
    }

    /**
     * Whether the price shown can no longer be taken as the current one: it expired, belongs to another board revision
     * or to a view between two calculations, or was taken down for another reason than a trader's hold.
     */
    public boolean stale(long shownBoardRevision, Instant now, boolean mixed) {
        return mixed
                || boardRevision != shownBoardRevision
                || !now.isBefore(validUntil)
                || !"OPEN".equals(state) && !"TRADER_SUSPENDED".equals(cause);
    }

    /** A price is locked unless it is open, was published at the board revision shown and has not expired. */
    public boolean locked(long shownBoardRevision, Instant now) {
        return !"OPEN".equals(state) || boardRevision != shownBoardRevision || !now.isBefore(validUntil);
    }
}
