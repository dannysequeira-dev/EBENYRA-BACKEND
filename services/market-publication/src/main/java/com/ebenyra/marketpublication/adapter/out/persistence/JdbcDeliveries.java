package com.ebenyra.marketpublication.adapter.out.persistence;

import com.ebenyra.infrastructure.outbox.Inbox;
import com.ebenyra.marketpublication.application.port.Deliveries;
import com.ebenyra.marketpublication.domain.Delivery;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcDeliveries implements Deliveries {

    /** The consumer and the generation of its projection; a rebuild starts the next generation. */
    static final String CONSUMER = "market-publication-board/1";

    /** S07 states one status fact per revision, whatever its type. */
    private static final Map<String, Inbox.Slots> PRODUCERS = Map.of(
            "event-lifecycle",
            Inbox.Slots.perType(List.of(
                            "EventCreated",
                            "EventScheduled",
                            "EventInProgress",
                            "EventSuspended",
                            "EventPostponed",
                            "EventEnded",
                            "EventCancelled",
                            "EventAbandoned")
                    .stream()
                    .collect(Collectors.toMap(Function.identity(), type -> "status"))),
            "market-catalog",
            Inbox.Slots.perType(Map.of("MarketDefined", "state", "MarketArchived", "state")),
            "pricing-engine",
            Inbox.Slots.perType(Map.of("PriceVersionPublished", "price")));

    private final Inbox inbox;
    private final JsonMapper json;

    public JdbcDeliveries(JdbcClient jdbc, JsonMapper json) {
        this.inbox = new Inbox(jdbc, CONSUMER, PRODUCERS);
        this.json = json;
    }

    @Override
    public Verdict receive(Delivery delivery) {
        return Verdict.valueOf(inbox.receive(new Inbox.Fact(
                        delivery.eventId(),
                        delivery.producer(),
                        delivery.eventType(),
                        delivery.schemaVersion(),
                        delivery.aggregateType(),
                        delivery.aggregateId(),
                        delivery.aggregateVersion(),
                        delivery.tenantId(),
                        delivery.bookId(),
                        json.readTree(delivery.payload())))
                .name());
    }
}
