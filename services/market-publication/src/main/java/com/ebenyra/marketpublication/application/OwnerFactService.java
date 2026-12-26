package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Deliveries;
import com.ebenyra.marketpublication.domain.Delivery;
import com.ebenyra.marketpublication.domain.EventBoard;
import java.util.UUID;

/** Applies what the event owner published. Receipt and effect are one transaction. */
public class OwnerFactService {

    private final Deliveries deliveries;
    private final BoardStore boards;
    private final BoardFacts facts;
    private final UnitOfWork transaction;

    public OwnerFactService(Deliveries deliveries, BoardStore boards, BoardFacts facts, UnitOfWork transaction) {
        this.deliveries = deliveries;
        this.boards = boards;
        this.facts = facts;
        this.transaction = transaction;
    }

    /** An event belongs to a tenant, so every book with a board for it learns of it. */
    public void eventStated(Delivery delivery, UUID eventId, String status, int revision) {
        // The aggregate is what the inbox judges; a payload naming another event is not applied to either.
        if (!delivery.aggregateId().equals(eventId)) {
            throw new IllegalArgumentException("A fact of an event names that event");
        }
        transaction.run(() -> {
            Deliveries.Verdict verdict = deliveries.receive(delivery);
            if (verdict == Deliveries.Verdict.DUPLICATE) {
                return;
            }
            // Kept for every event, so that a command whose owner read is older than this fact is refused.
            // A contradicting fact states no revision that is believed; the quarantine refuses the event instead.
            boards.ownerStated(delivery.tenantId(), eventId, verdict == Deliveries.Verdict.CONFLICT ? 0 : revision);
            // A book that never put the event on or off has no board, and nothing to lower.
            for (UUID book : boards.books(delivery.tenantId(), eventId)) {
                Scope scope = new Scope(delivery.tenantId(), book);
                EventBoard before = boards.lock(scope, eventId);
                EventBoard after = verdict == Deliveries.Verdict.CONFLICT
                        ? before.distrusted()
                        : reported(before, status, revision);
                keep(scope, eventId, before, after, delivery.producer(), "OWNER_" + verdict);
            }
        });
    }

    private static EventBoard reported(EventBoard board, String status, int revision) {
        String stated = status == null ? board.sportingStatus() : status;
        return stated == null ? board : board.reported(new EventBoard.Sporting(stated, revision));
    }

    private void keep(Scope scope, UUID eventId, EventBoard before, EventBoard after, String actor, String reason) {
        if (after.equals(before)) {
            return;
        }
        boards.save(scope, eventId, after);
        if (after.revision() != before.revision()) {
            boards.record(scope, eventId, after, actor, reason);
            facts.changed(scope, eventId, after);
        }
    }
}
