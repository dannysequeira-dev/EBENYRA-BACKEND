package com.ebenyra.pricingengine.domain.service.ports.output.message;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import java.util.List;
import java.util.UUID;

/** The facts of pricing, written in the transaction of what they state. */
public interface PriceFacts {

    /** A calculated price, with every market of its generation so that a reader can tell an incomplete one. */
    void calculated(Scope scope, PriceBatch batch, List<UUID> generationMarkets);

    /** A refused calculation. It states the code and no price. */
    void rejected(Scope scope, UUID refusalId, UUID profileId, String commandKey, UUID marketId, String code);

    /** A policy of a later version is in force, so prices of earlier ones are no longer to be offered. */
    void policyChanged(Scope scope, long version);
}
