package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.domain.Invalidation;
import java.util.UUID;

/** Records an invalidation and takes down every open offer that depends on it, each in its own transaction after the record. */
public class InvalidationService {

    private static final String ACTOR = "dependency-owner";

    private final OfferStore offers;
    private final OfferLowering lowering;
    private final UnitOfWork transaction;

    public InvalidationService(OfferStore offers, BoardStore boards, BoardFacts facts, UnitOfWork transaction) {
        this.offers = offers;
        this.lowering = new OfferLowering(offers, boards, facts);
        this.transaction = transaction;
    }

    /** Returns only when every covered offer is down; a repeat finishes what an earlier call left. */
    public void invalidate(Scope scope, Invalidation invalidation) {
        transaction.run(() -> {
            // Waits for commands in flight. Once committed, later ones see the record and refuse.
            offers.lockInvalidations(scope, true);
            offers.invalidated(scope, invalidation);
        });
        for (OfferStore.Lapsed open : transaction.readOnly(() -> offers.openIn(scope))) {
            transaction.run(() -> lowering.suspend(
                    scope,
                    open.profileId(),
                    open.marketId(),
                    ACTOR,
                    invalidation.kind().name(),
                    price -> invalidation.covers(price.lineage())));
        }
    }

    /**
     * A trader's hold. The record and the take-down are one transaction, and any statement of trading takes the offer
     * down: a lift follows a suspension, which may not have arrived. Lifting never reopens anything.
     */
    public void trading(Scope scope, UUID profileId, UUID marketId, long version, boolean suspended) {
        transaction.run(() -> {
            offers.lockInvalidations(scope, true);
            offers.tradingStated(scope, profileId, marketId, version, suspended);
            lowering.suspend(scope, profileId, marketId, ACTOR, "TRADING_SUSPENDED", price -> true);
        });
    }
}
