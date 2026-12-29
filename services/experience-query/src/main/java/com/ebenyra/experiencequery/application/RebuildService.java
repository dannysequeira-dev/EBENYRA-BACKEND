package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.BoardSnapshots;
import com.ebenyra.experiencequery.application.port.CardStore;
import com.ebenyra.experiencequery.application.port.FeedPosition;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import java.util.List;
import java.util.UUID;

/**
 * Builds the view again from S14. It is closed for reading until every page of every scope is in, so a failure leaves
 * it closed and the rebuild is run again. Facts keep arriving meanwhile; revisions decide which is newer.
 */
public class RebuildService {

    private final CardStore cards;
    private final ProjectionStore store;
    private final FeedPosition feed;
    private final BoardSnapshots snapshots;
    private final UnitOfWork transaction;
    private final List<Scope> scopes;
    private final boolean consumed;
    private final TickerService ticker;

    public RebuildService(
            CardStore cards,
            ProjectionStore store,
            FeedPosition feed,
            BoardSnapshots snapshots,
            UnitOfWork transaction,
            List<Scope> scopes,
            boolean consumed,
            TickerService ticker) {
        this.ticker = ticker;
        this.consumed = consumed;
        this.cards = cards;
        this.store = store;
        this.feed = feed;
        this.snapshots = snapshots;
        this.transaction = transaction;
        this.scopes = List.copyOf(scopes);
    }

    public record Result(long generation, int events) {}

    /** The books of the view; a rebuild closes and reads all of them. */
    public List<Scope> scopes() {
        return List.copyOf(scopes);
    }

    /**
     * An operator's rebuild: facts older than the log end of the consumer's recovery are not read again. Where facts are
     * consumed, this only closes the view and the consumer fills and opens it, so that it cannot open while nothing
     * reads the facts. The answer then counts no events yet.
     */
    public Result requested() {
        // An owner that was restored can state a revision again with other content, so its cards are read again.
        // The generation is taken first: a card being kept holds it, so none is kept across the clear.
        long closed = transaction.call(() -> {
            long generation = store.beginRebuild();
            cards.clear();
            feed.forget();
            return generation;
        });
        return consumed ? new Result(closed, 0) : rebuild();
    }

    public Result rebuild() {
        Result read = read();
        open(read.generation());
        return read;
    }

    /** Opens the view that {@link #read()} filled; a later rebuild or block keeps it closed. */
    public void open(long generation) {
        transaction.run(() -> {
            store.activate(generation);
            scopes.forEach(ticker::restart);
        });
    }

    /** Closes the view and fills it from the owner. It stays closed until {@link #open(long)}. */
    public Result read() {
        // Closed first and emptied after, so that a slow delete cannot leave the old view open.
        long generation = transaction.call(store::beginRebuild);
        transaction.run(() -> {
            current(generation);
            store.clear();
        });
        int events = 0;
        for (Scope scope : scopes) {
            UUID after = null;
            do {
                BoardSnapshots.Page page = snapshots.page(scope, after);
                transaction.run(() -> keep(scope, generation, page));
                events += page.boards().size();
                after = page.next();
            } while (after != null);
        }
        transaction.run(() -> current(generation));
        return new Result(generation, events);
    }

    private void keep(Scope scope, long generation, BoardSnapshots.Page page) {
        current(generation);
        page.boards().forEach(board -> {
            store.board(scope, board);
            // The same revision may be held from a fact with an earlier end of its authority.
            if (board.authorityUntil() != null) {
                store.authority(scope, board.eventId(), board.revision(), board.authorityUntil());
            }
        });
        page.mainLines().forEach(line -> store.mainLine(scope, line));
        page.offers().forEach(offer -> store.offer(scope, offer));
    }

    private void current(long generation) {
        if (!store.rebuilding(generation)) {
            throw Problem.conflict("REBUILD_SUPERSEDED", "A later rebuild has started");
        }
    }
}
