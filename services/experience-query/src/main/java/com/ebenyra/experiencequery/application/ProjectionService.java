package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.Deliveries;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Delivery;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.OfferRow;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Applies the facts of S14. Each effect commits with its inbox entry; a fact that contradicts an accepted one hides
 * the event it names rather than being dropped.
 */
public class ProjectionService {

    private final Deliveries deliveries;
    private final ProjectionStore store;
    private final TickerService ticker;
    private final UnitOfWork transaction;

    public ProjectionService(
            Deliveries deliveries, ProjectionStore store, UnitOfWork transaction, TickerService ticker) {
        this.ticker = ticker;
        this.deliveries = deliveries;
        this.store = store;
        this.transaction = transaction;
    }

    public void boardChanged(Delivery delivery, BoardRow row) {
        apply(delivery, row.eventId(), scope -> store.board(scope, row));
    }

    public void authorityRenewed(Delivery delivery, UUID eventId, long boardRevision, Instant until) {
        apply(delivery, eventId, scope -> store.authority(scope, eventId, boardRevision, until));
    }

    public void offered(Delivery delivery, OfferRow row, String cause) {
        apply(delivery, row.eventId(), scope -> {
            // A fact that the view does not take, because it is older, is no change either.
            if (store.offer(scope, row)) {
                ticker.published(scope, row, cause);
            }
        });
    }

    public void assigned(Delivery delivery, MainLine line) {
        apply(delivery, line.eventId(), scope -> store.mainLine(scope, line));
    }

    /** Hides an event of which a fact could not be applied. */
    public void distrust(Scope scope, UUID eventId) {
        transaction.run(() -> {
            // The view's state is locked first, as for every fact, so that a rebuild cannot cross this.
            store.generationForFacts();
            store.distrust(scope, eventId);
        });
    }

    /** Closes the view: facts can no longer be applied, so nothing it holds is known to be current. */
    public void block() {
        transaction.run(store::block);
    }

    public boolean whole() {
        return transaction.readOnly(store::whole);
    }

    private void apply(Delivery delivery, UUID eventId, Consumer<Scope> effect) {
        transaction.run(() -> {
            Scope scope = new Scope(delivery.tenantId(), delivery.bookId());
            switch (deliveries.receive(delivery, store.generationForFacts())) {
                case APPLY -> effect.accept(scope);
                case CONFLICT -> store.distrust(scope, eventId);
                default -> {
                    // A repeat changes nothing.
                }
            }
        });
    }
}
