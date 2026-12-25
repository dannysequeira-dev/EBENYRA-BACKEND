package com.ebenyra.marketpublication.application.port;

import com.ebenyra.marketpublication.domain.PricedMarket;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Bounded reads of the pricing owner. Empty means unknown to the owner; failure is thrown. */
public interface Prices {

    /** Every market of one calculation. */
    Optional<List<PricedMarket>> generation(UUID tenantId, UUID bookId, UUID generationId);

    Optional<Long> currentVersion(UUID tenantId, UUID bookId, UUID profileId, UUID marketId);
}
