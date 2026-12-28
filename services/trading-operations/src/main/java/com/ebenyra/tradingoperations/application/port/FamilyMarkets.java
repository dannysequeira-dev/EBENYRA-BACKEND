package com.ebenyra.tradingoperations.application.port;

import com.ebenyra.common.domain.valueobjects.Scope;
import java.util.List;
import java.util.UUID;

/** The markets of alternate lines, as their owner keeps them. */
public interface FamilyMarkets {

    record LineMarket(UUID marketId, int revision, List<String> selectionKeys) {
        public LineMarket {
            selectionKeys = List.copyOf(selectionKeys);
        }
    }

    /** The market that differs from the main one in its line only; it is made when the owner has none. */
    LineMarket line(Scope scope, UUID mainMarketId, String line);
}
