package com.ebenyra.pricingengine.domain.service.ports.input.service;

import com.ebenyra.common.application.ports.Actor;
import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.pricingengine.domain.service.dto.command.CalculatePrices;
import com.ebenyra.pricingengine.domain.service.dto.response.Generation;
import com.ebenyra.pricingengine.domain.service.dto.response.PriceBatch;
import java.util.List;
import java.util.UUID;

/** Calculation and history of prices. */
public interface PricingService {

    Generation calculate(Actor caller, Scope scope, CalculatePrices command);

    /** The complete member set of one calculation, so that a publisher can tell that it has all of it. */
    Generation generation(Actor caller, Scope scope, UUID generationId);

    PriceBatch current(Actor caller, Scope scope, UUID profileId, UUID marketId);

    PriceBatch version(Actor caller, Scope scope, UUID profileId, UUID marketId, long version);

    List<PriceBatch> history(Actor caller, Scope scope, UUID profileId, UUID marketId, long after, int limit);
}
