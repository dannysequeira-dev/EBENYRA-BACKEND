package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Deliveries;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.application.port.Prices;
import com.ebenyra.marketpublication.domain.Delivery;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Takes down exactly the offer that a newer accepted price supersedes: that of the market and the profile the price is
 * of. A refused calculation, a repeat and an older version change nothing. It only ever lowers.
 */
public class PriceFactService {

    private static final String ACTOR = "price-owner";

    private final Deliveries deliveries;
    private final OfferStore offers;
    private final OfferLowering lowering;
    private final Prices prices;
    private final UnitOfWork transaction;

    public PriceFactService(
            Deliveries deliveries,
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Prices prices,
            UnitOfWork transaction) {
        this.deliveries = deliveries;
        this.offers = offers;
        this.lowering = new OfferLowering(offers, boards, facts);
        this.prices = prices;
        this.transaction = transaction;
    }

    public void priceStated(Delivery delivery, UUID profileId, UUID marketId, long version) {
        transaction.run(() -> {
            Deliveries.Verdict verdict = deliveries.receive(delivery);
            if (verdict == Deliveries.Verdict.DUPLICATE) {
                return;
            }
            boolean conflict = verdict == Deliveries.Verdict.CONFLICT;
            Scope scope = new Scope(delivery.tenantId(), delivery.bookId());
            long stated = offers.priceStated(scope, profileId, marketId, conflict ? 0 : version, conflict)
                    .version();
            suspend(
                    scope,
                    profileId,
                    marketId,
                    conflict ? "PRICE_CONFLICT" : "PRICE_SUPERSEDED",
                    price -> conflict || price.version() < stated);
        });
    }

    /** A fact of this price could not be applied, so the offer of it does not stay open. */
    public void distrustPrice(Scope scope, UUID profileId, UUID marketId, long statedVersion) {
        transaction.run(() -> {
            offers.priceStated(scope, profileId, marketId, Math.max(statedVersion, 0), false);
            suspend(scope, profileId, marketId, "PRICE_FACT_QUARANTINED", price -> true);
        });
    }

    /** Facts of prices can no longer be read at all. */
    public void distrustAll() {
        for (OfferStore.Lapsed open : openEverywhere()) {
            transaction.run(() ->
                    suspend(open.scope(), open.profileId(), open.marketId(), "PRICE_FACTS_BLOCKED", price -> true));
        }
    }

    /** Asks the owner for the current version of every open offer, for facts that were lost. */
    public void reconcile() {
        for (OfferStore.Lapsed open : openEverywhere()) {
            // The version held before the owner is asked: a newer publication meanwhile is not judged by this read.
            long held = transaction
                    .readOnly(() -> offers.published(open.scope(), open.profileId(), open.marketId()))
                    .map(PricedMarket::version)
                    .orElse(0L);
            Optional<Long> current = current(open);
            transaction.run(() -> {
                long stated = current.map(version -> offers.priceStated(
                                        open.scope(), open.profileId(), open.marketId(), version, false)
                                .version())
                        .orElse(0L);
                suspend(
                        open.scope(),
                        open.profileId(),
                        open.marketId(),
                        current.isPresent() ? "PRICE_SUPERSEDED" : "PRICE_UNREAD",
                        price -> price.version() < stated
                                // Unread, or an owner that went back behind what is offered.
                                || price.version() == held && !current.equals(Optional.of(held)));
            });
        }
    }

    /** Empty when the owner gave no usable answer. */
    private Optional<Long> current(OfferStore.Lapsed open) {
        try {
            return prices.currentVersion(
                    open.scope().tenantId(), open.scope().bookId(), open.profileId(), open.marketId());
        } catch (RuntimeException unread) {
            return Optional.empty();
        }
    }

    private List<OfferStore.Lapsed> openEverywhere() {
        return transaction.readOnly(offers::openEverywhere);
    }

    private void suspend(Scope scope, UUID profileId, UUID marketId, String cause, Predicate<PricedMarket> stale) {
        lowering.suspend(scope, profileId, marketId, ACTOR, cause, stale);
    }
}
