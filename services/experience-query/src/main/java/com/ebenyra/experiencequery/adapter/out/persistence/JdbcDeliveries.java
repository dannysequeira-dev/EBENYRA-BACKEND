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

    /** One record of what was received per generation of the view, so that a rebuild receives facts again. */
    private static final String CONSUMER = "experience-query-board/";

    /** S14 states one board fact and one renewal per revision, and one fact per change of an offer. */
    private static final Map<String, Inbox.Slots> PRODUCERS = Map.of(
            "market-publication",
            Inbox.Slots.perType(Map.of(
                    "EventBoardChanged", "board",
                    "EventBoardAuthorityRenewed", "authority",
                    "MarketOpened", "offer",
                    "MarketResumed", "offer",
                    "MarketSuspended", "offer",
                    "MarketClosed", "offer",
                    "MainLineAssigned", "main-line")));

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcDeliveries(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Verdict receive(Delivery delivery, long generation) {
        Inbox inbox = new Inbox(jdbc, CONSUMER + generation, PRODUCERS);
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
