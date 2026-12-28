package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.UUID;

/** What the pricing owner holds now for a market of a profile. */
public interface LinePrices {

    /**
     * @param version 0 when the market has no price
     * @param derived whether that price was derived from a main line
     */
    record Held(long version, boolean derived) {}

    Held held(Scope scope, UUID profileId, UUID marketId);
}
