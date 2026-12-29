package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.application.port.StreamStore;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Calculation;
import com.ebenyra.experiencequery.domain.Freshness;
import com.ebenyra.experiencequery.domain.LineRole;
import com.ebenyra.experiencequery.domain.ListedEvent;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.MarketGroups;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/** What a player of a book may see now. An event that may not be shown is answered like an unknown one. */
public class QueryService {

    private static final int MAX_PAGE = 50;
    private static final int MAX_MARKETS = 100;

    private final ProjectionStore store;
    private final StreamStore stream;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final OfferViews views;

    public QueryService(
            ProjectionStore store, StreamStore stream, UnitOfWork transaction, Clock clock, OfferViews views) {
        this.views = views;
        this.store = store;
        this.stream = stream;
        this.transaction = transaction;
        this.clock = clock;
    }

    public enum View {
        ALL(List.of("SCHEDULED", "IN_PROGRESS")),
        UPCOMING(List.of("SCHEDULED")),
        LIVE(List.of("IN_PROGRESS"));

        private final List<String> statuses;

        View(List<String> statuses) {
            this.statuses = statuses;
        }
    }

    /** What a list is narrowed to; a null part narrows nothing. */
    public record Narrowing(UUID sportId, UUID competitionId, UUID seasonId, Instant startFrom, Instant startTo) {}

    /**
     * The last event of a page, in the generation of the view that the page was read from. A null start stands for
     * none stated.
     */
    public record After(long generation, Instant scheduledStart, UUID eventId) {}

    public record Named(UUID id, String name) {}

    public record Competitor(UUID id, String name, String role) {}

    public record Event(
            UUID eventId,
            String sportingStatus,
            long boardRevision,
            Instant authorityUntil,
            Instant scheduledStart,
            Named sport,
            Named competition,
            Named season,
            List<Competitor> participants,
            Freshness freshness,
            List<Market> mainMarkets,
            boolean moreMainMarkets) {
        public Event {
            participants = List.copyOf(participants);
            mainMarkets = List.copyOf(mainMarkets);
        }
    }

    /**
     * A page of events. Boards and starts can change between two pages, so an event can be met twice or missed; a
     * rebuild of the view ends the cursor.
     *
     * @param next where the next page starts, null on the last page
     */
    public record Events(
            List<Event> data, After next, long projectionGeneration, StreamService.Position position, Instant asOf) {
        public Events {
            data = List.copyOf(data);
        }
    }

    /**
     * One offer as a player sees it.
     *
     * @param locked no price of it may be taken as on offer
     * @param availability OPEN, SUSPENDED or CLOSED; never OPEN while locked
     */
    public record Market(
            UUID marketId,
            UUID profileId,
            UUID templateId,
            Integer templateRevision,
            String periodCode,
            MarketGroups.Group group,
            LineRole lineRole,
            String line,
            UUID mainMarketId,
            boolean locked,
            String availability,
            Freshness freshness,
            UUID generationId,
            long priceVersion,
            long publicationVersion,
            Instant validUntil,
            List<OfferRow.Selection> selections) {
        public Market {
            selections = List.copyOf(selections);
        }
    }

    /** @param nextCursor the market to continue after, null on the last page */
    public record Markets(
            UUID eventId,
            long boardRevision,
            List<Market> data,
            String nextCursor,
            StreamService.Position position,
            Instant asOf,
            Freshness freshness) {
        public Markets {
            data = List.copyOf(data);
        }
    }

    /** The current offer of one market. */
    public record Price(
            UUID eventId,
            long boardRevision,
            Market data,
            StreamService.Position position,
            Instant asOf,
            Freshness freshness) {}

