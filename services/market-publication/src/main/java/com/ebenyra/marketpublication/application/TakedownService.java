package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.domain.Attribution;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Takes a whole book off the board, in bounded batches (F012-02, D012-22). Each event is taken off in its own
 * transaction under the lock of its board and needs no other service; one that fails does not hold the others. The
 * command keeps no receipt: a repeat takes off what is on then. It publishes, lifts, closes and prices nothing.
 */
public class TakedownService {

    static final int BATCH = 50;
    private static final Duration BATCH_TIME = Duration.ofSeconds(5);
    private static final UUID FIRST = new UUID(0, 0);
    private static final Logger LOG = LoggerFactory.getLogger(TakedownService.class);

    private final BoardStore boards;
    private final OfferStore offers;
    private final BoardFacts facts;
    private final UnitOfWork transaction;
    private final Clock clock;
    private final Duration maxAuthorityAge;

    public TakedownService(
            BoardStore boards,
            OfferStore offers,
            BoardFacts facts,
            UnitOfWork transaction,
            Clock clock,
            Duration maxAuthorityAge) {
        this.boards = boards;
        this.offers = offers;
        this.facts = facts;
        this.transaction = transaction;
        this.clock = clock;
        this.maxAuthorityAge = maxAuthorityAge;
    }

    /** @param after where the last batch ended, or null to start */
    public record Command(Scope scope, UUID after, String actor, String reason, Attribution by) {
        public Command {
            if (reason == null || reason.isBlank() || reason.length() > 500 || reason.indexOf(0) >= 0) {
                throw Problem.invalid("REASON_REQUIRED", "A reason of at most 500 characters is required");
            }
        }
    }

    public record Failure(UUID eventId, String code) {}

    /**
     * @param next from where to go on, null when no event is left after this batch
     * @param live what is still offered in the book after this batch
     */
    public record Result(List<UUID> takenOff, List<Failure> failed, UUID next, Live live) {
        public Result {
            takenOff = List.copyOf(takenOff);
            failed = List.copyOf(failed);
        }
    }

    public record Live(long liveOffers, Instant latestExpiry) {}

    public Result takeDown(Command command) {
        Scope scope = command.scope();
        Instant end = clock.instant().plus(BATCH_TIME);
        UUID after = command.after() == null ? FIRST : command.after();
        List<UUID> events = transaction.readOnly(() -> boards.onBoard(scope, after, BATCH + 1));
        List<UUID> takenOff = new ArrayList<>();
        List<Failure> failed = new ArrayList<>();
        UUID last = null;
        int tried = 0;
        for (UUID event : events.subList(0, Math.min(BATCH, events.size()))) {
            if (tried > 0 && clock.instant().isAfter(end)) {
                break;
            }
            tried++;
            last = event;
            try {
                if (transaction.call(() -> takeOff(command, event))) {
                    takenOff.add(event);
                }
            } catch (Problem refused) {
                failed.add(new Failure(event, refused.code()));
            } catch (RuntimeException broken) {
                LOG.warn("Event {} could not be taken off", event, broken);
                failed.add(new Failure(event, "NOT_TAKEN_OFF"));
            }
        }
        return new Result(takenOff, failed, tried < events.size() ? last : null, live(scope));
    }

    public Live live(Scope scope) {
        Instant now = clock.instant();
        var live = transaction.readOnly(() -> offers.live(scope, now, now.minus(maxAuthorityAge)));
        return new Live(live.offers(), live.latestExpiry());
    }

    private boolean takeOff(Command command, UUID event) {
        EventBoard board = boards.lock(command.scope(), event);
        if (board.intent() != EventBoard.Intent.ON_BOARD) {
            return false;
        }
        EventBoard off = board.takeOff();
        boards.save(command.scope(), event, off);
        boards.record(command.scope(), event, off, command.actor(), command.reason(), command.by());
        facts.changed(command.scope(), event, off);
        return true;
    }
}
