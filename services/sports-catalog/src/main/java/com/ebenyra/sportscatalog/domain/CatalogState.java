package com.ebenyra.sportscatalog.domain;

/** A revision is editable only as a draft that a later revision replaces; an active one never changes. */
public enum CatalogState {
    DRAFT,
    ACTIVE
}
