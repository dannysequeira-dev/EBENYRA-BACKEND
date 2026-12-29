package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import com.ebenyra.tradingoperations.domain.MarketDefinition;
import java.util.Optional;
import java.util.UUID;

/** The market owner. Empty when it says there is no such market; a failure to learn that is thrown. */
public interface MarketDefinitions {

    Optional<MarketDefinition> find(Scope scope, UUID marketId);
}
