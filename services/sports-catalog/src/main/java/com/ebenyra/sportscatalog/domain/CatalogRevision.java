package com.ebenyra.sportscatalog.domain;

/** One immutable-once-active statement of what an entry is. */
public record CatalogRevision(int revision, CatalogState state, String name, Definition definition) {}
