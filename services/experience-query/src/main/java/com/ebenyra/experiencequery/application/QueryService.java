package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.application.port.StreamStore;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.EventCard;
import com.ebenyra.experiencequery.domain.ListedEvent;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What a player of a book may see now. An event that may not be shown is answered like an unknown one. */
public class QueryService {

    private static final int MAX_PAGE = 50;
    private static final int MAX_MARKETS = 100;

    private final ProjectionStore store;
    private final StreamStore stream;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Map<Scope, UUID> mainProfiles;

    public QueryService(
            ProjectionStore store,
            StreamStore stream,
            UnitOfWork transaction,
            Clock clock,
            Map<Scope, UUID> mainProfiles) {
        this.mainProfiles = Map.copyOf(mainProfiles);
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
            List<Competitor> participants) {
        public Event {
            participants = List.copyOf(participants);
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

    public record Market(
            UUID marketId,
            UUID profileId,
            boolean locked,
            UUID generationId,
            long priceVersion,
            long publicationVersion,
            Instant validUntil,
            List<OfferRow.Selection> selections,
            String line,
            UUID mainMarketId) {
        public Market {
            selections = List.copyOf(selections);
        }
    }

    /** @param nextCursor the market to continue after, null on the last page */
    public record Markets(
            UUID eventId, long boardRevision, List<Market> data, UUID nextCursor, StreamService.Position position) {
        public Markets {
            data = List.copyOf(data);
        }
    }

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
            return new Events(found.stream().map(QueryService::event).toList(), next, generation, position(scope), now);
        });
    }

    public Event event(Scope scope, UUID eventId) {
        return transaction.snapshot(() -> {
            requireReadable();
            return store.shown(scope, eventId, View.ALL.statuses, clock.instant())
                    .map(QueryService::event)
                    .orElseThrow(Problem::notFound);
        });
    }

    static Event event(ListedEvent listed) {
        var card = listed.card();
        return new Event(
                card.eventId(),
                listed.board().sportingStatus(),
                listed.board().revision(),
                listed.board().authorityUntil(),
                card.scheduledStart(),
                named(listed, card.sport()),
                named(listed, card.competition()),
                named(listed, card.season()),
                card.participants().stream()
                        .map(one -> new Competitor(
                                one.participant().id(), listed.names().get(one.participant()), one.role()))
                        .toList());
    }

    /** Read in the snapshot of what is shown; null for a book whose changes are not followed. */
    private StreamService.Position position(Scope scope) {
        return stream.head(scope)
                .map(head -> new StreamService.Position(head.epoch(), head.lastSequence()))
                .orElse(null);
    }

    private static Named named(ListedEvent listed, EventCard.Ref ref) {
        return ref == null ? null : new Named(ref.id(), listed.names().get(ref));
    }

    public Markets markets(Scope scope, UUID eventId, UUID after, int limit) {
        if (limit < 1 || limit > MAX_MARKETS) {
            throw Problem.invalid("INVALID_REQUEST", "A page holds 1 to " + MAX_MARKETS + " markets");
        }
        // One snapshot, so that the offers are judged against the board they are shown with.
        return transaction.snapshot(() -> {
            requireReadable();
            Instant now = clock.instant();
            // The same events as the lists: without the card of its revision an event is not shown here either.
            BoardRow board = store.shown(scope, eventId, View.ALL.statuses, now)
                    .map(ListedEvent::board)
                    .orElseThrow(Problem::notFound);
            List<OfferRow> offers = store.offers(scope, eventId);
            var mixed = OfferRow.mixedProfiles(offers, board.revision(), now);
            // A player is offered the book's MAIN profile and chooses no other; a book without one offers no price.
            UUID main = mainProfiles.get(scope);
            // By market identifier, as their text sorts, so that a page can say where the next one starts.
            List<OfferRow> page = offers.stream()
                    .filter(offer -> offer.profileId().equals(main))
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
                            .map(offer -> new Market(
                                    offer.marketId(),
                                    offer.profileId(),
                                    mixed.contains(offer.profileId()) || offer.locked(board.revision(), now),
                                    offer.generationId(),
                                    offer.priceVersion(),
                                    offer.revision(),
                                    offer.validUntil(),
                                    offer.selections(),
                                    offer.line(),
                                    offer.mainMarketId()))
                            .toList(),
                    page.size() > limit ? shown.getLast().marketId() : null,
                    position(scope));
        });
    }

    private void requireReadable() {
        if (!store.readable()) {
            throw new Problem(ErrorKind.UNAVAILABLE, "PROJECTION_REBUILDING", "The view is being rebuilt", true);
        }
    }
}
