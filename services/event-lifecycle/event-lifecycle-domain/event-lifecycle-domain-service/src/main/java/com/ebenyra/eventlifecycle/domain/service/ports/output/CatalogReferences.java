package com.ebenyra.eventlifecycle.domain.service.ports.output;

import com.ebenyra.eventlifecycle.domain.service.dto.message.CatalogEntry;
import java.util.Optional;
import java.util.UUID;

/** The authoritative catalog, read with this service's own credential and never inside a transaction. */
public interface CatalogReferences {

    /**
     * The entry with the named revision, or empty when the owner holds no such entry in the scope. Any other failure
     * to obtain an answer is an unavailable problem.
     */
    Optional<CatalogEntry> read(UUID tenantId, UUID bookId, String collection, UUID id, int revision);
}
