package com.ebenyra.eventlifecycle.domain.core.valueobjects;

import java.util.UUID;

/** A catalog entry pinned at the revision that was checked. */
public record CatalogRef(UUID id, int revision) {}
