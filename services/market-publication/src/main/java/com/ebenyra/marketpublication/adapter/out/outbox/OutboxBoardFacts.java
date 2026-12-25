package com.ebenyra.marketpublication.adapter.out.outbox;

import com.ebenyra.common.application.ports.OutboxWriter;
import com.ebenyra.common.domain.identity.DerivedId;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.domain.EventBoard;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Nothing relays these facts yet. */
@Component
public class OutboxBoardFacts implements BoardFacts {

    private final OutboxWriter outbox;

    public OutboxBoardFacts(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    @Override
    public void changed(Scope scope, UUID eventId, EventBoard board) {
        outbox.append(
                scope,
                "EventBoardChanged",
                "EventBoard",
                DerivedId.of("event-board", scope.tenantId(), scope.bookId(), eventId),
                board.revision(),
                Map.of(
                        "eventId", eventId.toString(),
                        "intent", board.intent().name(),
                        "revision", board.revision(),
                        "sportingStatus", board.sportingStatus() == null ? "" : board.sportingStatus(),
                        "ownerRevision", board.ownerRevision()));
    }

    @Override
    public void offered(Scope scope, Change change, PricedMarket price, Offer offer) {
        outbox.append(
                scope,
                switch (change) {
                    case OPENED -> "MarketOpened";
                    case RESUMED -> "MarketResumed";
                    case SUSPENDED -> "MarketSuspended";
                    case CLOSED -> "MarketClosed";
                },
                "MarketOffer",
                DerivedId.of("market-offer", scope.tenantId(), scope.bookId(), price.profileId(), price.marketId()),
                offer.revision(),
                Map.of(
                        "marketId", price.marketId().toString(),
                        "profileId", price.profileId().toString(),
                        "eventId", price.eventId().toString(),
                        "generationId", price.generationId().toString(),
                        "priceVersion", offer.version(),
                        "boardRevision", offer.boardRevision(),
                        "validUntil", offer.validUntil().toString(),
                        "cause", offer.cause() == null ? "" : offer.cause()));
    }
}
