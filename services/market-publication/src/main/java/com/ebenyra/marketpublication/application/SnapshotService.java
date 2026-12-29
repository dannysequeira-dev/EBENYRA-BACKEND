package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.domain.EventBoard;
import com.ebenyra.marketpublication.domain.FamilyMainLine;
import com.ebenyra.marketpublication.domain.Offer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The boards of one book and what they offer, page by page, for a consumer that builds or repairs its view. Every row
 * carries its revision, so that a change seen meanwhile is not overwritten by an older page.
 */
public class SnapshotService {

    private static final int MAX_PAGE = 50;

    private final BoardStore boards;
    private final OfferStore offers;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration maxAuthorityAge;

    public SnapshotService(
            BoardStore boards, OfferStore offers, UnitOfWork transaction, Clock clock, Duration maxAuthorityAge) {
        this.boards = boards;
        this.offers = offers;
        this.transaction = transaction;
        this.clock = clock;
        this.maxAuthorityAge = maxAuthorityAge;
    }

    /** @param next the event to continue after, null on the last page */
    public record Page(List<Board> events, UUID next) {
        public Page {
            events = List.copyOf(events);
        }
    }

    /** @param authorityUntil null when no authority counts */
    public record Board(
            UUID eventId,
            EventBoard.Intent intent,
            long revision,
            String sportingStatus,
            int ownerRevision,
            Instant authorityUntil,
            List<Market> offers,
            List<FamilyMainLine> mainLines) {
        public Board {
            offers = List.copyOf(offers);
            mainLines = List.copyOf(mainLines);
        }
    }

    public record Market(
            UUID marketId,
            UUID profileId,
            UUID generationId,
            Offer.State state,
            String cause,
            long revision,
            long boardRevision,
            long priceVersion,
            long marketRevision,
            Instant validUntil,
            List<Selection> selections,
            String line,
            UUID mainMarketId,
            UUID sportId,
            UUID templateId,
            Integer templateRevision,
            String periodCode) {
        public Market {
            selections = List.copyOf(selections);
        }
    }

    /** Only what is shown of a selection: never the inputs of its price. */
    public record Selection(String key, String american, String decimal) {}

    public Page page(Scope scope, UUID after, int limit) {
        if (limit < 1 || limit > MAX_PAGE) {
            throw Problem.invalid("INVALID_REQUEST", "A page holds 1 to " + MAX_PAGE + " events");
        }
        // One snapshot, so that the offers of a board are of the same moment as the board.
        return transaction.snapshot(() -> {
            Map<UUID, EventBoard> found = boards.page(scope, after == null ? new UUID(0, 0) : after, limit);
            List<UUID> events = List.copyOf(found.keySet());
            List<OfferStore.Published> published = events.isEmpty() ? List.of() : offers.ofEvents(scope, events);
            List<FamilyMainLine> lines = events.isEmpty() ? List.of() : offers.mainLines(scope, events);
            Instant now = clock.instant();
            return new Page(
                    events.stream()
                            .map(event -> board(event, found.get(event), published, lines, now))
                            .toList(),
                    events.size() < limit ? null : events.getLast());
        });
    }

    private Board board(
            UUID event,
            EventBoard board,
            List<OfferStore.Published> published,
            List<FamilyMainLine> lines,
            Instant now) {
        return new Board(
                event,
                board.intent(),
                board.revision(),
                board.sportingStatus() == null ? "" : board.sportingStatus(),
                board.ownerRevision(),
                board.stated(now, maxAuthorityAge) ? board.observedAt().plus(maxAuthorityAge) : null,
                published.stream()
                        .filter(entry -> entry.price().eventId().equals(event))
                        .map(SnapshotService::market)
                        .toList(),
                lines.stream().filter(line -> line.eventId().equals(event)).toList());
    }

    private static Market market(OfferStore.Published entry) {
        Offer offer = entry.offer();
        var price = entry.price();
        return new Market(
                price.marketId(),
                price.profileId(),
                price.generationId(),
                offer.state(),
                offer.cause(),
                offer.revision(),
                offer.boardRevision(),
                offer.version(),
                price.marketRevision(),
                offer.validUntil(),
                price.selections().stream()
                        .map(selection -> new Selection(selection.key(), selection.american(), selection.decimal()))
                        .toList(),
                price.line(),
                price.mainMarketId(),
                price.typing() == null ? null : price.typing().sportId(),
                price.typing() == null ? null : price.typing().templateId(),
                price.typing() == null ? null : price.typing().templateRevision(),
                price.typing() == null ? null : price.typing().periodCode());
    }
}
