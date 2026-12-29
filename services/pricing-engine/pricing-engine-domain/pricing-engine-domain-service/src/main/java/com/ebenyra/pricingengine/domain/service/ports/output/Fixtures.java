package com.ebenyra.pricingengine.domain.service.ports.output;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/** A bounded read of the event owner. Empty means that the owner knows no such event; failure is thrown. */
public interface Fixtures {

    /**
     * What the owner states now.
     *
     * @param revision the revision that a price is made for
     * @param statusChangedAt when the status last changed, so that no older quote is taken for a new one
     */
    record Fixture(int revision, Instant statusChangedAt) {}

    Optional<Fixture> current(UUID tenantId, UUID bookId, UUID eventId);
}
