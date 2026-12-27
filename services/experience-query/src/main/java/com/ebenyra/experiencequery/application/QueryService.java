package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.ErrorKind;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** What a player of a book may see now. An event that may not be shown is answered like an unknown one. */
public class QueryService {

    private static final int MAX_PAGE = 50;

    private final ProjectionStore store;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Map<Scope, UUID> mainProfiles;

    public QueryService(ProjectionStore store, UnitOfWork transaction, Clock clock, Map<Scope, UUID> mainProfiles) {
        this.mainProfiles = Map.copyOf(mainProfiles);
        this.store = store;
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

    public record EventCard(UUID eventId, String sportingStatus, long boardRevision, Instant authorityUntil) {}

    /** @param next the event to continue after, null on the last page */
    public record Events(List<EventCard> data, UUID next) {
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
            List<OfferRow.Selection> selections) {
        public Market {
            selections = List.copyOf(selections);
        }
    }

    public record Markets(UUID eventId, long boardRevision, List<Market> data) {
        public Markets {
            data = List.copyOf(data);
        }
    }

    public Events events(Scope scope, View view, UUID after, int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw Problem.invalid("INVALID_REQUEST", "A page holds 1 to " + MAX_PAGE + " events");
        }
        List<EventCard> cards = transaction
                .snapshot(() -> {
                    requireReadable();
                    return store.visible(
                            scope, view.statuses, clock.instant(), after == null ? new UUID(0, 0) : after, limit);
                })
                .stream()
                .map(row -> new EventCard(row.eventId(), row.sportingStatus(), row.revision(), row.authorityUntil()))
                .toList();
        return new Events(cards, cards.size() < limit ? null : cards.getLast().eventId());
    }

    public Markets markets(Scope scope, UUID eventId) {
        // One snapshot, so that the offers are judged against the board they are shown with.
        return transaction.snapshot(() -> {
            requireReadable();
            Instant now = clock.instant();
            BoardRow board =
                    store.find(scope, eventId).filter(row -> row.visible(now)).orElseThrow(Problem::notFound);
            List<OfferRow> offers = store.offers(scope, eventId);
            var mixed = OfferRow.mixedProfiles(offers, board.revision(), now);
            // A player is offered the book's MAIN profile and chooses no other; a book without one offers no price.
            UUID main = mainProfiles.get(scope);
            return new Markets(
                    eventId,
                    board.revision(),
                    offers.stream()
                            .filter(offer -> offer.profileId().equals(main))
                            .map(offer -> new Market(
                                    offer.marketId(),
                                    offer.profileId(),
                                    mixed.contains(offer.profileId()) || offer.locked(board.revision(), now),
                                    offer.generationId(),
                                    offer.priceVersion(),
                                    offer.revision(),
                                    offer.validUntil(),
                                    offer.selections()))
                            .toList());
        });
    }

    private void requireReadable() {
        if (!store.readable()) {
            throw new Problem(ErrorKind.UNAVAILABLE, "PROJECTION_REBUILDING", "The view is being rebuilt", true);
        }
    }
}
