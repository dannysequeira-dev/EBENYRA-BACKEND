package com.ebenyra.marketpublication.adapter.in.messaging;

import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.infrastructure.messaging.FactHandler;
import com.ebenyra.infrastructure.messaging.ReceivedFact;
import com.ebenyra.marketpublication.application.PriceFactService;
import com.ebenyra.marketpublication.application.port.FeedPosition;
import com.ebenyra.marketpublication.domain.Delivery;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The price facts of S12. Its refusals are of another aggregate and change nothing. */
@Component
public class PriceFactListener implements FactHandler {

    private final PriceFactService prices;

    public PriceFactListener(PriceFactService prices) {
        this.prices = prices;
    }

    @Override
    public String producer() {
        return "pricing-engine";
    }

    @Override
    public String group() {
        return FeedPosition.PRICES;
    }

    @Override
    public void recover() {
        prices.reconcile();
    }

    @Override
    public void handle(ReceivedFact fact) {
        if (!"MarketPrice".equals(fact.aggregateType())) {
            return;
        }
        // A fact of a price that is not understood fails and blocks, rather than being taken without effect.
        if (fact.schemaVersion() != 1
                || fact.bookId() == null
                || !"PriceVersionPublished".equals(fact.eventType())
                || !ofItsAggregate(fact)
                || fact.payload().path("priceVersion").asLong(-1) != fact.aggregateVersion()) {
            throw new IllegalArgumentException("Unreadable price fact " + fact.eventId());
        }
        prices.priceStated(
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
                        fact.payload().toString()),
                uuid(fact, "profileId"),
                uuid(fact, "marketId"),
                fact.aggregateVersion());
    }

    @Override
    public boolean blockEvent(ReceivedFact fact) {
        if (!"MarketPrice".equals(fact.aggregateType()) || fact.bookId() == null || !ofItsAggregate(fact)) {
            return false;
        }
        UUID profile = uuid(fact, "profileId");
        UUID market = uuid(fact, "marketId");
        // The narrowest scope that a price fact proves is its offer.
        prices.distrustPrice(new Scope(fact.tenantId(), fact.bookId()), profile, market, fact.aggregateVersion());
        return true;
    }

    @Override
    public void blockAll() {
        prices.distrustAll();
    }

    @Override
    public boolean whole() {
        return true;
    }

    /** Whether the named profile and market are those whose price this aggregate is. */
    private static boolean ofItsAggregate(ReceivedFact fact) {
        try {
            return DerivedId.of(
                            "market-price",
                            fact.tenantId(),
                            fact.bookId(),
                            uuid(fact, "profileId"),
                            uuid(fact, "marketId"))
                    .equals(fact.aggregateId());
        } catch (IllegalArgumentException unusable) {
            return false;
        }
    }

    private static UUID uuid(ReceivedFact fact, String field) {
        return UUID.fromString(fact.payload().path(field).asString(""));
    }
}
