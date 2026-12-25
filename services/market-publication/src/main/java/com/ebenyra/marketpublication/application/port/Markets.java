package com.ebenyra.marketpublication.application.port;

import java.util.Optional;
import java.util.UUID;

/** A bounded read of the market owner. Empty means that the owner knows no such market; failure is thrown. */
public interface Markets {

    record Definition(String state, int revision) {}

    Optional<Definition> find(UUID tenantId, UUID bookId, UUID marketId);
}
