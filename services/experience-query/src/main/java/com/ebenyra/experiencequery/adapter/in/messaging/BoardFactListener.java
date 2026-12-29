package com.ebenyra.experiencequery.adapter.in.messaging;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.experiencequery.application.ProjectionService;
import com.ebenyra.experiencequery.application.RebuildService;
import com.ebenyra.experiencequery.application.port.FeedPosition;
import com.ebenyra.experiencequery.domain.BoardRow;
import com.ebenyra.experiencequery.domain.Delivery;
import com.ebenyra.experiencequery.domain.MainLine;
import com.ebenyra.experiencequery.domain.MarketType;
import com.ebenyra.experiencequery.domain.OfferRow;
import com.ebenyra.infrastructure.messaging.FactHandler;
import com.ebenyra.infrastructure.messaging.ReceivedFact;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** The board and offer facts of S14. A fact that cannot be read fails and blocks, rather than being passed over. */
@Component
public class BoardFactListener implements FactHandler {

    private final ProjectionService projection;
    private final RebuildService rebuilds;
    // Set and read by the one thread of the listener.
    private long recovered;

    public BoardFactListener(ProjectionService projection, RebuildService rebuilds) {
        this.projection = projection;
        this.rebuilds = rebuilds;
    }

    @Override
    public void recover() {
        recovered = rebuilds.read().generation();
    }

    @Override
    public void caughtUp() {
        rebuilds.open(recovered);
    }

    @Override
    public boolean blockEvent(ReceivedFact fact) {
        UUID event;
        try {
            event = uuid(fact.payload(), "eventId");
        } catch (IllegalArgumentException unusable) {
            return false;
        }
        if (fact.bookId() == null) {
            return false;
        }
        projection.distrust(new Scope(fact.tenantId(), fact.bookId()), event);
        return true;
    }

    @Override
    public boolean whole() {
        return projection.whole();
    }

    @Override
    public void blockAll() {
        projection.block();
    }

    @Override
    public String producer() {
        return "market-publication";
    }

    @Override
    public String group() {
        return FeedPosition.CONSUMER;
    }

    @Override
    public void handle(ReceivedFact fact) {
        JsonNode payload = fact.payload();
        if (fact.schemaVersion() != 1 || fact.bookId() == null) {
            throw unreadable(fact);
        }
        Delivery delivery = new Delivery(
                fact.eventId(),
                fact.producer(),
                fact.eventType(),
                fact.schemaVersion(),
                fact.aggregateType(),
                fact.aggregateId(),
                fact.aggregateVersion(),
                fact.tenantId(),
                fact.bookId(),
                payload.toString());
        UUID event = uuid(payload, "eventId");
        switch (fact.eventType()) {
            case "EventBoardChanged" -> {
                require(fact, "EventBoard", number(payload, "revision") == fact.aggregateVersion());
                projection.boardChanged(
                        delivery,
                        new BoardRow(
                                event,
                                number(payload, "revision"),
                                text(payload, "intent"),
                                text(payload, "sportingStatus"),
                                Math.toIntExact(number(payload, "ownerRevision")),
                                payload.has("authorityUntil") ? instant(payload, "authorityUntil") : null));
            }
            case "EventBoardAuthorityRenewed" -> {
                require(fact, "EventBoardAuthority", true);
                projection.authorityRenewed(
                        delivery, event, number(payload, "boardRevision"), instant(payload, "authorityUntil"));
            }
            case "MainLineAssigned" -> {
                require(
                        fact,
                        "FamilyMainLine",
                        number(payload, "revision") == fact.aggregateVersion()
                                && payload.path("marketIds").isArray());
                projection.assigned(
                        delivery,
                        new MainLine(
                                event,
                                uuid(payload, "profileId"),
                                text(payload, "familyId"),
                                uuid(payload, "marketId"),
                                number(payload, "pointerRevision"),
                                payload.path("marketIds")
                                        .valueStream()
                                        .map(one -> UUID.fromString(one.asString()))
                                        .toList(),
                                fact.aggregateVersion()));
            }
            case "MarketOpened", "MarketResumed" ->
                projection.offered(
                        delivery,
                        offer(fact, event, "OPEN"),
                        payload.path("cause").asString(null));
            case "MarketSuspended" ->
                projection.offered(
                        delivery,
                        offer(fact, event, "SUSPENDED"),
                        payload.path("cause").asString(null));
            case "MarketClosed" ->
                projection.offered(
                        delivery,
                        offer(fact, event, "CLOSED"),
                        payload.path("cause").asString(null));
            default -> throw unreadable(fact);
        }
    }

    private static OfferRow offer(ReceivedFact fact, UUID event, String state) {
        JsonNode payload = fact.payload();
        require(fact, "MarketOffer", payload.path("selections").isArray());
        List<OfferRow.Selection> selections = payload.path("selections")
                .valueStream()
                .map(selection -> new OfferRow.Selection(
                        text(selection, "key"), text(selection, "american"), text(selection, "decimal")))
                .toList();
        return new OfferRow(
                event,
                uuid(payload, "profileId"),
                uuid(payload, "marketId"),
                fact.aggregateVersion(),
                state,
                number(payload, "boardRevision"),
                uuid(payload, "generationId"),
                number(payload, "priceVersion"),
                number(payload, "marketRevision"),
                instant(payload, "validUntil"),
                selections,
                payload.path("line").asString(null),
                payload.path("mainMarketId").isString()
                        ? UUID.fromString(payload.path("mainMarketId").asString())
                        : null,
                payload.path("sportId").isString() && payload.path("templateId").isString()
                        ? new MarketType(
                                uuid(payload, "sportId"),
                                uuid(payload, "templateId"),
                                Math.toIntExact(number(payload, "templateRevision")),
                                text(payload, "periodCode"))
                        : null,
                "OPEN".equals(state) ? null : payload.path("cause").asString(null));
    }

    /** A fact whose envelope does not match what it states is not applied. */
    private static void require(ReceivedFact fact, String aggregateType, boolean consistent) {
        if (!consistent || !aggregateType.equals(fact.aggregateType())) {
            throw unreadable(fact);
        }
    }

    private static IllegalArgumentException unreadable(ReceivedFact fact) {
        return new IllegalArgumentException("Unreadable fact " + fact.eventId() + " of " + fact.eventType());
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isString()) {
            throw new IllegalArgumentException("A fact has no text " + field);
        }
        return value.asString();
    }

    private static long number(JsonNode node, String field) {
        JsonNode value = node.path(field);
        if (!value.isIntegralNumber()) {
            throw new IllegalArgumentException("A fact has no number " + field);
        }
        return value.asLong();
    }

    private static UUID uuid(JsonNode node, String field) {
        return UUID.fromString(text(node, field));
    }

    private static Instant instant(JsonNode node, String field) {
        return Instant.parse(text(node, field));
    }
}
