package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.exceptions.Problem;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.BoardSnapshots;
import com.ebenyra.experiencequery.application.port.FeedPosition;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import java.util.List;
import java.util.UUID;

/**
 * Builds the view again from S14. It is closed for reading until every page of every scope is in, so a failure leaves
 * it closed and the rebuild is run again. Facts keep arriving meanwhile; revisions decide which is newer.
 */
public class RebuildService {

    private final ProjectionStore store;
    private final FeedPosition feed;
    private final BoardSnapshots snapshots;
    private final UnitOfWork transaction;
    private final List<Scope> scopes;

    public RebuildService(
            ProjectionStore store,
            FeedPosition feed,
            BoardSnapshots snapshots,
            UnitOfWork transaction,
            List<Scope> scopes) {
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

    /** An operator's rebuild: facts older than the log end of the consumer's recovery are not read again. */
    public Result requested() {
        transaction.run(feed::forget);
        return rebuild();
    }

    public Result rebuild() {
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
        transaction.run(() -> {
            current(generation);
            store.activate(generation);
        });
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
        page.offers().forEach(offer -> store.offer(scope, offer));
    }

    private void current(long generation) {
        if (!store.rebuilding(generation)) {
            throw Problem.conflict("REBUILD_SUPERSEDED", "A later rebuild has started");
        }
    }
}
