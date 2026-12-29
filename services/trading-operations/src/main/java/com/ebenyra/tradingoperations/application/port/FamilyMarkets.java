package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** The markets of alternate lines, as their owner keeps them. */
public interface FamilyMarkets {

    record LineMarket(UUID marketId, int revision, List<String> selectionKeys) {
        public LineMarket {
            selectionKeys = List.copyOf(selectionKeys);
        }
    }

    /**
     * The markets that differ from the main one in their line only, made where the owner has none, in the order asked.
     * A line whose market the owner refuses to make or to keep defined is left out.
     */
    Map<String, LineMarket> lines(Scope scope, UUID mainMarketId, List<String> lines);
}
