package com.ebenyra.experiencequery.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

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
     * This offer as the current calculation of its profile leaves it. The publication owner names only open offers as
     * superseded, so one that was already down when a newer calculation left it out is recognised here: it is not open
     * and names another calculation than the unlocked offers do.
     *
     * @param current the one calculation that the unlocked offers name, null when none or several do
     */
    public OfferRow covered(UUID current) {
        if ("OPEN".equals(state) || current == null || current.equals(generationId)) {
            return this;
        }
        return new OfferRow(
                eventId,
                profileId,
                marketId,
                revision,
                state,
                boardRevision,
                generationId,
                priceVersion,
                marketRevision,
                validUntil,
                selections,
                line,
                mainMarketId,
                type,
                "SUPERSEDED_GENERATION");
    }

    /** Whether the current publication of the book no longer covers this market. */
    public boolean superseded() {
        return !"OPEN".equals(state) && "SUPERSEDED_GENERATION".equals(cause);
    }

    /**
     * From what the publication states, never from which other lines are offered. Only the assignment of the family makes
     * a line primary; a price that names a main line is derived; anything else has no role.
     *
     * @param assigned the main market of the family of this market, null when none is stated
     */
    public LineRole lineRole(UUID assigned) {
        if (superseded()) {
            return LineRole.NOT_APPLICABLE;
        }
        if (assigned != null) {
            return assigned.equals(marketId) ? LineRole.PRIMARY : LineRole.DERIVED;
        }
        return mainMarketId != null ? LineRole.DERIVED : LineRole.NOT_APPLICABLE;
    }

    /** The main market that this one is shown beside: none for the main line itself. */
    public UUID shownMain(UUID assigned) {
        return switch (lineRole(assigned)) {
            case PRIMARY -> null;
            case DERIVED -> assigned != null ? assigned : mainMarketId;
            case NOT_APPLICABLE -> mainMarketId;
        };
    }

    /**
     * Whether the price shown can no longer be taken as the current one: it is not open, expired, belongs to another
     * board revision or to a view between two calculations.
     */
    public boolean stale(long shownBoardRevision, Instant now, boolean mixed) {
        return mixed || locked(shownBoardRevision, now);
    }

    /** A price is locked unless it is open, was published at the board revision shown and has not expired. */
    public boolean locked(long shownBoardRevision, Instant now) {
        return !"OPEN".equals(state) || boardRevision != shownBoardRevision || !now.isBefore(validUntil);
    }
}
