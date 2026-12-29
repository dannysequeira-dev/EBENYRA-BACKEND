package com.ebenyra.experiencequery.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.Calculation;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.experiencequery.domain.Freshness;
import com.ebenyra.experiencequery.domain.LineRole;
import com.ebenyra.experiencequery.domain.ListedEvent;
import com.ebenyra.experiencequery.domain.MarketGroups;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * How an offer and an event card are shown to a player, the same in every read and live frame. Everything comes from the
 * projection; a player is offered the book's MAIN profile and chooses no other, and a book without one shows no price.
 */
public class OfferViews {

    /** Main markets on one card; the rest are read from the markets of the event. */
    static final int MAX_SUMMARIES = 8;

    private final ProjectionStore store;
    private final Map<Scope, UUID> mainProfiles;
    private final MarketGroups groups;

    public OfferViews(ProjectionStore store, Map<Scope, UUID> mainProfiles, MarketGroups groups) {
        this.store = store;
        this.mainProfiles = Map.copyOf(mainProfiles);
        this.groups = groups;
    }

    MarketGroups groups() {
        return groups;
    }

    /** Null for a book that offers no price. */
    UUID mainProfile(Scope scope) {
        return mainProfiles.get(scope);
    }

    QueryService.Market market(OfferRow offer, long shownBoardRevision, boolean mixed, Instant now) {
        boolean locked = mixed || offer.locked(shownBoardRevision, now);
        var type = offer.type();
        return new QueryService.Market(
                offer.marketId(),
                offer.profileId(),
                type == null ? null : type.templateId(),
                type == null ? null : type.templateRevision(),
                type == null ? null : type.periodCode(),
                groups.of(offer),
                offer.lineRole(),
                offer.line(),
                offer.mainMarketId(),
                locked,
                "CLOSED".equals(offer.state()) ? "CLOSED" : locked ? "SUSPENDED" : "OPEN",
                offer.stale(shownBoardRevision, now, mixed) ? Freshness.STALE : Freshness.CURRENT,
                offer.generationId(),
                offer.priceVersion(),
                offer.revision(),
                offer.validUntil(),
                offer.selections());
    }

    /**
     * The cards of events that may be shown, each with its current main markets. Derived lines are left to the markets
     * of the event, as is a line that the publication no longer covers. Two reads for a whole page.
     */
    List<QueryService.Event> cards(Scope scope, List<ListedEvent> listed, Instant now) {
        List<UUID> events = listed.stream().map(one -> one.card().eventId()).toList();
        UUID profile = mainProfile(scope);
        var templates = groups.mainTemplates();
        boolean priced = profile != null && !templates.isEmpty();
        Map<UUID, List<OfferRow>> offers = priced
                ? store.offers(scope, events, profile, templates).stream()
                        .filter(offer -> groups.of(offer) == MarketGroups.Group.MAIN)
                        .filter(offer -> offer.lineRole() != LineRole.DERIVED)
                        .filter(offer -> offer.line() == null || !offer.superseded())
                        .collect(Collectors.groupingBy(OfferRow::eventId))
                : Map.of();
        Map<UUID, List<Calculation>> calculations = priced
                ? store.calculations(scope, events, profile).stream()
                        .collect(Collectors.groupingBy(Calculation::eventId))
                : Map.of();
        return listed.stream()
                .map(one -> card(
                        one,
                        offers.getOrDefault(one.card().eventId(), List.of()),
                        calculations.getOrDefault(one.card().eventId(), List.of()),
                        now))
                .toList();
    }

    private QueryService.Event card(
            ListedEvent listed, List<OfferRow> offers, List<Calculation> calculations, Instant now) {
        var card = listed.card();
        long revision = listed.board().revision();
        boolean mixed = Calculation.mixed(calculations, revision, now);
        List<QueryService.Market> summaries = offers.stream()
                .sorted(Comparator.<OfferRow, String>comparing(
                                offer -> offer.type().periodCode())
                        .thenComparing(offer -> offer.type().templateId().toString())
                        .thenComparing(offer -> offer.marketId().toString()))
                .limit(MAX_SUMMARIES)
                .map(offer -> market(offer, revision, mixed, now))
                .toList();
        return new QueryService.Event(
                card.eventId(),
                listed.board().sportingStatus(),
                revision,
                listed.board().authorityUntil(),
                card.scheduledStart(),
                named(listed, card.sport()),
                named(listed, card.competition()),
                named(listed, card.season()),
                card.participants().stream()
                        .map(one -> new QueryService.Competitor(
                                one.participant().id(), listed.names().get(one.participant()), one.role()))
                        .toList(),
                Freshness.CURRENT,
                summaries,
                offers.size() > MAX_SUMMARIES);
    }

    private static QueryService.Named named(ListedEvent listed, EventCard.Ref ref) {
        return ref == null
                ? null
                : new QueryService.Named(ref.id(), listed.names().get(ref));
    }
}
