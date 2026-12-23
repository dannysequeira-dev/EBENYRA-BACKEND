package com.ebenyra.marketcatalog.domain.service.ports.output;

import com.ebenyra.marketcatalog.domain.service.dto.message.SportSnapshot;
import java.util.Optional;
import java.util.UUID;

/** The authoritative sports catalog, never read inside a transaction. Empty means the owner holds no such entry. */
public interface CatalogSports {

    Optional<SportSnapshot> sport(UUID tenantId, UUID bookId, UUID sportId, int revision);
}
