package com.ebenyra.marketpublication.application;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.util.UUID;
import java.util.function.Predicate;

/** Suspends one open offer because of what an owner stated, under the lock of its board. */
final class OfferLowering {

    private final OfferStore offers;
    private final BoardStore boards;
    private final BoardFacts facts;

    OfferLowering(OfferStore offers, BoardStore boards, BoardFacts facts) {
        this.offers = offers;
        this.boards = boards;
        this.facts = facts;
    }

    /** Runs in the caller's transaction. Nothing happens to an offer that is not open or that the test keeps. */
    void suspend(
            Scope scope, UUID profileId, UUID marketId, String actor, String cause, Predicate<PricedMarket> stale) {
        offers.published(scope, profileId, marketId).ifPresent(published -> {
            boards.lock(scope, published.eventId());
            Offer offer = offers.find(scope, profileId, marketId).orElseThrow();
            PricedMarket price = offers.published(scope, profileId, marketId).orElseThrow();
            if (offer.state() == Offer.State.OPEN && stale.test(price)) {
                Offer next = offer.suspended(cause);
                offers.save(scope, profileId, marketId, next, actor, cause);
                facts.offered(scope, BoardFacts.Change.SUSPENDED, price, next);
            }
        });
    }
}
