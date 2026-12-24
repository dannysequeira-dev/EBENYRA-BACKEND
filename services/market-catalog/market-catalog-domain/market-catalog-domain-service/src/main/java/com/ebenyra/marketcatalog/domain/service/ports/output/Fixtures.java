package com.ebenyra.marketcatalog.domain.service.ports.output;

import com.ebenyra.marketcatalog.domain.service.dto.message.FixtureSnapshot;
import java.util.Optional;
import java.util.UUID;

/** The authoritative fixtures, never read inside a transaction. Empty means the owner holds no such fixture. */
public interface Fixtures {

    Optional<FixtureSnapshot> current(UUID tenantId, UUID bookId, UUID eventId);
}