    public Events events(Scope scope, View view, Narrowing narrowing, After after, int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw Problem.invalid("INVALID_REQUEST", "A page holds 1 to " + MAX_PAGE + " events");
        }
        var filter = new ProjectionStore.Filter(
                narrowing.sportId(),
                narrowing.competitionId(),
                narrowing.seasonId(),
                narrowing.startFrom(),
                narrowing.startTo());
        return transaction.snapshot(() -> {
            requireReadable();
            Instant now = clock.instant();
            long generation = store.generation();
            if (after != null && after.generation() != generation) {
                throw Problem.conflict("CURSOR_EXPIRED", "The view was rebuilt; start the list again");
            }
            var from = after == null ? null : new ProjectionStore.Position(after.scheduledStart(), after.eventId());
            List<ListedEvent> found = store.visible(scope, view.statuses, now, filter, from, limit);
            After next = found.size() < limit
                    ? null
                    : new After(
                            generation,
                            found.getLast().card().scheduledStart(),
                            found.getLast().card().eventId());
            return new Events(views.cards(scope, found, now), next, generation, position(scope), now);
        });
    }

    public Event event(Scope scope, UUID eventId) {
        return transaction.snapshot(() -> {
            requireReadable();
            Instant now = clock.instant();
            var listed = store.shown(scope, eventId, View.ALL.statuses, now).orElseThrow(Problem::notFound);
            return views.cards(scope, List.of(listed), now).getFirst();
        });
    }

    /** Read in the snapshot of what is shown; null for a book whose changes are not followed. */
    private StreamService.Position position(Scope scope) {
        return stream.head(scope)
                .map(head -> new StreamService.Position(head.epoch(), head.lastSequence()))
                .orElse(null);
    }

    private static UUID after(String prefix, String cursor) {
        if (cursor == null) {
            return null;
        }
        try {
            if (cursor.startsWith(prefix) && cursor.length() == prefix.length() + 36) {
                return UUID.fromString(cursor.substring(prefix.length()));
            }
        } catch (IllegalArgumentException refused) {
            // Answered below, as for a cursor of another group.
        }
        throw Problem.invalid("INVALID_CURSOR", "The cursor is not of this list");
    }

    /**
     * @param group ALL, a classification, or DERIVATIVES for the derived lines of every classification; a cursor belongs
     *     to the group and grouping version that gave it
     */
    public Markets markets(Scope scope, UUID eventId, String group, String cursor, int limit) {
        if (limit < 1 || limit > MAX_MARKETS) {
            throw Problem.invalid("INVALID_REQUEST", "A page holds 1 to " + MAX_MARKETS + " markets");
        }
        requireGroup(group);
        String prefix = "ALL".equals(group) ? "" : group + "." + views.groups().version() + ".";
        UUID after = after(prefix, cursor);
        // One snapshot, so that the offers are judged against the board they are shown with.
        return transaction.snapshot(() -> {
            requireReadable();
            Instant now = clock.instant();
            // The same events as the lists: without the card of its revision an event is not shown here either.
            BoardRow board = store.shown(scope, eventId, View.ALL.statuses, now)
                    .map(ListedEvent::board)
                    .orElseThrow(Problem::notFound);
            UUID main = views.mainProfile(scope);
            var calculations = store.calculations(scope, List.of(eventId), main);
            boolean mixed = Calculation.mixed(calculations, board.revision(), now);
            UUID current = Calculation.current(calculations, board.revision(), now);
            Map<UUID, UUID> assigned = MainLine.byMarket(store.mainLines(scope, List.of(eventId), main));
            Predicate<OfferRow> wanted = wanted(group, assigned);
            // By market identifier, as their text sorts, so that a page can say where the next one starts.
            List<OfferRow> page = store.offers(scope, eventId).stream()
                    .filter(offer -> offer.profileId().equals(main))
                    .map(offer -> offer.covered(current))
                    .filter(wanted)
                    .filter(offer ->
                            after == null || offer.marketId().toString().compareTo(after.toString()) > 0)
                    .sorted(Comparator.comparing(offer -> offer.marketId().toString()))
                    .limit(limit + 1L)
                    .toList();
            List<OfferRow> shown = page.size() > limit ? page.subList(0, limit) : page;
            return new Markets(
                    eventId,
                    board.revision(),
                    shown.stream()
                            .map(offer ->
                                    views.market(offer, assigned.get(offer.marketId()), board.revision(), mixed, now))
                            .toList(),
                    page.size() > limit ? prefix + shown.getLast().marketId() : null,
                    position(scope),
                    now,
                    Freshness.CURRENT);
        });
    }

    /** The current offer of a market of an event that may be shown; anything else is answered like an unknown one. */
    public Price price(Scope scope, UUID marketId) {
        return transaction.snapshot(() -> {
            requireReadable();
            Instant now = clock.instant();
            UUID main = views.mainProfile(scope);
            if (main == null) {
                throw Problem.notFound();
            }
            OfferRow offer = store.offer(scope, main, marketId).orElseThrow(Problem::notFound);
            UUID eventId = offer.eventId();
            BoardRow board = store.shown(scope, eventId, View.ALL.statuses, now)
                    .map(ListedEvent::board)
                    .orElseThrow(Problem::notFound);
            var calculations = store.calculations(scope, List.of(eventId), main);
            var market = views.market(
                    offer.covered(Calculation.current(calculations, board.revision(), now)),
                    MainLine.byMarket(store.mainLines(scope, List.of(eventId), main))
                            .get(marketId),
                    board.revision(),
                    Calculation.mixed(calculations, board.revision(), now),
                    now);
            return new Price(eventId, board.revision(), market, position(scope), now, market.freshness());
        });
    }

    /** Refuses an unknown group before anything is read. */
    private void requireGroup(String group) {
        wanted(group, Map.of());
    }

    private Predicate<OfferRow> wanted(String group, Map<UUID, UUID> assigned) {
        if ("ALL".equals(group)) {
            return offer -> true;
        }
        if ("DERIVATIVES".equals(group)) {
            return offer -> offer.lineRole(assigned.get(offer.marketId())) == LineRole.DERIVED;
        }
        var classification = Arrays.stream(MarketGroups.Group.values())
                .filter(one -> one.name().equals(group))
                .findFirst()
                .orElseThrow(() -> Problem.invalid("INVALID_REQUEST", "There is no such market group"));
        return offer -> views.groups().of(offer) == classification;
    }

    private void requireReadable() {
        if (!store.readable()) {
            throw new Problem(ErrorKind.UNAVAILABLE, "PROJECTION_REBUILDING", "The view is being rebuilt", true);
        }
    }
}
