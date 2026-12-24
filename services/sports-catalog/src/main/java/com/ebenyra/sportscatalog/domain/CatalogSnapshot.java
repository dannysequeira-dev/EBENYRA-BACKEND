package com.ebenyra.sportscatalog.domain;

/** An entry together with one of its revisions, as they were at one instant. */
public record CatalogSnapshot(CatalogEntry entry, CatalogRevision revision) {}
