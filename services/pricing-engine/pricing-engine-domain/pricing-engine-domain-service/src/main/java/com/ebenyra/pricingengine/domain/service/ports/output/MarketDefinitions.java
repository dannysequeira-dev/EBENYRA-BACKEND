package com.ebenyra.pricingengine.domain.service.ports.output;

import com.ebenyra.pricingengine.domain.service.dto.message.PinnedMarket;
import java.util.Optional;
import java.util.UUID;

/** A bounded read of the market owner. Empty means that the owner knows no such market; failure is thrown. */
public interface MarketDefinitions {

    Optional<PinnedMarket> find(UUID tenantId, UUID bookId, UUID marketId);
}
