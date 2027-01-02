package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.IdempotentCommands;
import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Markets;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.application.port.Prices;
import com.ebenyra.marketpublication.domain.Attribution;
import com.ebenyra.marketpublication.domain.EventBoard;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/**
 * Trader control of one offer and the recording of offers that stopped counting. Suspending and closing need no other
 * service; resuming checks the owners again. All of it holds the board of the event.
 */
public class OfferService {

    private final OfferLowering lowering;
    private final OfferStore offers;
    private final BoardStore boards;
    private final BoardFacts facts;
    private final Prices prices;
    private final Markets markets;
    private final IdempotentCommands commands;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration maxAuthorityAge;
    private final PublicationFence fence;

    public OfferService(
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Prices prices,
            Markets markets,
            IdempotentCommands commands,
            UnitOfWork transaction,
            Clock clock,
            Duration maxAuthorityAge,
            PublicationFence fence) {
        this.fence = fence;
        this.lowering = new OfferLowering(offers, boards, facts);
        this.offers = offers;
        this.boards = boards;
        this.facts = facts;
        this.prices = prices;
        this.markets = markets;
        this.commands = commands;
        this.transaction = transaction;
        this.clock = clock;
        this.maxAuthorityAge = maxAuthorityAge;
    }

    public enum Action {
        SUSPEND,
        RESUME,
        CLOSE
    }

