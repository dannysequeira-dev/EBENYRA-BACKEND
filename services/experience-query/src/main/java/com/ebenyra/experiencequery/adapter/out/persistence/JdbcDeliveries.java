package com.ebenyra.experiencequery.adapter.out.persistence;

import com.ebenyra.experiencequery.application.port.Deliveries;
import com.ebenyra.experiencequery.domain.Delivery;
import com.ebenyra.infrastructure.outbox.Inbox;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
public class JdbcDeliveries implements Deliveries {

    /** The consumer and the generation of its projection; a rebuild starts the next generation. */
    static final String CONSUMER = "experience-query-board/1";

    /** S14 states one board fact and one renewal per revision, and one fact per change of an offer. */
    private static final Map<String, Inbox.Slots> PRODUCERS = Map.of(
            "market-publication",
            Inbox.Slots.perType(Map.of(
                    "EventBoardChanged", "board",
                    "EventBoardAuthorityRenewed", "authority",
                    "MarketOpened", "offer",
                    "MarketResumed", "offer",
                    "MarketSuspended", "offer",
                    "MarketClosed", "offer")));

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
