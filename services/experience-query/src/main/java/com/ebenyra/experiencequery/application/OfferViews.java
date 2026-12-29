package com.ebenyra.experiencequery.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.Calculation;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.experiencequery.domain.Freshness;
import com.ebenyra.experiencequery.domain.LineRole;
import com.ebenyra.experiencequery.domain.ListedEvent;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.MarketGroups;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Instant;
import java.util.ArrayList;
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

    /** Selections of all of them together: a market of many selections would make pages and frames too large. */
    static final int MAX_SUMMARY_SELECTIONS = 32;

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

    /** @param assigned the main market of the family of this market, null when none is stated */
    QueryService.Market market(OfferRow offer, UUID assigned, long shownBoardRevision, boolean mixed, Instant now) {
        boolean locked = mixed || offer.locked(shownBoardRevision, now);
        var type = offer.type();
        return new QueryService.Market(
                offer.marketId(),
                offer.profileId(),
                type == null ? null : type.templateId(),
                type == null ? null : type.templateRevision(),
                type == null ? null : type.periodCode(),
                groups.of(offer),
                offer.lineRole(assigned),
                offer.line(),
                offer.shownMain(assigned),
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
     * of the event, as is a line that the publication no longer covers. Three reads for a whole page.
     */
    List<QueryService.Event> cards(Scope scope, List<ListedEvent> listed, Instant now) {
        List<UUID> events = listed.stream().map(one -> one.card().eventId()).toList();
        UUID profile = mainProfile(scope);
        var templates = groups.mainTemplates();
        boolean priced = profile != null && !templates.isEmpty();
        Map<UUID, List<OfferRow>> offers = priced
                ? store.offers(scope, events, profile, templates).stream()
                        .filter(offer -> groups.of(offer) == MarketGroups.Group.MAIN)
                        .filter(offer -> offer.mainMarketId() == null)
                        .collect(Collectors.groupingBy(OfferRow::eventId))
                : Map.of();
        Map<UUID, List<Calculation>> calculations = priced
                ? store.calculations(scope, events, profile).stream()
                        .collect(Collectors.groupingBy(Calculation::eventId))
                : Map.of();
        // By event, so that what is stated for one says nothing about another.
        Map<UUID, List<MainLine>> lines = priced
                ? store.mainLines(scope, events, profile).stream().collect(Collectors.groupingBy(MainLine::eventId))
                : Map.of();
        return listed.stream()
                .map(one -> card(
                        one,
                        offers.getOrDefault(one.card().eventId(), List.of()),
                        calculations.getOrDefault(one.card().eventId(), List.of()),
                        MainLine.byMarket(lines.getOrDefault(one.card().eventId(), List.of())),
                        now))
                .toList();
    }

    private QueryService.Event card(
            ListedEvent listed,
            List<OfferRow> offers,
            List<Calculation> calculations,
            Map<UUID, UUID> assigned,
            Instant now) {
        var card = listed.card();
        long revision = listed.board().revision();
        boolean mixed = Calculation.mixed(calculations, revision, now);
        UUID current = Calculation.current(calculations, revision, now);
        List<OfferRow> wanted = offers.stream()
                .map(offer -> offer.covered(current))
                .filter(offer -> offer.line() == null || !offer.superseded())
                .filter(offer -> offer.lineRole(assigned.get(offer.marketId())) != LineRole.DERIVED)
                .sorted(Comparator.<OfferRow, String>comparing(
                                offer -> offer.type().periodCode())
                        .thenComparing(offer -> offer.type().templateId().toString())
                        .thenComparing(offer -> offer.marketId().toString()))
                .toList();
        List<QueryService.Market> summaries = new ArrayList<>();
        int selections = 0;
        for (OfferRow offer : wanted) {
            if (summaries.size() < MAX_SUMMARIES
                    && selections + offer.selections().size() <= MAX_SUMMARY_SELECTIONS) {
                selections += offer.selections().size();
                summaries.add(market(offer, assigned.get(offer.marketId()), revision, mixed, now));
            }
        }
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
                summaries.size() < wanted.size());
    }

    private static QueryService.Named named(ListedEvent listed, EventCard.Ref ref) {
        return ref == null
                ? null
                : new QueryService.Named(ref.id(), listed.names().get(ref));
    }
}
