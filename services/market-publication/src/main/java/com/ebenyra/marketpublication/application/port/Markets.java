package com.ebenyra.marketpublication.application.port;

import com.ebenyra.marketpublication.domain.PricedMarket;
import java.util.Optional;
import java.util.UUID;

/** A bounded read of the market owner. Empty means that the owner knows no such market; failure is thrown. */
public interface Markets {

    /**
     * @param typing null if the owner states none
     * @param eventId the event of the market, null if the owner states none
     */
    record Definition(String state, int revision, PricedMarket.Typing typing, UUID eventId) {}

    Optional<Definition> find(UUID tenantId, UUID bookId, UUID marketId);
}
