package com.ebenyra.sportscatalog.application.port;

import com.ebenyra.sportscatalog.domain.CatalogEntry;

/** Local durable facts of the catalog. Nothing publishes them yet. */
public interface CatalogFacts {

    /** @param causation the idempotency key of the command that caused the change */
    void record(String type, CatalogEntry entry, int revision, String actor, String causation);
}
