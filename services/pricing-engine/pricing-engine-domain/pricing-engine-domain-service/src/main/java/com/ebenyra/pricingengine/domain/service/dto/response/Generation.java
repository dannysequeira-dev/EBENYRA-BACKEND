package com.ebenyra.pricingengine.domain.service.dto.response;

import java.util.List;
import java.util.UUID;

/** Everything that one calculation produced, in the order of the market identities. */
public record Generation(UUID generationId, List<PriceBatch> batches, List<Refused> refused) {

    /** A derived line that was left out, and why. */
    public record Refused(UUID marketId, String code) {}

    public Generation {
        batches = List.copyOf(batches);
        refused = List.copyOf(refused);
    }
}
