package com.ebenyra.marketpublication.application;

import com.ebenyra.common.application.ports.UnitOfWork;
import com.ebenyra.marketpublication.application.port.BoardFacts;
import com.ebenyra.marketpublication.application.port.BoardStore;
import com.ebenyra.marketpublication.application.port.Deliveries;
import com.ebenyra.marketpublication.application.port.Markets;
import com.ebenyra.marketpublication.application.port.OfferStore;
import com.ebenyra.marketpublication.domain.Delivery;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Takes down the offers of a market that its owner changed or archived. It only ever lowers: an offer comes back by a
 * new publication, which reads every owner again.
 */
public class MarketFactService {

    private static final String ACTOR = "market-owner";

    private final Deliveries deliveries;
    private final OfferStore offers;
    private final BoardStore boards;
    private final BoardFacts facts;
    private final Markets markets;
    private final UnitOfWork transaction;

    public MarketFactService(
            Deliveries deliveries,
            OfferStore offers,
            BoardStore boards,
            BoardFacts facts,
            Markets markets,
            UnitOfWork transaction) {
        this.deliveries = deliveries;
        this.offers = offers;
        this.boards = boards;
        this.facts = facts;
        this.markets = markets;
        this.transaction = transaction;
    }

    public void marketStated(Delivery delivery, int revision) {
        transaction.run(() -> {
            Deliveries.Verdict verdict = deliveries.receive(delivery);
            if (verdict == Deliveries.Verdict.DUPLICATE) {
                return;
            }
            // A contradicting fact states no revision that is believed; the quarantine refuses the market instead.
            boolean conflict = verdict == Deliveries.Verdict.CONFLICT;
            UUID tenant = delivery.tenantId();
            UUID market = delivery.aggregateId();
            int stated = offers.marketStated(tenant, market, conflict ? 0 : revision);
            offers.openOf(tenant, market)
                    .forEach(open -> suspend(
                            open,
                            conflict ? "MARKET_CONFLICT" : "MARKET_CHANGED",
                            price -> conflict || price.marketRevision() < stated));
        });
    }

    /** A fact of this market could not be applied, so none of its offers stays open. */
    public void distrustMarket(UUID tenantId, UUID marketId, long statedRevision) {
        transaction.run(() -> {
            // Locks out a command in flight, and refuses one whose owner read is older than the fact.
            offers.marketStated(tenantId, marketId, Math.clamp(statedRevision, 0, Integer.MAX_VALUE));
            offers.openOf(tenantId, marketId).forEach(open -> suspend(open, "MARKET_FACT_QUARANTINED", price -> true));
        });
    }

    /** Facts of markets can no longer be read at all. */
    public void distrustAll() {
        for (OfferStore.Lapsed open : openEverywhere()) {
            transaction.run(() -> suspend(open, "MARKET_FACTS_BLOCKED", price -> true));
        }
    }

    /** Reads the owner of every open offer again, for facts that were lost. What cannot be read is taken down. */
    public void reconcile() {
        Map<String, Optional<Markets.Definition>> reads = new HashMap<>();
        for (OfferStore.Lapsed open : openEverywhere()) {
            UUID tenant = open.scope().tenantId();
            Markets.Definition read = reads.computeIfAbsent(
                            tenant + "/" + open.scope().bookId() + "/" + open.marketId(),
                            key -> read(tenant, open.scope().bookId(), open.marketId()))
                    .orElse(null);
            if (read == null) {
                transaction.run(() -> suspend(open, "MARKET_UNREAD", price -> true));
                continue;
            }
            transaction.run(() -> {
                offers.marketStated(tenant, open.marketId(), read.revision());
                suspend(
                        open,
                        "MARKET_CHANGED",
                        price -> !"DEFINED".equals(read.state()) || price.marketRevision() != read.revision());
            });
        }
    }

    /** Empty when the owner gave no usable answer about the market. */
    private Optional<Markets.Definition> read(UUID tenantId, UUID bookId, UUID marketId) {
        try {
            return markets.find(tenantId, bookId, marketId);
        } catch (RuntimeException unread) {
            return Optional.empty();
        }
    }

    private List<OfferStore.Lapsed> openEverywhere() {
        return transaction.readOnly(offers::openEverywhere);
    }

    private void suspend(OfferStore.Lapsed open, String cause, Predicate<PricedMarket> stale) {
        boards.lock(open.scope(), open.eventId());
        Offer offer =
                offers.find(open.scope(), open.profileId(), open.marketId()).orElseThrow();
        PricedMarket price = offers.published(open.scope(), open.profileId(), open.marketId())
                .orElseThrow();
        if (offer.state() != Offer.State.OPEN || !stale.test(price)) {
            return;
        }
        Offer next = offer.suspended(cause);
        offers.save(open.scope(), open.profileId(), open.marketId(), next, ACTOR, cause);
        facts.offered(open.scope(), BoardFacts.Change.SUSPENDED, price, next);
    }
}
