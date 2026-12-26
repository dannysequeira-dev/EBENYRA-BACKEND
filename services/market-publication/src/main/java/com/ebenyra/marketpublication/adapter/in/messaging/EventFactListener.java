package com.ebenyra.marketpublication.adapter.in.messaging;

import com.ebenyra.infrastructure.messaging.FactHandler;
import com.ebenyra.infrastructure.messaging.ReceivedFact;
import com.ebenyra.marketpublication.application.AuthorityService;
import com.ebenyra.marketpublication.application.OwnerFactService;
import com.ebenyra.marketpublication.application.port.FeedPosition;
import com.ebenyra.marketpublication.domain.Delivery;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** The sporting facts of S07. Every fact of an event states its identity and revision. */
@Component
public class EventFactListener implements FactHandler {

    private final OwnerFactService facts;
    private final AuthorityService authority;

    public EventFactListener(OwnerFactService facts, AuthorityService authority) {
        this.facts = facts;
        this.authority = authority;
    }

    @Override
    public void recover() {
        authority.reconcile();
    }

    @Override
    public boolean blockEvent(ReceivedFact fact) {
        if (!"Event".equals(fact.aggregateType())) {
            return false;
        }
        authority.distrustEvent(fact.tenantId(), fact.aggregateId());
        return true;
    }

    @Override
    public void blockAll() {
        authority.distrustAll();
    }

    @Override
    public boolean whole() {
        // A reconciliation that did not finish left no position behind it.
        return true;
    }

    @Override
    public String producer() {
        return "event-lifecycle";
    }

    @Override
    public String group() {
        return FeedPosition.CONSUMER;
    }

    @Override
    public void handle(ReceivedFact fact) {
        JsonNode payload = fact.payload();
        if (!"Event".equals(fact.aggregateType())) {
            return;
        }
        // A fact that cannot be read fails and blocks, rather than being taken without effect.
        if (fact.schemaVersion() != 1 || !payload.path("revision").isInt()) {
            throw new IllegalArgumentException("Unreadable event fact " + fact.eventId());
        }
        facts.eventStated(
                new Delivery(
                        fact.eventId(),
                        fact.producer(),
                        fact.eventType(),
                        fact.schemaVersion(),
                        fact.aggregateType(),
                        fact.aggregateId(),
                        fact.aggregateVersion(),
                        fact.tenantId(),
                        fact.bookId(),
                        payload.toString()),
                UUID.fromString(payload.path("eventId").asString("")),
                payload.path("status").asString(null),
                payload.path("revision").asInt());
    }
}
