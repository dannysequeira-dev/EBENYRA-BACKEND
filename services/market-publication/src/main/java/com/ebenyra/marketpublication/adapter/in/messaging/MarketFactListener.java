package com.ebenyra.marketpublication.adapter.in.messaging;

import com.ebenyra.infrastructure.messaging.FactHandler;
import com.ebenyra.infrastructure.messaging.ReceivedFact;
import com.ebenyra.marketpublication.application.MarketFactService;
import com.ebenyra.marketpublication.application.port.FeedPosition;
import com.ebenyra.marketpublication.domain.Delivery;
import org.springframework.stereotype.Component;

/** The market facts of S10. The aggregate version of a market fact is the market's revision. */
@Component
public class MarketFactListener implements FactHandler {

    private final MarketFactService markets;

    public MarketFactListener(MarketFactService markets) {
        this.markets = markets;
    }

    @Override
    public String producer() {
        return "market-catalog";
    }

    @Override
    public String group() {
        return FeedPosition.MARKETS;
    }

    @Override
    public void recover() {
        markets.reconcile();
    }

    @Override
    public void handle(ReceivedFact fact) {
        if (!"Market".equals(fact.aggregateType())) {
            return;
        }
        // A fact of a market that is not understood fails and blocks, rather than being taken without effect.
        if (fact.schemaVersion() != 1
                || !("MarketDefined".equals(fact.eventType()) || "MarketArchived".equals(fact.eventType()))) {
            throw new IllegalArgumentException("Unreadable market fact " + fact.eventId());
        }
        markets.marketStated(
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
                Math.toIntExact(fact.aggregateVersion()));
    }

    @Override
    public boolean blockEvent(ReceivedFact fact) {
        if (!"Market".equals(fact.aggregateType())) {
            return false;
        }
        // The narrowest scope that a market fact proves is its market.
        markets.distrustMarket(fact.tenantId(), fact.aggregateId(), fact.aggregateVersion());
        return true;
    }

    @Override
    public void blockAll() {
        markets.distrustAll();
    }

    @Override
    public boolean whole() {
        return true;
    }
}