    /** @param expectedRevision the offer revision that the caller saw; suspending does not need it */
    public record Command(
            Scope scope,
            UUID profileId,
            UUID marketId,
            Action action,
            Long expectedRevision,
            String actor,
            String idempotencyKey,
            String reason,
            Attribution by) {
        public Command {
            if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
            }
            if (profileId == null || action == null || action != Action.SUSPEND && expectedRevision == null) {
                throw Problem.invalid("INVALID_REQUEST", "Name the profile, the action and the revision that was seen");
            }
        }
    }

    public record Receipt(UUID marketId, UUID profileId, String state, long revision) {}

    public Receipt control(Command command) {
        Scope scope = command.scope();
        String hash = Hashes.of(
                command.by(),
                command.profileId(),
                command.marketId(),
                command.action(),
                command.expectedRevision(),
                command.reason());
        if (transaction.readOnly(() -> boards.answered(scope, command.idempotencyKey()))) {
            return transaction.call(() -> commands.execute(scope, command.idempotencyKey(), hash, Receipt.class, () -> {
                throw new IllegalStateException("A committed command does not run again");
            }));
        }
        PricedMarket published = transaction
                .readOnly(() -> offers.published(scope, command.profileId(), command.marketId()))
                .orElseThrow(Problem::notFound);
        if (command.action() == Action.RESUME) {
            requireStillOwned(scope, published);
        }
        return transaction.call(() -> commands.execute(
                scope, command.idempotencyKey(), hash, Receipt.class, () -> write(command, published)));
    }

    /** Records as suspended what has expired or was published before the board changed. Answers how many. */
    public int recordLapsed(int limit) {
        int recorded = 0;
        for (OfferStore.Lapsed lapsed : transaction.readOnly(() -> offers.lapsed(clock.instant(), limit))) {
            recorded += transaction.call(() -> record(lapsed));
        }
        return recorded;
    }

    private int record(OfferStore.Lapsed lapsed) {
        Scope scope = lapsed.scope();
        EventBoard board = boards.lock(scope, lapsed.eventId());
        Offer offer = offers.find(scope, lapsed.profileId(), lapsed.marketId()).orElseThrow();
        boolean expired = !clock.instant().isBefore(offer.validUntil());
        if (offer.state() != Offer.State.OPEN || !expired && offer.boardRevision() == board.revision()) {
            return 0;
        }
        String cause = expired ? "EXPIRED" : "BOARD_CHANGED";
        save(
                scope,
                lapsed.profileId(),
                lapsed.marketId(),
                offer.suspended(cause),
                "offer-sweep",
                cause,
                null,
                BoardFacts.Change.SUSPENDED);
        lowering.dependents(scope, lapsed.profileId(), lapsed.eventId(), lapsed.marketId(), "offer-sweep");
        return 1;
    }

    private void requireStillOwned(Scope scope, PricedMarket published) {
        Markets.Definition market = markets.find(scope.tenantId(), scope.bookId(), published.marketId())
                .orElseThrow(Problem::notFound);
        long current = prices.currentVersion(
                        scope.tenantId(), scope.bookId(), published.profileId(), published.marketId())
                .orElseThrow(Problem::notFound);
        if (!"DEFINED".equals(market.state())
                || market.revision() != published.marketRevision()
                || current != published.version()) {
            throw Problem.conflict("REPUBLISH_REQUIRED", "The market or its price changed since it was published");
        }
    }

    private Receipt write(Command command, PricedMarket published) {
        Scope scope = command.scope();
        UUID profile = command.profileId();
        UUID market = command.marketId();
        // Opening is fenced; suspending and closing never are. Before any other lock of the command.
        if (command.action() == Action.RESUME) {
            fence.requireOpen(scope);
        }
        offers.lockInvalidations(scope, false);
        if (command.action() == Action.RESUME) {
            // The statement is locked first; a fact that arrives meanwhile waits and then sees this offer.
            if (offers.marketStated(scope.tenantId(), market, published.marketRevision())
                    > published.marketRevision()) {
                throw Problem.conflict("REPUBLISH_REQUIRED", "The market changed since it was published");
            }
            if (boards.marketQuarantined(market)) {
                throw Problem.conflict("MARKET_QUARANTINED", "The market owner stated contradicting facts");
            }
            var priced = offers.priceStated(scope, published.profileId(), market, published.version(), false);
            if (priced.version() > published.version()) {
                throw Problem.conflict("REPUBLISH_REQUIRED", "A newer price was published meanwhile");
            }
            if (priced.contradicted()) {
                throw Problem.conflict("PRICE_QUARANTINED", "The pricing owner stated contradicting facts");
            }
            if (offers.tradingSuspended(scope, profile, market)) {
                throw Problem.conflict("TRADING_SUSPENDED", "A trader holds the market suspended");
            }
            if (offers.invalidations(scope).stream().anyMatch(stated -> stated.covers(published.lineage()))) {
                throw Problem.conflict("REPUBLISH_REQUIRED", "An owner withdrew what the price depends on");
            }
        }
        EventBoard board = boards.lock(scope, published.eventId());
        Offer offer = offers.find(scope, profile, market).orElseThrow(Problem::notFound);
        if (command.expectedRevision() != null && command.expectedRevision() != offer.revision()) {
            throw Problem.conflict("REVISION_CONFLICT", "The offer has another revision");
        }
        Offer next = switch (command.action()) {
            case SUSPEND -> offer.suspended(Offer.TRADER_HOLD);
            case CLOSE -> offer.closed();
            case RESUME -> resumed(scope, published, board, offer);
        };
        save(
                scope,
                profile,
                market,
                next,
                command.actor(),
                command.reason(),
                command.by(),
                switch (command.action()) {
                    case SUSPEND -> BoardFacts.Change.SUSPENDED;
                    case CLOSE -> BoardFacts.Change.CLOSED;
                    case RESUME -> BoardFacts.Change.RESUMED;
                });
        if (next.state() != Offer.State.OPEN) {
            lowering.dependents(scope, profile, published.eventId(), market, command.actor(), command.by());
        }
        return new Receipt(market, profile, next.state().name(), next.revision());
    }

    private Offer resumed(Scope scope, PricedMarket published, EventBoard board, Offer offer) {
        PricedMarket pointed = offers.published(scope, published.profileId(), published.marketId())
                .orElseThrow();
        if (pointed.version() != published.version()) {
            throw Problem.conflict("REPUBLISH_REQUIRED", "A newer price was published meanwhile");
        }
        // Never beside another calculation of the same event.
        for (UUID other :
                offers.open(scope, published.profileId(), published.eventId()).keySet()) {
            if (!offers.published(scope, published.profileId(), other)
                    .orElseThrow()
                    .generationId()
                    .equals(published.generationId())) {
                throw Problem.conflict("REPUBLISH_REQUIRED", "Another calculation is offered now");
            }
        }
        // A derived line comes back only beside the main line that shaped it.
        var main = published.main();
        if (main != null
                && offers.find(scope, published.profileId(), main.marketId())
                        .filter(held -> held.state() == Offer.State.OPEN && held.version() == main.version())
                        .isEmpty()) {
            throw Problem.conflict(Offer.MAIN_NOT_OFFERED, "The main line of this line is not offered");
        }
        Instant now = clock.instant();
        return offer.resumed(board, board.visibility(now, maxAuthorityAge), now);
    }

    private void save(
            Scope scope,
            UUID profile,
            UUID market,
            Offer next,
            String actor,
            String reason,
            Attribution by,
            BoardFacts.Change change) {
        offers.save(scope, profile, market, next, actor, reason, by);
        facts.offered(scope, change, offers.published(scope, profile, market).orElseThrow(), next);
    }
}
