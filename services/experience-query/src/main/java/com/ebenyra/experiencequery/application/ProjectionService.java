package com.ebenyra.experiencequery.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.port.Deliveries;
import com.ebenyra.experiencequery.application.port.ProjectionStore;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Delivery;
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
    private final UnitOfWork transaction;

    public ProjectionService(Deliveries deliveries, ProjectionStore store, UnitOfWork transaction) {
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

    public void offered(Delivery delivery, OfferRow row) {
        apply(delivery, row.eventId(), scope -> store.offer(scope, row));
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
