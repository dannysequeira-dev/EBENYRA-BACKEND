package com.ebenyra.marketpublication.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.marketpublication.domain.Attribution;
import com.ebenyra.marketpublication.domain.FamilyMainLine;
import com.ebenyra.marketpublication.domain.Invalidation;
import com.ebenyra.marketpublication.domain.Offer;
import com.ebenyra.marketpublication.domain.PricedMarket;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** Offers and the immutable snapshots they point to. Writers hold the lock of the event board. */
public interface OfferStore {

    Optional<Offer> find(Scope scope, UUID profileId, UUID marketId);

    /** The snapshot that the offer points to. */
    Optional<PricedMarket> published(Scope scope, UUID profileId, UUID marketId);

    /** Every offer of the given events in any profile, with the snapshot it points to, in a fixed order. */
    List<Published> ofEvents(Scope scope, List<UUID> eventIds);

    record Published(Offer offer, PricedMarket price) {}

    /** The main line of a family as last published for the profile. */
    Optional<FamilyMainLine> mainLine(Scope scope, UUID profileId, UUID eventId, String familyId);

    /** Keeps it in place of the earlier one of its family. */
    void saveMainLine(Scope scope, FamilyMainLine line);

    /** Those of the given events in any profile, in a fixed order. */
    List<FamilyMainLine> mainLines(Scope scope, List<UUID> eventIds);

    /** Every open offer of an event in a profile. */
    Map<UUID, Offer> open(Scope scope, UUID profileId, UUID eventId);

    /** Appends the snapshot and points the offer at it. */
    void publish(Scope scope, PricedMarket price, Offer offer, String actor, String reason);

    /** Changes the state of an offer and appends the change to its history. */
    void save(Scope scope, UUID profileId, UUID marketId, Offer offer, String actor, String reason, Attribution by);

    /** A change that no person is behind. */
    default void save(Scope scope, UUID profileId, UUID marketId, Offer offer, String actor, String reason) {
        save(scope, profileId, marketId, offer, actor, reason, null);
    }

    /**
     * @param offers open offers that still count: not expired, and of a board that is put on, bettable, unchanged and
     *     stated after {@code statedAfter}
     * @param latestExpiry null when there is none
     */
    record Live(long offers, Instant latestExpiry) {}

    Live live(Scope scope, Instant now, Instant statedAfter);

    /** Open offers that have expired or were published under an earlier board revision, in any scope. */
    List<Lapsed> lapsed(Instant now, int limit);

    record Lapsed(Scope scope, UUID profileId, UUID marketId, UUID eventId) {}

    /** Keeps the newest revision stated of a market, holding it until the transaction ends, and answers it. */
    int marketStated(UUID tenantId, UUID marketId, int revision);

    /** The open offers of a market in every book of the tenant, ordered by event. */
    List<Lapsed> openOf(UUID tenantId, UUID marketId);

    /** Every open offer. */
    List<Lapsed> openEverywhere();

    /** What the pricing owner stated of a market of a profile. */
    record PriceStatement(long version, boolean contradicted) {}

    /** Keeps the newest version and any contradiction, holding the row until the transaction ends. */
    PriceStatement priceStated(Scope scope, UUID profileId, UUID marketId, long version, boolean contradicted);

    /** Held to the end of the transaction: commands share it, an invalidation holds it alone. */
    void lockInvalidations(Scope scope, boolean alone);

    void invalidated(Scope scope, Invalidation invalidation);

    List<Invalidation> invalidations(Scope scope);

    /** Every open offer of one tenant and book. */
    List<Lapsed> openIn(Scope scope);

    /** Keeps what trading stated with the highest version; of two that state one version, the suspension. */
    void tradingStated(Scope scope, UUID profileId, UUID marketId, long version, boolean suspended);

    boolean tradingSuspended(Scope scope, UUID profileId, UUID marketId);
}
