package com.ebenyra.marketcatalog.domain.service.ports.dataaccess;

import com.ebenyra.marketcatalog.domain.core.entities.Market;
import com.ebenyra.marketcatalog.domain.core.entities.MarketChange;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The markets of one tenant at a time. */
public interface MarketRepository {

    /** Refuses a second market with the same identity, also under concurrency. */
    void create(Market market, String actor, String reason);

    Optional<Market> findByKey(UUID tenantId, UUID eventId, UUID typeId, String periodCode, String specifierKey);

    Optional<Market> lock(UUID tenantId, UUID id);

    Optional<Market> find(UUID tenantId, UUID id);

    /** Stores the next revision of a locked market, with any selections that were added. */
    void save(Market market, String actor, String reason);

    /** Ordered by identity, after the given one. */
    List<Market> byEvent(UUID tenantId, UUID eventId, UUID after, int limit);

    /** Revisions above the given one, oldest first. */
    List<MarketChange> history(UUID marketId, int after, int limit);
}
