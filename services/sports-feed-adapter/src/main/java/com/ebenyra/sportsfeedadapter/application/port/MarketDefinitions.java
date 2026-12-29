package com.ebenyra.sportsfeedadapter.application.port;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** A bounded read of the market owner. Empty means that the owner knows no such market; failure is thrown. */
public interface MarketDefinitions {

    record Market(String state, int revision, UUID eventId, int eventRevision, Set<String> selectionKeys) {
        public Market {
            selectionKeys = Set.copyOf(selectionKeys);
        }
    }

    Optional<Market> find(UUID tenantId, UUID bookId, UUID marketId);
}
