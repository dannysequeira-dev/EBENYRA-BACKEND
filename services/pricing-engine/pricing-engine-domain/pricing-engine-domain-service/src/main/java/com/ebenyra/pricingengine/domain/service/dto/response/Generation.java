package com.ebenyra.pricingengine.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/** Everything that one calculation produced, in the order of the market identities. */
public record Generation(UUID generationId, List<PriceBatch> batches) {

    public Generation {
        batches = List.copyOf(batches);
    }
}
